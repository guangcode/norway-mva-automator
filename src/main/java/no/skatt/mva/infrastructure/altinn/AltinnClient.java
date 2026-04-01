package no.skatt.mva.infrastructure.altinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.xml.bind.JAXBContext;
import jakarta.xml.bind.JAXBElement;
import jakarta.xml.bind.Unmarshaller;
import javax.xml.transform.stream.StreamSource;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.skatt.mva.application.usecase.MvaFilingService;
import no.skatt.mva.domain.model.VatPeriod;
import no.skatt.mva.domain.port.LedgerPort;
import no.skatt.mva.domain.port.TokenStore;
import no.skatt.mva.infrastructure.altinn.config.AltinnConfig;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.UUID;

/**
 * Altinn 3 API client for MVA-melding filing operations.
 *
 * Implements the full Altinn filing sequence:
 * <ol>
 *   <li>{@link #validate}          — Skatteetaten XML validation endpoint</li>
 *   <li>{@link #createInstance}    — create Altinn instance for mva-melding-innsending-v1</li>
 *   <li>{@link #uploadAndSign}     — upload signed mva-melding XML to instance</li>
 *   <li>{@link #uploadAttachment}  — upload supporting documents</li>
 *   <li>{@link #completeData}      — PUT to confirm all data is uploaded</li>
 *   <li>{@link #completeReturn}    — PUT to trigger Skatteetaten processing</li>
 *   <li>{@link #pollFeedback}      — GET feedback status (async, poll until available)</li>
 * </ol>
 *
 * All calls use the Altinn Bearer token obtained via ID-porten and cached in Redis.
 * If the token is missing or expired, calls throw {@link MvaFilingService.MvaFilingException}
 * with a message directing the user to log in again.
 *
 * Reference: https://skatteetaten.github.io/mva-meldingen/english/api/
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class AltinnClient {

    private final AltinnConfig   config;
    private final TokenStore     tokenStore;
    private final RestTemplate   restTemplate;
    private final ObjectMapper   objectMapper;

    private static final String CONTENT_TYPE_MVA_MELDING =
            "application/skatteetaten-mva-melding";
    private static final String CONTENT_TYPE_MVA_INNSENDING =
            "application/skatteetaten-mvameldinginnsending";

    // -----------------------------------------------------------------------
    // Step 1: Validate with Skatteetaten
    // -----------------------------------------------------------------------

    /**
     * Submit the mva-melding XML to Skatteetaten's validation endpoint.
     *
     * Returns the validated XML as confirmed by Skatteetaten (may be identical
     * to input). On validation errors (HTTP 409) throws an exception with
     * the error details from Skatteetaten — show these to the user.
     *
     * @param xmlPayload  the mva-melding XML to validate
     * @param orgNumber   organisation number (used in the URL)
     * @return validated XML string
     * @throws MvaFilingService.MvaFilingException on validation failure
     */
    public String validate(String xmlPayload, String orgNumber) {

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_XML);
        headers.set("valideringstype", "meldingsobjekt");

        try {
            ResponseEntity<String> response = restTemplate.exchange(
                    config.getValidateUrl(),
                    HttpMethod.POST,
                    new HttpEntity<>(xmlPayload, headers),
                    String.class);

            log.debug("Skatteetaten validation OK for org={}", orgNumber);
            return response.getBody();

        } catch (HttpClientErrorException e) {
            String detail = e.getResponseBodyAsString();
            log.warn("Skatteetaten validation failed for org={}: {}", orgNumber, detail);
            throw new MvaFilingService.MvaFilingException(
                    "Skatteetaten validation failed: " + detail, e);
        }
    }

    // -----------------------------------------------------------------------
    // Step 2: Create Altinn instance
    // -----------------------------------------------------------------------

    /**
     * Create an Altinn instance for mva-melding-innsending-v1.
     *
     * This registers the filing intent with Altinn and returns an instance URL
     * that all subsequent calls reference.
     *
     * @param period  the period being filed
     * @param company company info (org number + submitter name)
     * @param userId  user performing the action (for token lookup)
     * @return instance result containing the instance URL
     */
    public InstanceResult createInstance(VatPeriod period,
                                          LedgerPort.CompanyInfo company,
                                          String userId) {
        String altinnToken = requireAltinnToken(userId);

        String submitterName = (company.submitterFirstName() + " " + company.submitterLastName()).trim();

        // Altinn instance payload (JSON)
        String instanceJson = """
                {
                  "instanceOwner": {
                    "organisationNumber": "%s"
                  },
                  "appId": "skd/mva-melding-innsending-v1",
                  "dueBefore": null,
                  "visibleAfter": null,
                  "title": {
                    "nb": "MVA-melding %d termin %d"
                  },
                  "data": [
                    {
                      "dataType": "no.skatteetaten.fastsetting.avgift.mva.mvameldinginnsending.v0.1",
                      "contentType": "application/json"
                    }
                  ]
                }
                """.formatted(company.organisationNumber(), period.getYear(), period.getPeriodIndex());

        // Build submission metadata (MvaMeldingInnsending)
        String innsendingJson = buildInnsendingJson(period, company.organisationNumber(),
                submitterName);

        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(altinnToken);
        headers.setContentType(MediaType.APPLICATION_JSON);

        try {
            ResponseEntity<String> instanceResp = restTemplate.postForEntity(
                    config.getMvaInstanceUrl(),
                    new HttpEntity<>(instanceJson, headers),
                    String.class);

            if (!instanceResp.getStatusCode().is2xxSuccessful()) {
                throw new MvaFilingService.MvaFilingException(
                        "Altinn instance creation failed: " + instanceResp.getStatusCode());
            }

            // Parse instance URL from response
            JsonNode instanceNode = objectMapper.readTree(instanceResp.getBody());
            String instanceUrl = instanceNode.path("selfLinks").path("apps").asText();
            String instanceText = instanceResp.getBody();

            // Upload the innsending metadata to the instance
            uploadInnsendingMetadata(instanceUrl, innsendingJson, altinnToken);

            log.info("Altinn instance created: {}", instanceUrl);
            return new InstanceResult(instanceUrl, instanceText);

        } catch (MvaFilingService.MvaFilingException e) {
            throw e;
        } catch (Exception e) {
            throw new MvaFilingService.MvaFilingException("Altinn instance creation failed", e);
        }
    }

    private void uploadInnsendingMetadata(String instanceUrl, String innsendingJson,
                                           String altinnToken) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(altinnToken);
        headers.setContentType(MediaType.parseMediaType(CONTENT_TYPE_MVA_INNSENDING));

        restTemplate.exchange(
                instanceUrl + "/data?dataType=no.skatteetaten.fastsetting.avgift.mva.mvameldinginnsending.v0.1",
                HttpMethod.POST,
                new HttpEntity<>(innsendingJson, headers),
                String.class);
    }

    // -----------------------------------------------------------------------
    // Step 3: Upload and sign the mva-melding XML
    // -----------------------------------------------------------------------

    /**
     * Upload the validated mva-melding XML to the Altinn instance and sign it.
     *
     * @param instanceUrl the Altinn instance URL from {@link #createInstance}
     * @param xmlPayload  the validated mva-melding XML
     * @param userId      filing user (for token lookup)
     */
    public void uploadAndSign(String instanceUrl, String xmlPayload, String userId) {
        String altinnToken = requireAltinnToken(userId);

        try {
            // Upload XML
            HttpHeaders uploadHeaders = new HttpHeaders();
            uploadHeaders.setBearerAuth(altinnToken);
            uploadHeaders.setContentType(MediaType.parseMediaType(CONTENT_TYPE_MVA_MELDING));

            restTemplate.exchange(
                    instanceUrl + "/data?dataType=no.skatteetaten.fastsetting.avgift.mva.mvamelding.v0.1",
                    HttpMethod.POST,
                    new HttpEntity<>(xmlPayload.getBytes(StandardCharsets.UTF_8), uploadHeaders),
                    String.class);

            // Sign (PUT to the sign endpoint)
            HttpHeaders signHeaders = new HttpHeaders();
            signHeaders.setBearerAuth(altinnToken);
            signHeaders.setContentType(MediaType.APPLICATION_JSON);

            String signBody = """
                    {
                      "signatureDocumentDataType": "no.skatteetaten.fastsetting.avgift.mva.mvamelding.v0.1",
                      "dataElementSignatures": []
                    }
                    """;

            restTemplate.exchange(
                    instanceUrl + "/sign",
                    HttpMethod.POST,
                    new HttpEntity<>(signBody, signHeaders),
                    String.class);

            log.info("MVA-melding uploaded and signed for instance={}", instanceUrl);

        } catch (HttpClientErrorException e) {
            throw new MvaFilingService.MvaFilingException(
                    "Sign failed: " + e.getResponseBodyAsString(), e);
        } catch (Exception e) {
            throw new MvaFilingService.MvaFilingException("Sign failed", e);
        }
    }

    // -----------------------------------------------------------------------
    // Step 4: Upload attachment
    // -----------------------------------------------------------------------

    /**
     * Upload a supporting document (vedlegg) to the Altinn instance.
     *
     * Supported MIME types: application/pdf, image/jpeg, image/png, image/tiff.
     * Files larger than 25 MB will be rejected by Altinn.
     *
     * @param instanceUrl instance URL
     * @param fileName    original file name
     * @param contentType MIME type
     * @param data        file bytes
     * @param userId      filing user
     */
    public void uploadAttachment(String instanceUrl, String fileName,
                                  String contentType, byte[] data, String userId) {
        String altinnToken = requireAltinnToken(userId);

        // Only upload allowed MIME types
        if (!isAllowedAttachmentType(contentType)) {
            log.warn("Skipping attachment {} — unsupported content type {}", fileName, contentType);
            return;
        }

        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setBearerAuth(altinnToken);
            headers.setContentType(MediaType.parseMediaType(contentType));
            headers.set("Content-Disposition", "attachment; filename=\"" + fileName + "\"");

            restTemplate.exchange(
                    instanceUrl + "/data?dataType=vedlegg",
                    HttpMethod.POST,
                    new HttpEntity<>(data, headers),
                    String.class);

            log.debug("Attachment uploaded: {} ({} bytes)", fileName, data.length);

        } catch (Exception e) {
            log.warn("Attachment upload failed for {}: {}", fileName, e.getMessage());
            // Non-fatal — attachments are optional
        }
    }

    private boolean isAllowedAttachmentType(String contentType) {
        return contentType != null && (
                contentType.startsWith("application/pdf") ||
                contentType.startsWith("image/jpeg") ||
                contentType.startsWith("image/png") ||
                contentType.startsWith("image/tiff"));
    }

    // -----------------------------------------------------------------------
    // Step 5: Complete data
    // -----------------------------------------------------------------------

    /**
     * Tell Altinn that all data (XML + attachments) has been uploaded.
     *
     * @param instanceUrl instance URL
     * @param userId      filing user
     */
    public void completeData(String instanceUrl, String userId) {
        String altinnToken = requireAltinnToken(userId);

        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setBearerAuth(altinnToken);
            headers.setContentType(MediaType.APPLICATION_JSON);

            restTemplate.exchange(
                    instanceUrl + "/complete",
                    HttpMethod.PUT,
                    new HttpEntity<>(headers),
                    String.class);

            log.debug("Data complete signal sent for instance={}", instanceUrl);

        } catch (HttpClientErrorException e) {
            throw new MvaFilingService.MvaFilingException(
                    "Data complete failed: " + e.getResponseBodyAsString(), e);
        }
    }

    // -----------------------------------------------------------------------
    // Step 6: Complete return (triggers Skatteetaten processing)
    // -----------------------------------------------------------------------

    /**
     * Send the final "return complete" signal, triggering Skatteetaten to
     * process the filing and produce a receipt and payment information.
     *
     * After this call, the instance enters processing state. Poll
     * {@link #pollFeedback} every 5 minutes until feedback arrives.
     *
     * @param instanceUrl instance URL
     * @param userId      filing user
     */
    public void completeReturn(String instanceUrl, String userId) {
        String altinnToken = requireAltinnToken(userId);

        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setBearerAuth(altinnToken);
            headers.setContentType(MediaType.APPLICATION_JSON);

            restTemplate.exchange(
                    instanceUrl + "/process/completeAndSendIn",
                    HttpMethod.PUT,
                    new HttpEntity<>(headers),
                    String.class);

            log.info("Return complete signal sent for instance={}", instanceUrl);

        } catch (HttpClientErrorException e) {
            throw new MvaFilingService.MvaFilingException(
                    "Complete return failed: " + e.getResponseBodyAsString(), e);
        }
    }

    // -----------------------------------------------------------------------
    // Step 7: Poll feedback
    // -----------------------------------------------------------------------

    /**
     * Poll the Altinn instance for Skatteetaten processing feedback.
     *
     * Skatteetaten typically processes within 1–30 minutes but can take longer.
     * Call this from a scheduler every 5 minutes.
     *
     * When feedback is available, parses the {@code betalingsinformasjon.xml}
     * to extract payment details (amount, KID, IBAN, BIC, deadline).
     *
     * @param instanceUrl instance URL
     * @param userId      the user who filed (needed for Altinn token)
     * @return feedback result; check {@link FeedbackResult#isAvailable()} first
     */
    public FeedbackResult pollFeedback(String instanceUrl, String userId) {
        String altinnToken = requireAltinnToken(userId);

        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setBearerAuth(altinnToken);

            ResponseEntity<String> response = restTemplate.exchange(
                    instanceUrl,
                    HttpMethod.GET,
                    new HttpEntity<>(headers),
                    String.class);

            JsonNode instance = objectMapper.readTree(response.getBody());
            String processState = instance.path("process").path("currentTask")
                    .path("elementId").asText("");

            // "Feedback" task = Skatteetaten has responded
            if (!"Feedback".equals(processState)) {
                log.debug("Altinn instance {} still in state: {}", instanceUrl, processState);
                return FeedbackResult.notAvailable();
            }

            // Download data elements and look for kvittering + betalingsinformasjon
            return downloadFeedbackData(instanceUrl, altinnToken, instance);

        } catch (Exception e) {
            log.warn("Feedback poll error for {}: {}", instanceUrl, e.getMessage());
            return FeedbackResult.notAvailable();
        }
    }

    private FeedbackResult downloadFeedbackData(String instanceUrl, String altinnToken,
                                                  JsonNode instance) throws Exception {
        JsonNode dataElements = instance.path("data");

        byte[] kvitteringBytes = null;
        byte[] betalingBytes   = null;

        for (JsonNode element : dataElements) {
            String dataType = element.path("dataType").asText("");
            String dataUrl  = element.path("selfLinks").path("apps").asText();

            HttpHeaders dlHeaders = new HttpHeaders();
            dlHeaders.setBearerAuth(altinnToken);

            ResponseEntity<byte[]> dlResp = restTemplate.exchange(
                    dataUrl, HttpMethod.GET, new HttpEntity<>(dlHeaders), byte[].class);

            if (dataType.contains("kvittering")) {
                kvitteringBytes = dlResp.getBody();
            } else if (dataType.contains("betalingsinformasjon")) {
                betalingBytes = dlResp.getBody();
            }
        }

        if (betalingBytes == null) {
            return FeedbackResult.notAvailable();
        }

        return parseBetalingsinformasjon(betalingBytes, kvitteringBytes);
    }

    /**
     * Parse the {@code betalingsinformasjon.xml} returned by Skatteetaten.
     * Extracts payment amount, KID, IBAN, BIC and payment deadline.
     */
    private FeedbackResult parseBetalingsinformasjon(byte[] betalingBytes,
                                                      byte[] kvitteringBytes) throws Exception {
        JAXBContext ctx = JAXBContext.newInstance(Betalingsinformasjon.class);
        Unmarshaller u = ctx.createUnmarshaller();

        JAXBElement<Betalingsinformasjon> element = u.unmarshal(
                new StreamSource(new ByteArrayInputStream(betalingBytes)),
                Betalingsinformasjon.class);

        Betalingsinformasjon info = element.getValue();

        LocalDate paymentDeadline = null;
        if (info.getBetalingsfrist() != null) {
            paymentDeadline = info.getBetalingsfrist()
                    .toGregorianCalendar().toZonedDateTime().toLocalDate();
        }

        BigDecimal amount = info.getBeloep() != null ? info.getBeloep() : BigDecimal.ZERO;
        String kid         = info.getKundeidentifikasjonsnummer();
        String bankAccount = info.getBetalesTilKonto() != null
                ? info.getBetalesTilKonto().getNorskKontonummer() : null;
        String iban        = info.getBetalesTilKonto() != null
                ? info.getBetalesTilKonto().getIban() : null;
        String bic         = info.getBetalesTilKonto() != null
                ? info.getBetalesTilKonto().getSwiftBIC() : null;
        String payeeName   = info.getBetaleTil();

        return FeedbackResult.available(amount, kid, bankAccount, iban, bic,
                payeeName, paymentDeadline, kvitteringBytes);
    }

    // -----------------------------------------------------------------------
    // Shared helpers
    // -----------------------------------------------------------------------

    private String requireAltinnToken(String userId) {
        return tokenStore.get(TokenStore.altinnTokenKey(userId))
                .orElseThrow(() -> new MvaFilingService.MvaFilingException(
                        "No Altinn token found for user " + userId +
                        ". Please log in via ID-porten first."));
    }

    private String buildInnsendingJson(VatPeriod period, String orgNumber, String submitterName) {
        String periodCode = buildPeriodCode(period);
        return """
                {
                  "norskIdentifikator": "%s",
                  "meldingskategori": "%s",
                  "innsendingstype": "KOMPLETT",
                  "opprettetAv": "%s",
                  "opprettingstidspunkt": "%s",
                  "skattleggingsperiode": %s
                }
                """.formatted(
                orgNumber,
                period.getReportType().xmlValue,
                submitterName,
                Instant.now(),
                periodCode);
    }

    private String buildPeriodCode(VatPeriod period) {
        String periodValue = switch (period.getFrequency()) {
            case MONTHLY     -> "\"" + monthCode(period.getPeriodIndex()) + "\"";
            case TWO_MONTHLY -> "\"" + twoMonthCode(period.getPeriodIndex()) + "\"";
            case YEARLY      -> "\"aarlig\"";
        };
        return """
                {"aar": %d, "periode": %s}
                """.formatted(period.getYear(), periodValue);
    }

    private String monthCode(int index) {
        return switch (index) {
            case 1  -> "januar";
            case 2  -> "februar";
            case 3  -> "mars";
            case 4  -> "april";
            case 5  -> "mai";
            case 6  -> "juni";
            case 7  -> "juli";
            case 8  -> "august";
            case 9  -> "september";
            case 10 -> "oktober";
            case 11 -> "november";
            case 12 -> "desember";
            default -> throw new IllegalArgumentException("Invalid month index: " + index);
        };
    }

    private String twoMonthCode(int index) {
        return switch (index) {
            case 1 -> "januar-februar";
            case 2 -> "mars-april";
            case 3 -> "mai-juni";
            case 4 -> "juli-august";
            case 5 -> "september-oktober";
            case 6 -> "november-desember";
            default -> throw new IllegalArgumentException("Invalid two-month index: " + index);
        };
    }

    // -----------------------------------------------------------------------
    // Result types
    // -----------------------------------------------------------------------

    public record InstanceResult(String instanceUrl, String instanceJson) {}

    public record FeedbackResult(
            boolean available,
            BigDecimal paymentAmount,
            String kid,
            String bankAccountNumber,
            String iban,
            String bic,
            String payeeName,
            LocalDate paymentDeadline,
            byte[] kvitteringPdf
    ) {
        static FeedbackResult notAvailable() {
            return new FeedbackResult(false, null, null, null, null, null, null, null, null);
        }

        static FeedbackResult available(BigDecimal amount, String kid, String account,
                                         String iban, String bic, String payee,
                                         LocalDate deadline, byte[] pdf) {
            return new FeedbackResult(true, amount, kid, account, iban, bic, payee, deadline, pdf);
        }

        public boolean isAvailable() { return available; }
    }

    // -----------------------------------------------------------------------
    // Minimal JAXB model for betalingsinformasjon.xml
    // -----------------------------------------------------------------------

    @jakarta.xml.bind.annotation.XmlRootElement(name = "Betalingsinformasjon")
    @jakarta.xml.bind.annotation.XmlAccessorType(jakarta.xml.bind.annotation.XmlAccessType.FIELD)
    @lombok.Data
    public static class Betalingsinformasjon {
        private String kundeidentifikasjonsnummer;
        private BigDecimal beloep;
        private String betaleTil;
        private javax.xml.datatype.XMLGregorianCalendar betalingsfrist;
        private BankAccount betalesTilKonto;

        @jakarta.xml.bind.annotation.XmlAccessorType(jakarta.xml.bind.annotation.XmlAccessType.FIELD)
        @lombok.Data
        public static class BankAccount {
            private String norskKontonummer;
            private String iban;
            @jakarta.xml.bind.annotation.XmlElement(name = "swiftBIC")
            private String swiftBIC;
        }
    }
}
