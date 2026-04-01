package no.skatt.mva.infrastructure.idporten;

import io.jsonwebtoken.Jwts;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.skatt.mva.domain.model.VatPeriod;
import no.skatt.mva.domain.port.TokenStore;
import no.skatt.mva.infrastructure.idporten.config.IdPortenConfig;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestTemplate;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * ID-porten OAuth 2.0 PKCE client.
 *
 * Implements the two-leg flow required by Skatteetaten:
 *
 * <ol>
 *   <li>Generate a PKCE code-verifier + code-challenge pair.</li>
 *   <li>Build the authorization URL with the code-challenge embedded.</li>
 *   <li>After the user logs in, receive the authorization code in the callback.</li>
 *   <li>Exchange the code for an ID-porten token using a client assertion JWT
 *       signed with the organisation's private key.</li>
 *   <li>Exchange the ID-porten token for an Altinn token.</li>
 *   <li>Cache the Altinn token in Redis (TTL = token expiry - 60s buffer).</li>
 * </ol>
 *
 * <h3>Setup</h3>
 * You need a Digdir ID-porten client registered at <a href="https://selvbetjening.digdir.no">
 * selvbetjening.digdir.no</a> with:
 * <ul>
 *   <li>Integration type: "API-klient"</li>
 *   <li>Scopes: {@code openid skatteetaten:mvameldinginnsending skatteetaten:mvameldingvalidering}</li>
 *   <li>Token endpoint authentication: {@code private_key_jwt}</li>
 *   <li>Grant type: {@code authorization_code} with PKCE</li>
 * </ul>
 *
 * Set these in application.yml (see config/application.yml for full example):
 * <pre>
 * mva:
 *   idporten:
 *     client-id: your-client-id-from-digdir
 *     kid: key-id-registered-with-digdir
 *     private-key: |     # PKCS8 base64 encoded RSA private key
 *       MIIEvQIBADANBgkqh...
 *     redirect-uri: https://your-app.example.com/api/mva/callback
 *     login-domain: https://login.idporten.no
 *     altinn-exchange-url: https://platform.altinn.no/authentication/api/v1/exchange/id-porten
 *     scope: "openid skatteetaten:mvameldinginnsending skatteetaten:mvameldingvalidering"
 * </pre>
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class IdPortenClient {

    private final IdPortenConfig config;
    private final TokenStore     tokenStore;
    private final RestTemplate   restTemplate;

    /**
     * Build the ID-porten authorization URL for the user to click.
     * Generates a PKCE pair, stores the verifier in Redis under the state key.
     *
     * @param period      the MVA period being filed (stored alongside verifier for recovery)
     * @param userId      your system's user ID
     * @param callbackUrl your application's redirect URI (must match Digdir registration)
     * @return full authorization URL
     */
    public String buildLoginUrl(VatPeriod period, String userId, String callbackUrl) {

        String codeVerifier  = generateCodeVerifier();
        String codeChallenge = generateCodeChallenge(codeVerifier);
        String state         = UUID.randomUUID().toString();

        // Cache the verifier + context so we can complete the flow in the callback
        LoginState loginState = new LoginState(codeVerifier, userId, period.getPeriodId(),
                period.getOrganisationNumber());
        tokenStore.store(TokenStore.loginStateKey(state),
                serialize(loginState), Duration.ofMinutes(15));

        return config.getLoginDomain() + "/authorize" +
                "?client_id=" + config.getClientId() +
                "&response_type=code" +
                "&scope=" + urlEncode(config.getScope()) +
                "&redirect_uri=" + urlEncode(callbackUrl) +
                "&state=" + state +
                "&code_challenge=" + codeChallenge +
                "&code_challenge_method=S256" +
                "&acr_values=Level3" +
                "&ui_locales=nb";
    }

    /**
     * Handle the authorization code callback from ID-porten.
     *
     * Exchanges the code for an ID-porten token, then exchanges that for an
     * Altinn token, and stores the Altinn token in Redis.
     *
     * @param code  authorization code from ID-porten
     * @param state state parameter (used to look up the code-verifier)
     */
    public void handleCallback(String code, String state) {

        String stateKey = TokenStore.loginStateKey(state);
        Optional<String> cached = tokenStore.get(stateKey);

        if (cached.isEmpty()) {
            log.warn("No login state found for state={} — session may have expired", state);
            return;
        }

        LoginState loginState = deserialize(cached.get());
        tokenStore.delete(stateKey);

        // Exchange code for ID-porten token
        String idPortenToken = exchangeCodeForToken(code, loginState.codeVerifier());

        // Exchange ID-porten token for Altinn token
        String altinnToken = exchangeForAltinnToken(idPortenToken);

        // Cache the Altinn token — TTL matches token expiry (Altinn tokens are ~60 minutes)
        tokenStore.store(TokenStore.altinnTokenKey(loginState.userId()),
                altinnToken, Duration.ofMinutes(55));

        log.info("Altinn token acquired for user={}", loginState.userId());
    }

    // -----------------------------------------------------------------------
    // Token exchange
    // -----------------------------------------------------------------------

    private String exchangeCodeForToken(String code, String codeVerifier) {

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);

        MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
        body.add("grant_type",           "authorization_code");
        body.add("client_id",            config.getClientId());
        body.add("client_assertion_type", "urn:ietf:params:oauth:client-assertion-type:jwt-bearer");
        body.add("client_assertion",     buildClientAssertion());
        body.add("code",                 code);
        body.add("code_verifier",        codeVerifier);
        body.add("redirect_uri",         config.getRedirectUri());

        ResponseEntity<Map> response = restTemplate.postForEntity(
                config.getLoginDomain() + "/token",
                new HttpEntity<>(body, headers),
                Map.class);

        if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
            throw new RuntimeException("ID-porten token exchange failed: " + response.getStatusCode());
        }

        return (String) response.getBody().get("access_token");
    }

    private String exchangeForAltinnToken(String idPortenToken) {

        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(idPortenToken);

        ResponseEntity<String> response = restTemplate.exchange(
                config.getAltinnExchangeUrl(),
                HttpMethod.GET,
                new HttpEntity<>(headers),
                String.class);

        if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
            throw new RuntimeException("Altinn token exchange failed: " + response.getStatusCode());
        }

        // Altinn returns the token as a bare string (not JSON)
        return response.getBody().replace("\"", "").trim();
    }

    // -----------------------------------------------------------------------
    // Client assertion JWT (private_key_jwt)
    // -----------------------------------------------------------------------

    /**
     * Build a signed JWT for the client_assertion parameter.
     * This proves to ID-porten that we own the private key registered with Digdir.
     *
     * JWT claims:
     *   iss = client_id
     *   sub = client_id
     *   aud = ID-porten token endpoint
     *   iat, exp (5 minute window)
     *   jti = unique UUID
     */
    private String buildClientAssertion() {
        try {
            PrivateKey privateKey = loadPrivateKey();
            Instant now = Instant.now();

            return Jwts.builder()
                    .issuer(config.getClientId())
                    .subject(config.getClientId())
                    .audience().add(config.getLoginDomain()).and()
                    .issuedAt(Date.from(now))
                    .expiration(Date.from(now.plusSeconds(300)))
                    .id(UUID.randomUUID().toString())
                    .header().keyId(config.getKid()).and()
                    .signWith(privateKey)
                    .compact();
        } catch (Exception e) {
            throw new RuntimeException("Failed to build client assertion JWT", e);
        }
    }

    private PrivateKey loadPrivateKey() throws Exception {
        String pem = config.getPrivateKey()
                .replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
                .replaceAll("\\s", "");
        byte[] keyBytes = Base64.getDecoder().decode(pem);
        KeyFactory kf = KeyFactory.getInstance("RSA");
        return kf.generatePrivate(new PKCS8EncodedKeySpec(keyBytes));
    }

    // -----------------------------------------------------------------------
    // PKCE helpers
    // -----------------------------------------------------------------------

    private String generateCodeVerifier() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String generateCodeChallenge(String verifier) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-256 not available", e);
        }
    }

    private String urlEncode(String value) {
        return java.net.URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    // -----------------------------------------------------------------------
    // Simple serialisation helpers for LoginState (Jackson-free)
    // -----------------------------------------------------------------------

    private String serialize(LoginState state) {
        // Simple JSON — avoids Jackson dependency in this class
        return "{\"codeVerifier\":\"" + state.codeVerifier() + "\""
                + ",\"userId\":\"" + state.userId() + "\""
                + ",\"periodId\":\"" + state.periodId() + "\""
                + ",\"orgNo\":\"" + state.orgNo() + "\"}";
    }

    private LoginState deserialize(String json) {
        // Minimal JSON parser for this controlled structure
        String cv  = extractJsonString(json, "codeVerifier");
        String uid = extractJsonString(json, "userId");
        String pid = extractJsonString(json, "periodId");
        String org = extractJsonString(json, "orgNo");
        return new LoginState(cv, uid, pid, org);
    }

    private String extractJsonString(String json, String key) {
        String search = "\"" + key + "\":\"";
        int start = json.indexOf(search);
        if (start < 0) return "";
        start += search.length();
        int end = json.indexOf("\"", start);
        return end < 0 ? "" : json.substring(start, end);
    }

    record LoginState(String codeVerifier, String userId, String periodId, String orgNo) {}
}
