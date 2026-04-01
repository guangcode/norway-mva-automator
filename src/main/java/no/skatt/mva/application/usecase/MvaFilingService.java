package no.skatt.mva.application.usecase;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.skatt.mva.application.service.*;
import no.skatt.mva.domain.model.*;
import no.skatt.mva.domain.port.*;
import no.skatt.mva.infrastructure.altinn.AltinnClient;
import no.skatt.mva.infrastructure.idporten.IdPortenClient;
import no.skatt.mva.infrastructure.xml.MvaXmlMarshaller;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Main use-case service — the single entry point for all MVA filing operations.
 *
 * Orchestrates the 15-step Norwegian MVA filing flow:
 *
 * <ol>
 *   <li>{@link #initialisePeriods} — generate the year's filing calendar</li>
 *   <li>{@link #getVatLines} — fetch and aggregate ledger data into tax lines</li>
 *   <li>{@link #validate} — submit to Skatteetaten's validate endpoint</li>
 *   <li>{@link #getLoginUrl} — generate ID-porten PKCE login URL</li>
 *   <li>User logs in → callback → {@link #handleLoginCallback} stores Altinn token</li>
 *   <li>{@link #submit} — create Altinn instance</li>
 *   <li>{@link #sign} — upload mva-melding XML and sign</li>
 *   <li>{@link #uploadAttachments} — upload any user-supplied attachments</li>
 *   <li>{@link #completeData} — tell Altinn all data is uploaded</li>
 *   <li>{@link #completeReturn} — send final completion signal</li>
 *   <li>{@link #pollFeedback} — poll for Skatteetaten feedback (async)</li>
 * </ol>
 *
 * <h3>Typical caller code</h3>
 * <pre>{@code
 * // Step 1: initialise periods for the year
 * List<VatPeriod> periods = filingService.initialisePeriods(orgNo, 2024, freq, type, holidays);
 * myRepo.saveAll(periods);
 *
 * // Step 2: for a specific period, validate
 * VatPeriod period = myRepo.findById(periodId);
 * VatPeriod updated = filingService.validate(period, "optional-remark", null);
 * myRepo.save(updated);
 *
 * // Steps 3-4: get login URL and redirect user
 * String loginUrl = filingService.getLoginUrl(period, userId, callbackUrl);
 * // → redirect user to loginUrl
 *
 * // Step 5 (in your /callback controller):
 * filingService.handleLoginCallback(code, state);
 *
 * // Steps 6-11: submit → sign → complete → poll
 * updated = filingService.submitAndSign(period, userId);
 * myRepo.save(updated);
 * }</pre>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class MvaFilingService {

    private final VatLineAggregator    aggregator;
    private final PeriodInitialiser    initialiser;
    private final MvaMeldingXmlBuilder xmlBuilder;
    private final MvaXmlMarshaller     marshaller;
    private final IdPortenClient       idPortenClient;
    private final AltinnClient         altinnClient;
    private final LedgerPort           ledgerPort;
    private final TokenStore           tokenStore;
    private final no.skatt.mva.domain.model.VatCodeRules vatCodeRules;

    // -----------------------------------------------------------------------
    // Step 1: Initialise periods
    // -----------------------------------------------------------------------

    /**
     * Generate the list of filing periods for a year.
     * Call this once per year when the user registers for MVA or when
     * their reporting settings change.
     *
     * @return list of periods with INIT state; persist these in your database
     */
    public List<VatPeriod> initialisePeriods(String organisationNumber,
                                              int year,
                                              ReportingFrequency frequency,
                                              VatReportType reportType,
                                              PeriodInitialiser.HolidayCalendar holidays) {
        return initialiser.initialisePeriods(organisationNumber, year, frequency, reportType, holidays);
    }

    // -----------------------------------------------------------------------
    // Step 2: Get tax lines (for UI display before filing)
    // -----------------------------------------------------------------------

    /**
     * Fetch and aggregate ledger data into MVA return lines.
     * Call this to show the user what will be filed before they start
     * the actual filing steps.
     *
     * @param period  the filing period
     * @return aggregated result; use result.lines() for display, result.totalVat() for summary
     */
    public VatLineAggregator.AggregationResult getVatLines(VatPeriod period) {
        List<LedgerEntry> entries = ledgerPort.findVatEntries(period, getCodeRules());
        return aggregator.aggregate(period, entries);
    }

    // -----------------------------------------------------------------------
    // Step 3: Validate with Skatteetaten
    // -----------------------------------------------------------------------

    /**
     * Submit tax lines to Skatteetaten's validation endpoint.
     *
     * On success, returns an updated period with state VALIDATED and
     * {@link VatPeriod#getValidatedXml()} populated.
     * On failure, returns period with state VALIDATION_FAILED and error in lastError.
     *
     * @param period      period to validate
     * @param remarkNote  optional free-text remark
     * @param remarkCode  optional predefined remark code
     * @return updated period — persist this
     */
    public VatPeriod validate(VatPeriod period, String remarkNote, String remarkCode) {

        VatLineAggregator.AggregationResult result = getVatLines(period);
        LedgerPort.CompanyInfo company = ledgerPort.getCompanyInfo(period.getOrganisationNumber());

        MvaMeldingXmlBuilder.MvaMelding melding = xmlBuilder.build(
                period, result, company, remarkNote, remarkCode);

        String xml = marshaller.toValidationXml(melding);

        try {
            String validatedXml = altinnClient.validate(xml, period.getOrganisationNumber());
            return period.toBuilder()
                    .filingState(FilingState.VALIDATED)
                    .validatedXml(validatedXml)
                    .lastError(null)
                    .build();
        } catch (MvaFilingException e) {
            log.warn("Validation failed for period {}: {}", period.getPeriodId(), e.getMessage());
            return period.toBuilder()
                    .filingState(FilingState.VALIDATION_FAILED)
                    .lastError(e.getMessage())
                    .build();
        }
    }

    // -----------------------------------------------------------------------
    // Steps 4–5: ID-porten login
    // -----------------------------------------------------------------------

    /**
     * Generate the ID-porten PKCE login URL.
     * Redirect the user's browser to this URL.
     * The code-verifier is stored in the token cache under the state key.
     *
     * @param period      the period the user is filing
     * @param userId      your application's user ID (for cache key)
     * @param callbackUrl the URL ID-porten will redirect back to
     * @return the ID-porten authorization URL
     */
    public String getLoginUrl(VatPeriod period, String userId, String callbackUrl) {
        return idPortenClient.buildLoginUrl(period, userId, callbackUrl);
    }

    /**
     * Handle the ID-porten callback.
     * Exchanges the authorization code for an ID-porten token,
     * then exchanges that for an Altinn token.
     * Stores the Altinn token in the cache.
     *
     * @param code  authorization code from ID-porten
     * @param state state parameter (used to retrieve the code-verifier from cache)
     */
    public void handleLoginCallback(String code, String state) {
        idPortenClient.handleCallback(code, state);
    }

    /**
     * Check whether the user already has a valid Altinn session.
     *
     * @param userId your application's user ID
     * @return true if an Altinn token exists in the cache
     */
    public boolean isLoggedIn(String userId) {
        return tokenStore.exists(TokenStore.altinnTokenKey(userId));
    }

    // -----------------------------------------------------------------------
    // Steps 6–10: Submit and sign (combined happy path)
    // -----------------------------------------------------------------------

    /**
     * Run the complete submission + signing flow in one call.
     * Suitable for a synchronous "submit" button — if any step fails,
     * the returned period contains the failure state and error message.
     *
     * Internal sequence:
     * <ol>
     *   <li>Validate (if not already VALIDATED)</li>
     *   <li>Create Altinn instance</li>
     *   <li>Upload and sign mva-melding XML</li>
     *   <li>Complete data (no attachments)</li>
     *   <li>Complete return</li>
     * </ol>
     *
     * After this returns, the period will be in UPLOAD_COMPLETE state.
     * Schedule a background job to call {@link #pollFeedback} periodically.
     *
     * @param period period to file (should be VALIDATED or INIT)
     * @param userId user performing the filing (needs an Altinn session)
     * @return updated period — persist this
     */
    public VatPeriod submitAndSign(VatPeriod period, String userId) {
        VatPeriod current = period;

        // Validate first if not already done
        if (current.getFilingState() != FilingState.VALIDATED) {
            current = validate(current, null, null);
            if (current.getFilingState() == FilingState.VALIDATION_FAILED) {
                return current;
            }
        }

        // Create Altinn instance
        current = submitToAltinn(current, userId);
        if (current.getFilingState() == FilingState.SUBMISSION_FAILED) return current;

        // Sign
        current = signInAltinn(current, userId);
        if (current.getFilingState() == FilingState.SIGN_FAILED) return current;

        // Complete data (no attachments in this path)
        current = completeData(current, userId);
        if (current.getFilingState() == FilingState.DATA_COMPLETE_FAILED) return current;

        // Complete return
        return completeReturn(current, userId);
    }

    /**
     * Submit with attachments — call this instead of {@link #submitAndSign}
     * when the user has uploaded attachment files.
     *
     * @param period      period to file
     * @param userId      filing user
     * @param attachments list of attachments to upload
     * @return updated period
     */
    public VatPeriod submitSignAndAttach(VatPeriod period, String userId,
                                          List<AttachmentInput> attachments) {
        VatPeriod current = period;

        if (current.getFilingState() != FilingState.VALIDATED) {
            current = validate(current, null, null);
            if (current.getFilingState() == FilingState.VALIDATION_FAILED) return current;
        }

        current = submitToAltinn(current, userId);
        if (current.getFilingState() == FilingState.SUBMISSION_FAILED) return current;

        current = signInAltinn(current, userId);
        if (current.getFilingState() == FilingState.SIGN_FAILED) return current;

        current = uploadAttachments(current, userId, attachments);

        current = completeData(current, userId);
        if (current.getFilingState() == FilingState.DATA_COMPLETE_FAILED) return current;

        return completeReturn(current, userId);
    }

    // -----------------------------------------------------------------------
    // Step 11: Poll for feedback (call from a scheduler every 5 minutes)
    // -----------------------------------------------------------------------

    /**
     * Poll Altinn for Skatteetaten's processing feedback.
     *
     * Call this from a scheduled job after the period reaches UPLOAD_COMPLETE.
     * When feedback is available, the period transitions to FEEDBACK_RECEIVED
     * and payment details are populated.
     *
     * Returns the period unchanged if feedback is not yet available.
     *
     * @param period  period in UPLOAD_COMPLETE state
     * @param userId  the user who filed (needed for Altinn token lookup)
     * @return updated period — persist if changed
     */
    public VatPeriod pollFeedback(VatPeriod period, String userId) {
        if (period.getFilingState() != FilingState.UPLOAD_COMPLETE) {
            return period;
        }

        try {
            AltinnClient.FeedbackResult feedback = altinnClient.pollFeedback(
                    period.getAltinnInstanceUrl(), userId);

            if (!feedback.isAvailable()) {
                return period; // not ready yet — try again later
            }

            return period.toBuilder()
                    .filingState(FilingState.FEEDBACK_RECEIVED)
                    .paymentAmount(feedback.paymentAmount())
                    .paymentKid(feedback.kid())
                    .paymentBankAccount(feedback.bankAccountNumber())
                    .paymentIban(feedback.iban())
                    .paymentBic(feedback.bic())
                    .paymentAddress(feedback.payeeName())
                    .paymentDeadline(feedback.paymentDeadline())
                    .lastError(null)
                    .build();

        } catch (Exception e) {
            log.warn("Feedback poll failed for period {}: {}", period.getPeriodId(), e.getMessage());
            return period; // transient error — will retry
        }
    }

    // -----------------------------------------------------------------------
    // Private step implementations
    // -----------------------------------------------------------------------

    private VatPeriod submitToAltinn(VatPeriod period, String userId) {
        try {
            LedgerPort.CompanyInfo company = ledgerPort.getCompanyInfo(period.getOrganisationNumber());
            AltinnClient.InstanceResult instance = altinnClient.createInstance(period, company, userId);
            return period.toBuilder()
                    .filingState(FilingState.SUBMITTED)
                    .altinnInstanceUrl(instance.instanceUrl())
                    .altinnInstanceJson(instance.instanceJson())
                    .lastError(null)
                    .build();
        } catch (MvaFilingException e) {
            log.warn("Altinn submission failed for period {}: {}", period.getPeriodId(), e.getMessage());
            return period.toBuilder()
                    .filingState(FilingState.SUBMISSION_FAILED)
                    .lastError(e.getMessage())
                    .build();
        }
    }

    private VatPeriod signInAltinn(VatPeriod period, String userId) {
        try {
            String xmlToSign = period.getValidatedXml();
            if (xmlToSign == null || xmlToSign.isBlank()) {
                // Re-generate XML if it was cleared
                VatLineAggregator.AggregationResult result = getVatLines(period);
                LedgerPort.CompanyInfo company = ledgerPort.getCompanyInfo(period.getOrganisationNumber());
                MvaMeldingXmlBuilder.MvaMelding melding = xmlBuilder.build(period, result, company, null, null);
                xmlToSign = marshaller.toValidationXml(melding);
            }
            altinnClient.uploadAndSign(period.getAltinnInstanceUrl(), xmlToSign, userId);
            return period.toBuilder()
                    .filingState(FilingState.SIGNED)
                    .lastError(null)
                    .build();
        } catch (MvaFilingException e) {
            log.warn("Sign failed for period {}: {}", period.getPeriodId(), e.getMessage());
            return period.toBuilder()
                    .filingState(FilingState.SIGN_FAILED)
                    .lastError(e.getMessage())
                    .build();
        }
    }

    private VatPeriod uploadAttachments(VatPeriod period, String userId,
                                         List<AttachmentInput> attachments) {
        for (AttachmentInput att : attachments) {
            try {
                altinnClient.uploadAttachment(period.getAltinnInstanceUrl(),
                        att.fileName(), att.contentType(), att.data(), userId);
            } catch (Exception e) {
                log.warn("Attachment upload failed for {}: {}", att.fileName(), e.getMessage());
                // Non-fatal — continue with remaining attachments
            }
        }
        return period;
    }

    private VatPeriod completeData(VatPeriod period, String userId) {
        try {
            altinnClient.completeData(period.getAltinnInstanceUrl(), userId);
            return period.toBuilder()
                    .filingState(FilingState.DATA_COMPLETE)
                    .lastError(null)
                    .build();
        } catch (MvaFilingException e) {
            return period.toBuilder()
                    .filingState(FilingState.DATA_COMPLETE_FAILED)
                    .lastError(e.getMessage())
                    .build();
        }
    }

    private VatPeriod completeReturn(VatPeriod period, String userId) {
        try {
            altinnClient.completeReturn(period.getAltinnInstanceUrl(), userId);
            return period.toBuilder()
                    .filingState(FilingState.UPLOAD_COMPLETE)
                    .lastError(null)
                    .build();
        } catch (MvaFilingException e) {
            return period.toBuilder()
                    .filingState(FilingState.DATA_COMPLETE_FAILED)
                    .lastError(e.getMessage())
                    .build();
        }
    }

    private no.skatt.mva.domain.model.VatCodeRules getCodeRules() {
        return vatCodeRules;
    }

    // -----------------------------------------------------------------------
    // Supporting types
    // -----------------------------------------------------------------------

    /** An attachment file to upload alongside the MVA return. */
    public record AttachmentInput(
            String fileName,
            String contentType,
            byte[] data
    ) {}

    /** Exception thrown when an Altinn or Skatteetaten API call fails. */
    public static class MvaFilingException extends RuntimeException {
        public MvaFilingException(String message) { super(message); }
        public MvaFilingException(String message, Throwable cause) { super(message, cause); }
    }
}
