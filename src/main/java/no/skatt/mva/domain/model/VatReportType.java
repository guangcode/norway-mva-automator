package no.skatt.mva.domain.model;

/**
 * MVA report category (meldingskategori) as defined by Skatteetaten.
 *
 * The value maps directly to the {@code meldingskategori} field in the
 * mva-melding XML and the Altinn submission payload.
 *
 * Reference: https://skatteetaten.github.io/mva-meldingen/english/informationmodels/
 */
public enum VatReportType {

    /**
     * Standard VAT return — used by most businesses.
     * XML value: "alminnelig"
     */
    GENERAL("alminnelig", 1),

    /**
     * Primary production (agriculture, forestry etc.).
     * XML value: "primaernaeringsliberasjonsberettiget"
     */
    PRIMARY_PRODUCTION("primaernaeringsliberasjonsberettiget", 2),

    /**
     * Fishing and hunting.
     * XML value: "fiskOgJakt"
     */
    FISHING_AND_HUNTING("fiskOgJakt", 3),

    /**
     * Power companies (kraft) — special rules apply.
     * XML value: "kraftforetak"
     */
    POWER_COMPANY("kraftforetak", 4),

    /**
     * Reversed tax liability (omvendt avgiftsplikt).
     * XML value: "omvendtAvgiftsplikt"
     */
    REVERSED_LIABILITY("omvendtAvgiftsplikt", 5);

    /** Value used in the mva-melding XML. */
    public final String xmlValue;

    /** Legacy integer code used internally. */
    public final int code;

    VatReportType(String xmlValue, int code) {
        this.xmlValue = xmlValue;
        this.code = code;
    }

    public static VatReportType fromCode(int code) {
        for (VatReportType t : values()) {
            if (t.code == code) return t;
        }
        throw new IllegalArgumentException("Unknown VatReportType code: " + code);
    }
}
