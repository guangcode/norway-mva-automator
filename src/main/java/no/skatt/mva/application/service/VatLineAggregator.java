package no.skatt.mva.application.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.skatt.mva.domain.model.*;
import no.skatt.mva.domain.port.LedgerPort;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/**
 * Aggregates raw ledger entries into the summary lines that appear in
 * the mva-melding XML and the Skatteetaten portal.
 *
 * <h3>What this does</h3>
 * Given a list of {@link LedgerEntry} objects from the host application's
 * accounting system, this service:
 * <ol>
 *   <li>Groups entries by VAT code and account code.</li>
 *   <li>Applies Norwegian sign rules (base negation, VAT negation, zero-VAT)
 *       from {@link VatCodeRules}.</li>
 *   <li>Handles double-entry reverse-charge codes (81, 83, 86, 88, 91) by
 *       generating both an output VAT line and a corresponding input VAT line.</li>
 *   <li>Suppresses zero lines and applies display rules (nullBasicCodes,
 *       nullVatRateCodes) per Skatteetaten specification.</li>
 *   <li>Computes the total net VAT amount (fastsattMerverdiavgift) for the
 *       XML header.</li>
 * </ol>
 *
 * <h3>Output structure</h3>
 * The returned {@link AggregationResult} contains:
 * <ul>
 *   <li>A flat list of {@link VatLine} objects ready to be marshalled into XML,
 *       in section order (sales → purchases domestic → purchases import → etc.).</li>
 *   <li>The total net VAT amount (positive = pay, negative = refund).</li>
 * </ul>
 *
 * <h3>Sign convention summary</h3>
 * After applying the rules:
 * <ul>
 *   <li>Output VAT (sales) → negative basis, negative VAT amount in the XML.
 *       This is because sales reduce the tax base from Skatteetaten's perspective.</li>
 *   <li>Input VAT (purchases) → positive basis not shown, positive VAT amount.
 *       This reduces the net liability.</li>
 *   <li>Net positive total → amount to PAY to Skatteetaten.</li>
 *   <li>Net negative total → amount to RECEIVE as refund.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class VatLineAggregator {

    private final VatCodeRules rules;
    private final LedgerPort ledgerPort;

    /**
     * Aggregate ledger entries for a given period into MVA return lines.
     *
     * @param period  the filing period
     * @param entries ledger entries fetched by the host application
     * @return aggregated result ready for XML generation
     */
    public AggregationResult aggregate(VatPeriod period, List<LedgerEntry> entries) {

        Map<String, String> vatCodeNames = ledgerPort.getVatCodeNames(period.getOrganisationNumber());

        // Keyed by vatCode — accumulates basis and VAT amounts per code
        LinkedHashMap<String, VatLineAccumulator> mainMap     = new LinkedHashMap<>();
        // Double-entry input side (reverse-charge input VAT deduction lines)
        LinkedHashMap<String, VatLineAccumulator> doubleInputMap = new LinkedHashMap<>();

        for (LedgerEntry entry : entries) {
            processEntry(entry, mainMap, doubleInputMap, vatCodeNames);
        }

        List<VatLine> lines = new ArrayList<>();
        BigDecimal totalVat = BigDecimal.ZERO;

        // Emit lines in section order, skipping empty ones
        totalVat = emitSection(mainMap, doubleInputMap, rules.getSaleOfGoodsAndServicesInNorway(),
                "Salg av varer og tjenester i Norge", lines, totalVat);

        totalVat = emitSection(mainMap, doubleInputMap, rules.getSaleGoodsAndServicesToForeignCountries(),
                "Salg av varer og tjenester i utlandet (eksport)", lines, totalVat);

        totalVat = emitSection(mainMap, doubleInputMap, rules.getBuyGoodsAndServicesInNorway(),
                "Kjøp av varer og tjenester i Norge", lines, totalVat);

        totalVat = emitSection(mainMap, doubleInputMap, rules.getBuySuppliesFromAbroad(),
                "Kjøp av varer og tjenester i utlandet (import)", lines, totalVat);

        totalVat = emitSection(mainMap, doubleInputMap, rules.getBuyServicesFromAbroad(),
                "Kjøp av tjenester fra utlandet (import)", lines, totalVat);

        totalVat = emitSection(mainMap, doubleInputMap, rules.getFishEtc(),
                "Fisk m.m.", lines, totalVat);

        totalVat = emitSection(mainMap, doubleInputMap, rules.getKlimaquotesAndGold(),
                "Klimaquotes og gull", lines, totalVat);

        return new AggregationResult(lines, totalVat.setScale(0, RoundingMode.DOWN));
    }

    // -----------------------------------------------------------------------
    // Private helpers
    // -----------------------------------------------------------------------

    private void processEntry(LedgerEntry entry,
                               LinkedHashMap<String, VatLineAccumulator> mainMap,
                               LinkedHashMap<String, VatLineAccumulator> doubleInputMap,
                               Map<String, String> vatCodeNames) {

        String rootCode = entry.getRootVatCode();
        if (rootCode == null) return;

        boolean isDoubleEntry = rules.isDoubleEntry(rootCode);
        boolean isInputAccount = rules.isInputVatAccount(entry.getVatAccountCode());

        // Double-entry input side → goes to the separate map
        if (isDoubleEntry && isInputAccount) {
            BigDecimal vatAmt = applyVatSign(rootCode, entry.getVatAmountNok());
            doubleInputMap.computeIfAbsent(entry.getVatCode(),
                    k -> new VatLineAccumulator(entry, vatCodeNames))
                    .addVat(vatAmt);
            return;
        }

        // Standard line
        BigDecimal basis = applyBaseSign(rootCode, entry.getBaseAmountNok());
        BigDecimal vat   = applyVatSign(rootCode, entry.getVatAmountNok());

        mainMap.computeIfAbsent(entry.getVatCode(),
                k -> new VatLineAccumulator(entry, vatCodeNames))
                .addBasis(basis)
                .addVat(vat);
    }

    private BigDecimal applyBaseSign(String rootCode, BigDecimal amount) {
        if (amount == null) return BigDecimal.ZERO;
        return rules.shouldNegateBase(rootCode) ? amount.negate() : amount;
    }

    private BigDecimal applyVatSign(String rootCode, BigDecimal amount) {
        if (amount == null) return BigDecimal.ZERO;
        if (rules.isZeroVat(rootCode)) return BigDecimal.ZERO;
        return rules.shouldNegateVat(rootCode) ? amount.negate() : amount;
    }

    private BigDecimal emitSection(LinkedHashMap<String, VatLineAccumulator> mainMap,
                                    LinkedHashMap<String, VatLineAccumulator> doubleInputMap,
                                    Set<String> sectionCodes,
                                    String sectionTitle,
                                    List<VatLine> out,
                                    BigDecimal totalVat) {

        for (Map.Entry<String, VatLineAccumulator> e : mainMap.entrySet()) {
            VatLineAccumulator acc = e.getValue();
            if (!sectionCodes.contains(acc.rootVatCode)) continue;

            VatLine line = buildLine(acc, sectionTitle, false);
            if (line.isEmpty()) continue;
            out.add(line);

            if (line.getVatAmount() != null) {
                totalVat = totalVat.add(line.getVatAmount().setScale(0, RoundingMode.DOWN));
            }

            // Emit the double-entry input side immediately after the output line
            if (rules.isDoubleEntry(acc.rootVatCode) && doubleInputMap.containsKey(e.getKey())) {
                VatLineAccumulator inputAcc = doubleInputMap.get(e.getKey());
                VatLine inputLine = buildLine(inputAcc, sectionTitle, true);
                if (!inputLine.isEmpty()) {
                    out.add(inputLine);
                    if (inputLine.getVatAmount() != null) {
                        totalVat = totalVat.add(inputLine.getVatAmount().setScale(0, RoundingMode.DOWN));
                    }
                }
            }
        }

        return totalVat;
    }

    private VatLine buildLine(VatLineAccumulator acc, String sectionTitle, boolean doubleInputSide) {

        String rootCode = acc.rootVatCode;

        // Apply display suppression rules
        BigDecimal basisAmount = rules.hasNullBasis(rootCode) ? null : acc.basisAmount;
        BigDecimal vatAmount   = rules.hasNullVatAmount(rootCode) ? null : acc.vatAmount;
        BigDecimal vatRate     = rules.hasNullVatRate(rootCode) ? null : acc.vatRate;

        // On the input side of a double-entry code, suppress basis and rate
        if (doubleInputSide) {
            basisAmount = null;
            vatRate     = null;
        }

        return VatLine.builder()
                .vatCode(acc.rootVatCode)
                .specificationCode(acc.originalVatCode.equals(acc.rootVatCode) ? null : acc.originalVatCode)
                .vatCodeDescription(acc.vatCodeDescription)
                .basisAmount(basisAmount)
                .vatRate(vatRate)
                .vatAmount(vatAmount)
                .inputVat(acc.isInputVat)
                .sectionTitle(sectionTitle)
                .doubleEntryInputSide(doubleInputSide)
                .build();
    }

    // -----------------------------------------------------------------------
    // Accumulator — mutable helper used only inside this class
    // -----------------------------------------------------------------------

    private static class VatLineAccumulator {
        final String vatCode;          // full code including spec suffix
        final String rootVatCode;      // root code without suffix
        final String originalVatCode;  // same as vatCode for non-spec lines
        final String vatCodeDescription;
        final BigDecimal vatRate;
        final boolean isInputVat;
        BigDecimal basisAmount = BigDecimal.ZERO;
        BigDecimal vatAmount   = BigDecimal.ZERO;

        VatLineAccumulator(LedgerEntry entry, Map<String, String> names) {
            this.vatCode           = entry.getVatCode();
            this.rootVatCode       = entry.getRootVatCode();
            this.originalVatCode   = entry.getVatCode();
            this.vatCodeDescription = names.getOrDefault(entry.getVatBid(), entry.getVatCode());
            this.vatRate            = entry.getVatRate();
            this.isInputVat         = entry.getVatAccountCode() != null
                    && entry.getVatAccountCode().startsWith("271");
        }

        VatLineAccumulator addBasis(BigDecimal delta) {
            basisAmount = basisAmount.add(delta == null ? BigDecimal.ZERO : delta);
            return this;
        }

        VatLineAccumulator addVat(BigDecimal delta) {
            vatAmount = vatAmount.add(delta == null ? BigDecimal.ZERO : delta);
            return this;
        }
    }

    // -----------------------------------------------------------------------
    // Result type
    // -----------------------------------------------------------------------

    /**
     * Output of the aggregation step.
     *
     * @param lines    ordered list of VAT lines ready for XML marshalling
     * @param totalVat net VAT amount: positive = pay, negative = refund
     */
    public record AggregationResult(List<VatLine> lines, BigDecimal totalVat) {

        public boolean hasPaymentDue() {
            return totalVat.compareTo(BigDecimal.ZERO) > 0;
        }

        public boolean hasRefundDue() {
            return totalVat.compareTo(BigDecimal.ZERO) < 0;
        }

        public String paymentDescriptionNorwegian() {
            return hasPaymentDue()
                    ? "Beløp å betale"
                    : "Beløp til gode";
        }
    }
}
