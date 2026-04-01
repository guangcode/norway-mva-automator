package no.skatt.mva.domain.model;

import lombok.Getter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Norwegian VAT code classification rules for MVA-melding.
 *
 * These rules encode how each mva-kode is treated when aggregating
 * ledger entries into the mva-melding XML:
 *
 * <ul>
 *   <li><b>negation</b>  — some codes report amounts with the sign flipped
 *       (output VAT on sales is a liability, so basis is negated)</li>
 *   <li><b>zero codes</b> — codes where the VAT amount is always reported as 0
 *       regardless of what is in the ledger</li>
 *   <li><b>null display</b> — codes where the basis / rate / VAT amount column
 *       is suppressed in the XML and UI</li>
 *   <li><b>double-entry</b> — reverse-charge codes (81, 83, 86, 88, 91) that
 *       generate BOTH an output and an input VAT line in the return</li>
 * </ul>
 *
 * Default values match the production configuration verified against
 * the 2024 Norwegian standard chart of accounts (Norsk Standard Kontoplan).
 *
 * You can override any of these in your {@code application.yml}:
 * <pre>
 * mva:
 *   codes:
 *     double-vat-codes: 81,81J,81T,83,86,88,91
 * </pre>
 *
 * Reference: https://skatteetaten.github.io/mva-meldingen/english/informationmodels/
 */
@Getter
@Component
@ConfigurationProperties(prefix = "mva.codes")
public class VatCodeRules {

    // -----------------------------------------------------------------------
    // Section groupings — determine which section heading a code appears under
    // -----------------------------------------------------------------------

    /**
     * Domestic sales of goods and services.
     * Heading: "Salg av varer og tjenester i Norge"
     * Codes: 3, 3U, 31, 31U, 33, 33U, 5, 5U, 6, 7
     */
    private Set<String> saleOfGoodsAndServicesInNorway =
            Set.of("3","3U","31","31U","33","33U","5","5U","6","7");

    /**
     * Exports.
     * Heading: "Salg av varer og tjenester i utlandet (eksport)"
     * Code: 52
     */
    private Set<String> saleGoodsAndServicesToForeignCountries = Set.of("52");

    /**
     * Domestic purchases.
     * Heading: "Kjøp av varer og tjenester i Norge"
     * Codes: 1, 1Tap, 1J, 1Tilb, 11, 11T, 13, 13T
     */
    private Set<String> buyGoodsAndServicesInNorway =
            Set.of("1","1Tap","1J","1Tilb","11","11T","13","13T");

    /**
     * Imports of goods.
     * Heading: "Kjøp av varer og tjenester i utlandet (import)"
     * Codes: 14, 15, 81, 81J, 81T, 82, 83, 84, 85
     */
    private Set<String> buySuppliesFromAbroad =
            Set.of("14","15","81","81J","81T","82","83","84","85");

    /**
     * Imports of services (reverse charge).
     * Heading: "Kjøp av tjenester fra utlandet (import)"
     * Codes: 86, 87, 88, 89
     */
    private Set<String> buyServicesFromAbroad = Set.of("86","87","88","89");

    /**
     * Fishing, hunting and primary production (fisk m.m.).
     * Codes: 32, 12, 12T
     */
    private Set<String> fishEtc = Set.of("32","12","12T");

    /**
     * Emission allowances and investment gold.
     * Codes: 51, 91, 92
     */
    private Set<String> klimaquotesAndGold = Set.of("51","91","92");

    // -----------------------------------------------------------------------
    // Sign rules — basis and VAT amounts must be negated for these codes
    // -----------------------------------------------------------------------

    /**
     * Codes where the basis amount (grunnlag) must be negated before
     * reporting. Output VAT codes report sales as a positive liability;
     * the underlying basis is negated so the XML shows the expected sign.
     *
     * Production-verified set:
     * 3, 3U, 31, 31U, 33, 33U, 5, 5U, 6, 52, 32, 51, 81, 81J, 81T, 83, 86, 88, 91
     */
    private Set<String> baseNegateCodes =
            Set.of("3","3U","31","31U","33","33U","5","5U","6","52","32","51",
                   "81","81J","81T","83","86","88","91");

    /**
     * Codes where the VAT amount (merverdiavgift) must be negated.
     * Nearly all codes except the special zero/exempt ones.
     */
    private Set<String> vatNegateCodes =
            Set.of("3","3U","31","31U","33","33U",
                   "1","1Tap","1J","1Tilb","11","11T","13","13T","14","15",
                   "81","81J","81T","83","86","88","91","82","84","87","89",
                   "32","12","12T","92");

    /**
     * Codes where the VAT amount is always reported as zero (no tax collected
     * or deducted). The basis may still be non-zero.
     * Codes: 5, 5U, 6, 52, 85, 51
     */
    private Set<String> vatZeroCodes = Set.of("5","5U","6","52","85","51");

    // -----------------------------------------------------------------------
    // Double-entry codes — reverse-charge (snudd avregning)
    // -----------------------------------------------------------------------

    /**
     * Reverse-charge codes that produce both an output VAT entry and a
     * corresponding input VAT deduction entry in the same return.
     *
     * For each such code, the aggregator:
     *   1. Posts the output VAT to the main section.
     *   2. Posts a matching input VAT entry (from input-VAT account codes)
     *      immediately after it.
     *
     * Codes: 81, 81J, 81T, 83, 86, 88, 91
     */
    private Set<String> doubleVatCodes = Set.of("81","81J","81T","83","86","88","91");

    // -----------------------------------------------------------------------
    // Account code sets — used to classify ledger entries as input/output VAT
    // -----------------------------------------------------------------------

    /**
     * Chart-of-accounts codes for input VAT accounts (inngående mva).
     * Entries posted to these accounts are treated as deductible input VAT.
     * Default: 2710–2720 range per Norwegian standard chart of accounts.
     */
    private Set<String> inVatAccountCodes =
            Set.of("2710","2711","2712","2713","2714","2715","2716","2718","2719","2720");

    /**
     * Chart-of-accounts codes for output VAT accounts (utgående mva).
     * Entries posted to these accounts are treated as collected output VAT.
     * Default: 2700–2708 range.
     */
    private Set<String> outVatAccountCodes =
            Set.of("2700","2701","2702","2703","2704","2705","2706","2707","2708");

    // -----------------------------------------------------------------------
    // Display suppression rules
    // -----------------------------------------------------------------------

    /**
     * Codes where the basis amount column is hidden (not included in XML).
     * Codes: 1, 1Tap, 1J, 1Tilb, 11, 11T, 13, 13T, 14, 15, 12, 12T
     */
    private Set<String> nullBasicCodes =
            Set.of("1","1Tap","1J","1Tilb","11","11T","13","13T","14","15","12","12T");

    /**
     * Codes where the VAT rate column is hidden.
     * Codes: 5, 5U, 6, 52, 1, 1Tap, 1J, 1Tilb, 11, 11T, 13, 13T, 14, 15, 85, 12, 12T, 51
     */
    private Set<String> nullVatRateCodes =
            Set.of("5","5U","6","52","1","1Tap","1J","1Tilb","11","11T","13","13T",
                   "14","15","85","12","12T","51");

    /**
     * Codes where the VAT amount column is suppressed in the UI
     * (but IS included in the XML at zero value).
     * Note: only used for display — vatZeroCodes governs the XML value.
     */
    private Set<String> nullVatCodes = Set.of();

    // -----------------------------------------------------------------------
    // Zero-rate codes — reported with sats="0" in the XML
    // -----------------------------------------------------------------------

    /**
     * Codes that must include {@code sats = "0"} in the mva-melding XML.
     * Codes: 5, 5U, 6, 7, 20, 51, 52, 85
     */
    private Set<String> zeroVatCodes = Set.of("5","5U","6","7","20","51","52","85");

    // -----------------------------------------------------------------------
    // Specification codes — require a spesifikasjon element in the XML
    // -----------------------------------------------------------------------

    /**
     * All codes that carry a specification suffix and therefore need
     * the {@code spesifikasjon} XML element populated.
     */
    private Set<String> allSpecificationCodes =
            Set.of("1Tap","1J","1Tilb","11T","12T","13T","3U","31U","33U","5U","81J","81T");

    // -----------------------------------------------------------------------
    // Special query codes — these codes need a targeted DB query
    // -----------------------------------------------------------------------

    /**
     * Codes that require a specialised ledger query (not covered by the
     * standard all-VAT-codes query).
     * Codes: 85, 5, 51, 52, 5U, 6
     */
    private Set<String> specificQueryCodes = Set.of("85","5","51","52","5U","6");

    // -----------------------------------------------------------------------
    // All codes set — union of all section groups
    // -----------------------------------------------------------------------

    /**
     * Complete set of all mva-kode root codes.
     * Used to build the SQL IN clause for the ledger query.
     */
    private Set<String> allVatReturnCodes = Set.of(
            "3","3U","31","31U","33","33U","5","5U","6","7","52",
            "1","1Tap","1J","1Tilb","11","11T","13","13T",
            "81","81J","81T","82","83","84","85","14","15",
            "86","87","88","89",
            "32","12","12T",
            "51","91","92"
    );

    // -----------------------------------------------------------------------
    // MVA-spesifikasjon display rules (for the specification report, not the filing)
    // -----------------------------------------------------------------------

    /** Output VAT codes for the specification report. */
    private LinkedHashSet<String> specOutVatCodes = new LinkedHashSet<>(
            Set.of("3","3U","31","31U","32","33","33U","5","5U","51","52","6","84","85","87","89","92"));

    /** Output no-VAT codes for the specification report. */
    private LinkedHashSet<String> specOutNullVatCodes = new LinkedHashSet<>(
            Set.of("5","5U","51","52","6","82","85"));

    /** Input VAT codes for the specification report. */
    private LinkedHashSet<String> specInVatCodes = new LinkedHashSet<>(
            Set.of("1","11","12","13","14","15"));

    /** Non-reportable / null VAT codes for the specification report. */
    private LinkedHashSet<String> specNullVatCodes = new LinkedHashSet<>(
            Set.of("0","7","20","21","22"));

    /** All non-reportable codes (spec report). */
    private LinkedHashSet<String> specAllNullVatCodes = new LinkedHashSet<>(
            Set.of("0","7","20","21","22","5","5U","51","52","6","82","85"));

    /** Non-reportable codes excluding in/out groups. */
    private LinkedHashSet<String> specExcludeNullVatCodes = new LinkedHashSet<>(
            Set.of("5","5U","51","52","6","82","85"));

    /** Hide VAT rate in spec report. */
    private LinkedHashSet<String> specHideVatRateCodes = new LinkedHashSet<>(
            Set.of("5","5U","51","52","6","85","0","7","20"));

    /** Hide basis amount in spec report for these codes. */
    private LinkedHashSet<String> specHideBasicCodes = new LinkedHashSet<>(Set.of("14","15"));

    /** Hide VAT amount in spec report for these codes. */
    private LinkedHashSet<String> specHideVatCodes = new LinkedHashSet<>(
            Set.of("5","5U","51","52","6","85","0","7","20","21","22"));

    /** Negate basis in spec report for these codes. */
    private Set<String> specBaseNegateCodes = Set.of("85","82","84","87","89","92");

    /** Hide sum-basis row in spec report for these codes. */
    private LinkedHashSet<String> specHideSumBasicCodes = new LinkedHashSet<>(Set.of("14","15"));

    // -----------------------------------------------------------------------
    // Convenience helpers
    // -----------------------------------------------------------------------

    public boolean isInputVatAccount(String accountCode) {
        return inVatAccountCodes.contains(accountCode);
    }

    public boolean isOutputVatAccount(String accountCode) {
        return outVatAccountCodes.contains(accountCode);
    }

    public boolean isDoubleEntry(String rootVatCode) {
        return doubleVatCodes.contains(rootVatCode);
    }

    public boolean shouldNegateBase(String rootVatCode) {
        return baseNegateCodes.contains(rootVatCode);
    }

    public boolean shouldNegateVat(String rootVatCode) {
        return vatNegateCodes.contains(rootVatCode);
    }

    public boolean isZeroVat(String rootVatCode) {
        return vatZeroCodes.contains(rootVatCode);
    }

    public boolean hasNullBasis(String rootVatCode) {
        return nullBasicCodes.contains(rootVatCode);
    }

    public boolean hasNullVatRate(String rootVatCode) {
        return nullVatRateCodes.contains(rootVatCode);
    }

    public boolean hasNullVatAmount(String rootVatCode) {
        return nullVatCodes.contains(rootVatCode);
    }

    public boolean isZeroRateForXml(String rootVatCode) {
        return zeroVatCodes.contains(rootVatCode);
    }
}
