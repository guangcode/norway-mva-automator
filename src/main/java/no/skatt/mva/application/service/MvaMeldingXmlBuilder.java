package no.skatt.mva.application.service;

import lombok.extern.slf4j.Slf4j;
import no.skatt.mva.domain.model.*;
import no.skatt.mva.domain.port.LedgerPort;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.UUID;

/**
 * Builds the mva-melding data object that is sent to Skatteetaten for
 * validation and then to Altinn for filing.
 *
 * The output of this class is a plain Java object graph ({@link MvaMelding})
 * which the infrastructure layer serialises to XML via JAXB. Keeping the
 * object construction here (in the application layer) means the business
 * logic is testable without a JAXB context.
 *
 * <h3>Field mapping to Skatteetaten XML spec</h3>
 * <pre>
 * MvaMelding
 *   innsending
 *     regnskapssystemsreferanse  → UUID (unique per submission)
 *     regnskapssystem
 *       systemnavn               → "mva-melding-java"
 *       systemversjon            → library version
 *   skattepliktig
 *     organisasjonsnummer        → company org number
 *   meldingskategori             → "alminnelig" / "fiskOgJakt" / etc.
 *   merknad                      → optional remark (free text or predefined code)
 *   skattegrunnlagOgBeregnetSkatt
 *     skattleggingsperiode
 *       aar                      → year
 *       periode
 *         skattleggingsperiodeMaaned    → for MONTHLY
 *         skattleggingsperiodeToMaaneder → for TWO_MONTHLY
 *         skattleggingsperiodeAar        → for YEARLY
 *     fastsattMerverdiavgift     → total net VAT (rounded to NOK integer)
 *     mvaSpesifikasjonslinje[]   → one per VatLine
 *       mvaKode                  → rootVatCode
 *       spesifikasjon            → specification string (optional)
 *       mvaKodeRegnskapsystem    → vatCodeDescription (optional)
 *       grunnlag                 → basisAmount (omitted when null)
 *       sats                     → vatRate as string, "0" for zero-rated, omitted when null
 *       merverdiavgift           → vatAmount rounded to integer
 *       merknad                  → per-line remark (optional)
 *   betalingsinformasjon         → empty at submission time, populated in feedback
 * </pre>
 */
@Service
@Slf4j
public class MvaMeldingXmlBuilder {

    private static final String SYSTEM_NAME    = "mva-melding-java";
    private static final String SYSTEM_VERSION = "1.0.0";

    /**
     * Build the mva-melding data object for a period.
     *
     * @param period      the filing period
     * @param result      aggregated tax lines
     * @param companyInfo company name and submitter details
     * @param remark      optional free-text remark for the entire return
     * @param remarkCode  optional predefined remark code (lowercase Skatteetaten value)
     * @return the mva-melding data object
     */
    public MvaMelding build(VatPeriod period,
                             VatLineAggregator.AggregationResult result,
                             LedgerPort.CompanyInfo companyInfo,
                             String remark,
                             String remarkCode) {

        MvaMelding melding = new MvaMelding();

        // --- innsending (submission metadata) ---
        melding.submissionReference = UUID.randomUUID().toString();
        melding.systemName    = SYSTEM_NAME;
        melding.systemVersion = SYSTEM_VERSION;

        // --- skattepliktig ---
        melding.organisationNumber = companyInfo.organisationNumber();

        // --- meldingskategori ---
        melding.reportCategory = period.getReportType().xmlValue;

        // --- merknad (return-level remark) ---
        if (remark != null && !remark.isBlank()) {
            melding.remarkNote = remark;
        } else if (remarkCode != null && !remarkCode.isBlank()) {
            melding.remarkCode = remarkCode.toLowerCase();
        }

        // --- skattleggingsperiode ---
        melding.year        = period.getYear();
        melding.periodType  = period.getFrequency();
        melding.periodIndex = period.getPeriodIndex();

        // --- fastsattMerverdiavgift ---
        melding.totalNetVat = result.totalVat().setScale(0, RoundingMode.DOWN);

        // --- mvaSpesifikasjonslinje ---
        for (VatLine line : result.lines()) {
            if (line.isEmpty()) continue;

            MvaMelding.LineSpec spec = new MvaMelding.LineSpec();
            spec.vatCode         = line.getVatCode();
            spec.specification   = line.xmlSpecification();
            spec.vatCodeName     = line.getVatCodeDescription();

            // basis — omit when null (suppressed codes)
            if (line.getBasisAmount() != null && line.getBasisAmount().compareTo(BigDecimal.ZERO) != 0) {
                spec.basisAmount = line.getBasisAmount();
            }

            // VAT amount — always present, rounded to integer
            spec.vatAmount = (line.getVatAmount() == null ? BigDecimal.ZERO : line.getVatAmount())
                    .setScale(0, RoundingMode.DOWN);

            // VAT rate — "0" for zero-rated, omitted when null
            if (line.getVatRate() != null) {
                spec.vatRate = formatRate(line.getVatRate());
            }

            // Per-line remark
            if (line.getRemarkNote() != null && !line.getRemarkNote().isBlank()) {
                spec.remarkNote = line.getRemarkNote();
            } else if (line.getRemarkCategoryName() != null && !line.getRemarkCategoryName().isBlank()) {
                spec.remarkCode = line.getRemarkCategoryName().toLowerCase();
            }

            melding.lines.add(spec);
        }

        return melding;
    }

    /** Format VAT rate: drop trailing zeros but keep at least one decimal. */
    private String formatRate(BigDecimal rate) {
        return rate.stripTrailingZeros().toPlainString();
    }

    // -----------------------------------------------------------------------
    // Data carrier — plain Java, no JAXB annotations here
    // The infrastructure XmlMarshaller converts this to the actual XML.
    // -----------------------------------------------------------------------

    /**
     * Plain Java representation of the mva-melding data.
     * No JAXB or JSON annotations — those live in the infrastructure layer.
     */
    public static class MvaMelding {
        public String submissionReference;
        public String systemName;
        public String systemVersion;
        public String organisationNumber;
        public String reportCategory;
        public String remarkNote;
        public String remarkCode;
        public int year;
        public ReportingFrequency periodType;
        public int periodIndex;
        public BigDecimal totalNetVat;
        public final java.util.List<LineSpec> lines = new java.util.ArrayList<>();

        /** One mvaSpesifikasjonslinje. */
        public static class LineSpec {
            public String     vatCode;
            public String     specification;  // spesifikasjon
            public String     vatCodeName;    // mvaKodeRegnskapsystem
            public BigDecimal basisAmount;    // grunnlag — null means omit
            public String     vatRate;        // sats as string — null means omit
            public BigDecimal vatAmount;      // merverdiavgift
            public String     remarkNote;     // merknad.beskrivelse
            public String     remarkCode;     // merknad.utvalgtMerknad
        }
    }
}
