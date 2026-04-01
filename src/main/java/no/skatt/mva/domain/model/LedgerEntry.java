package no.skatt.mva.domain.model;

import lombok.Builder;
import lombok.Getter;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * One accounting document detail line from the host application's ledger.
 *
 * This is the data that flows into {@link no.skatt.mva.application.service.VatLineAggregator}.
 * The host application populates these from whatever database / journal structure
 * it uses — MyBatis, JPA, JDBC, doesn't matter.
 *
 * The aggregator reads the fields below and applies the Norwegian VAT code
 * classification rules (negate/zero/double-entry) from {@link VatCodeRules}
 * to produce a list of {@link VatLine} objects ready for XML generation.
 */
@Getter
@Builder
public class LedgerEntry {

    /**
     * Posting date (bokføringsdato). Used to select entries within the
     * period's docStartDate–docEndDate range.
     */
    private final LocalDate recordDate;

    /**
     * Voucher / bilagsnummer. Informational — not required for filing
     * but useful for drill-down in the host application.
     */
    private final String voucher;

    /**
     * Chart-of-account code (kontonummer) for the VAT account.
     * Used to determine whether this is an input or output VAT entry.
     * Example: "2700" (output), "2710" (input).
     */
    private final String vatAccountCode;

    /**
     * VAT code (mva-kode) as configured in the chart of accounts.
     * May include specification suffix (e.g. "3U", "81J").
     */
    private final String vatCode;

    /**
     * Root VAT code — the numeric prefix without the specification suffix.
     * Pre-computed by the host application or derived by this library.
     * Example: "3U" → root is "3", "81J" → root is "81".
     */
    private final String rootVatCode;

    /**
     * Amount in NOK of the VAT portion of this posting.
     * Sign convention: positive for output VAT (a liability),
     * negative for input VAT (an asset / deduction).
     */
    private final BigDecimal vatAmountNok;

    /**
     * Tax base amount in NOK (grunnlaget / the pre-VAT amount).
     * May be null for entries that only post the VAT portion.
     */
    private final BigDecimal baseAmountNok;

    /**
     * VAT rate as a percentage (e.g. 25.00).
     * Null for zero-rated / exempt codes.
     */
    private final BigDecimal vatRate;

    /**
     * The organisation's internal VAT code BID / UUID (for resolving
     * the human-readable name from the chart of accounts).
     */
    private final String vatBid;

    /**
     * Chart-of-account code for the base amount side of the posting.
     * Used to group entries in the MVA-spesifikasjon report.
     */
    private final String baseVatCode;

    /**
     * Department / cost centre BID, if department-level reporting is needed.
     */
    private final String departmentBid;

    /**
     * True when this entry was posted AFTER the period's filing cutoff date
     * but still belongs to the period (e.g. late bookings).
     * The aggregator uses this to handle the returnDate filter.
     */
    private final boolean postedAfterCutoff;
}
