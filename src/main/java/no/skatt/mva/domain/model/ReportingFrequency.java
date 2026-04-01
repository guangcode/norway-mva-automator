package no.skatt.mva.domain.model;

/**
 * How often the organisation files VAT returns.
 *
 * Skatteetaten assigns this based on annual turnover:
 *   - YEARLY      : turnover ≤ 1 MNOK (primary production, fishing etc.)
 *   - TWO_MONTHLY : default for most businesses — 6 periods per year
 *   - MONTHLY     : voluntary, or required above certain thresholds
 */
public enum ReportingFrequency {

    MONTHLY(1),
    TWO_MONTHLY(2),
    YEARLY(12);

    /** Number of calendar months per period. */
    public final int monthsPerPeriod;

    ReportingFrequency(int monthsPerPeriod) {
        this.monthsPerPeriod = monthsPerPeriod;
    }

    /** Total number of filing periods per year. */
    public int periodsPerYear() {
        return 12 / monthsPerPeriod;
    }
}
