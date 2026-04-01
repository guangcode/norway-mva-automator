package no.skatt.mva.domain.model;

/**
 * The complete state machine for a single MVA-melding filing.
 *
 * Happy path:
 *   INIT → VALIDATED → SUBMITTED → SIGNED → DATA_COMPLETE → UPLOAD_COMPLETE → FEEDBACK_RECEIVED
 *
 * Each state corresponds to one or more steps in the official Altinn/Skatteetaten API flow.
 * Error states (VALIDATION_FAILED, SUBMISSION_FAILED, SIGN_FAILED) always include
 * a human-readable error message in {@link VatPeriod#getLastError()}.
 *
 * The FEEDBACK_RECEIVED state means Skatteetaten has processed the filing and
 * payment information is available. The host application can then trigger
 * bank payment using the KID/amount/IBAN from the period object.
 */
public enum FilingState {

    // --- Initial ---

    /** Period generated, ready for the user to review tax lines and start filing. */
    INIT,

    // --- Validation (Skatteetaten validate endpoint) ---

    /** Tax lines passed Skatteetaten XML validation. */
    VALIDATED,

    /** Validation failed — errors are in {@link VatPeriod#getLastError()}. */
    VALIDATION_FAILED,

    // --- Altinn instance creation ---

    /** Altinn instance created. The {@link VatPeriod#getAltinnInstanceUrl()} is now set. */
    SUBMITTED,

    /** Altinn submission failed. */
    SUBMISSION_FAILED,

    // --- Signing (upload mva-melding XML to Altinn instance) ---

    /** MVA-melding XML uploaded and signed in Altinn. */
    SIGNED,

    /** Sign step failed. */
    SIGN_FAILED,

    // --- Data completion (attachments + confirm data complete) ---

    /** All attachments uploaded and "data complete" confirmation sent. */
    DATA_COMPLETE,

    /** Data-complete step failed. */
    DATA_COMPLETE_FAILED,

    // --- Return upload (final Altinn confirmation) ---

    /**
     * Final "complete return" call sent.
     * Skatteetaten is now processing the filing.
     * Waiting for feedback (usually 1–30 minutes, can be longer).
     */
    UPLOAD_COMPLETE,

    // --- Feedback (async, polled via MQ or scheduler) ---

    /**
     * Skatteetaten has processed the return.
     * Payment amount, KID, IBAN and deadline are now set on the period.
     */
    FEEDBACK_RECEIVED;

    /** True if the period is in a terminal error state and can be retried. */
    public boolean isRetryable() {
        return this == VALIDATION_FAILED
                || this == SUBMISSION_FAILED
                || this == SIGN_FAILED
                || this == DATA_COMPLETE_FAILED;
    }

    /** True if the period is still waiting for an async response from Altinn/Skatteetaten. */
    public boolean isWaitingForFeedback() {
        return this == UPLOAD_COMPLETE;
    }

    /** True if the full filing cycle is complete (success path). */
    public boolean isComplete() {
        return this == FEEDBACK_RECEIVED;
    }
}
