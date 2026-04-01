package no.skatt.mva.domain.model;

import lombok.Builder;
import lombok.Getter;
import lombok.With;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * Represents one MVA filing period for a given organisation.
 *
 * A period is uniquely identified by (organisationNumber, year, periodType, periodIndex).
 * The lifecycle follows the Norwegian MVA process:
 *
 *   INIT → VALIDATED → SUBMITTED → SIGNED → FEEDBACK_RECEIVED
 *
 * Immutable value object — use {@code with*()} builders to produce updated copies.
 * The host application is responsible for persisting state between steps.
 */
@Getter
@Builder(toBuilder = true)
@With
public class VatPeriod {

    // --- Identity ---

    /** Your system's unique identifier for this period. Any non-null string. */
    private final String periodId;

    /** Organisation number (organisasjonsnummer), 9 digits. */
    private final String organisationNumber;

    // --- Period definition ---

    /** Calendar year, e.g. 2024. */
    private final int year;

    /**
     * How often the organisation reports VAT.
     * MONTHLY = 12 periods/year, TWO_MONTHLY = 6, YEARLY = 1.
     */
    private final ReportingFrequency frequency;

    /**
     * Report type as registered with Skatteetaten.
     * Most businesses use GENERAL. Fishing, power and primary production
     * use their respective specialised types.
     */
    private final VatReportType reportType;

    /**
     * 1-based index within the year for this period.
     * Monthly: 1–12. Two-monthly: 1–6. Yearly: always 1.
     */
    private final int periodIndex;

    /** First day of the period's accounting date range. */
    private final LocalDate docStartDate;

    /** Last day of the period's accounting date range. */
    private final LocalDate docEndDate;

    /** Latest date by which the return must be filed (Skatteetaten deadline). */
    private final LocalDate filingDeadline;

    // --- Filing state ---

    /** Current overall state of this filing. */
    @Builder.Default
    private final FilingState filingState = FilingState.INIT;

    /** Altinn instance URL, populated after {@link FilingState#SUBMITTED}. */
    private final String altinnInstanceUrl;

    /** Full Altinn instance JSON (serialised), stored for subsequent API calls. */
    private final String altinnInstanceJson;

    /** Raw validated XML (mva-melding), populated after Skatteetaten validation. */
    private final String validatedXml;

    /** When the return was actually submitted (set on SUBMITTED transition). */
    private final LocalDateTime submittedAt;

    // --- Feedback (returned by Altinn after Skatteetaten processes the filing) ---

    /** Amount to pay (positive) or refund (negative), in NOK. Populated from feedback XML. */
    private final BigDecimal paymentAmount;

    /** KID reference number for the bank transfer. */
    private final String paymentKid;

    /** Norwegian bank account number for payment. */
    private final String paymentBankAccount;

    /** IBAN for international payment. */
    private final String paymentIban;

    /** BIC/SWIFT of Skatteetaten's bank. */
    private final String paymentBic;

    /** Name/address of payee ("Skatteetaten"). */
    private final String paymentAddress;

    /** Payment deadline (from feedback XML). */
    private final LocalDate paymentDeadline;

    // --- Versioning (for amended returns) ---

    /**
     * If this period supersedes an earlier submission, the earlier period's ID.
     * Null for first-time filings.
     */
    private final String supersededPeriodId;

    /** True when this period has been superseded by a newer amended return. */
    @Builder.Default
    private final boolean superseded = false;

    /** Error message from the last failed step, for display to the user. */
    private final String lastError;

    // --- Convenience helpers ---

    public boolean isAmended() {
        return supersededPeriodId != null;
    }

    public boolean hasPaymentDue() {
        return paymentAmount != null && paymentAmount.compareTo(BigDecimal.ZERO) > 0;
    }

    public boolean isReadyToFile() {
        return filingState == FilingState.INIT
                || filingState == FilingState.VALIDATION_FAILED
                || filingState == FilingState.SUBMISSION_FAILED;
    }
}
