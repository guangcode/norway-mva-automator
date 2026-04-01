package no.skatt.mva.domain.model;

import lombok.Builder;
import lombok.Getter;

import java.math.BigDecimal;

/**
 * One aggregated line in the MVA return — corresponds to one
 * {@code mvaSpesifikasjonslinje} element in the mva-melding XML.
 *
 * This object is the output of the tax aggregation step
 * ({@link no.skatt.mva.application.service.VatLineAggregator}) and
 * the input for XML generation.
 *
 * <h3>Norwegian VAT code classification</h3>
 * Codes are the "root" mva-kode values defined by Skatteetaten.
 * Examples:
 * <ul>
 *   <li>3, 31, 33 — domestic sales at 25%/15%/12%</li>
 *   <li>5, 6, 7   — zero-rated / exempt sales</li>
 *   <li>1, 11, 13 — domestic purchases (deductible input VAT)</li>
 *   <li>81, 83    — reverse-charge purchases from abroad (both output + input)</li>
 *   <li>86, 87    — services from abroad</li>
 * </ul>
 * Specification suffixes (U = uttak/withdrawal, J = justering/adjustment,
 * Tap = tapPåKrav/bad debt, Tilb = tilbakeføring/reversal) are tracked via
 * the {@link #specificationCode} field.
 */
@Getter
@Builder
public class VatLine {

    /**
     * Root MVA code without specification suffix (e.g. "3", "81", "1").
     * Maps to {@code mvaKode} in the XML.
     */
    private final String vatCode;

    /**
     * Original code as entered in the ledger, including specification suffix
     * (e.g. "3U", "81J", "1Tap"). Null for lines without a specification.
     * Maps to the {@code spesifikasjon} field in the XML if set.
     */
    private final String specificationCode;

    /**
     * Human-readable name of the VAT code from the chart of accounts.
     * Maps to {@code mvaKodeRegnskapsystem} in the XML.
     */
    private final String vatCodeDescription;

    /**
     * Tax base amount in NOK (grunnlag). Null for codes that have no basis
     * (codes in nullBasicCodes configuration, e.g. 1, 11, 13, 14, 15).
     */
    private final BigDecimal basisAmount;

    /**
     * VAT rate as a percentage (e.g. 25.00 for 25%).
     * Null for zero-rated and exempt codes.
     */
    private final BigDecimal vatRate;

    /**
     * Calculated VAT amount in NOK (merverdiavgift).
     * Null for codes where the VAT amount is not reported (nullVatCodes).
     */
    private final BigDecimal vatAmount;

    /**
     * Whether this line represents an input VAT (fradragsberettiget) entry.
     * True for codes backed by inVatCodes account codes; false for output VAT.
     */
    private final boolean inputVat;

    /**
     * User-supplied free-text remark for this line.
     * Maps to {@code merknad.beskrivelse} in the XML when non-null.
     */
    private final String remarkNote;

    /**
     * Predefined remark category name (from Skatteetaten's list).
     * Maps to {@code merknad.utvalgtMerknad} in the XML when non-null and
     * {@code remarkNote} is null.
     * Must be a valid value from Skatteetaten's enumeration (lowercase).
     */
    private final String remarkCategoryName;

    /**
     * Section heading this line belongs to, for display purposes only.
     * Not included in the XML.
     * Examples: "Salg av varer og tjenester i Norge",
     *           "Kjøp av varer og tjenester i utlandet (import)"
     */
    private final String sectionTitle;

    /**
     * Double-entry codes produce two lines: one for the output VAT obligation
     * (e.g. code 81) and one for the corresponding input VAT deduction
     * (the same code but against an input-VAT account).
     * This flag marks the "input side" of a double-entry line.
     *
     * Affected codes: 81, 81J, 81T, 83, 86, 88, 91.
     */
    private final boolean doubleEntryInputSide;

    // --- Convenience ---

    /** True when both basis and VAT amount are zero or null. */
    public boolean isEmpty() {
        boolean zeroBasis = basisAmount == null || basisAmount.compareTo(BigDecimal.ZERO) == 0;
        boolean zeroVat   = vatAmount   == null || vatAmount.compareTo(BigDecimal.ZERO) == 0;
        return zeroBasis && zeroVat;
    }

    /** The specification string to embed in the XML, or null. */
    public String xmlSpecification() {
        if (specificationCode == null) return null;
        // Map known specification codes to their Skatteetaten XML values
        return switch (specificationCode) {
            case "1Tap",  "11T", "13T" -> "tapPåKrav";
            case "1J",    "81J"        -> "justering";
            case "1Tilb", "81T"        -> "tilbakeføringAvInngåendeMerverdiavgift";
            case "3U",    "31U", "33U",
                 "5U"                  -> "uttak";
            default                    -> null;
        };
    }
}
