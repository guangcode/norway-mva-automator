package no.skatt.mva.infrastructure.idporten.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * ID-porten client configuration.
 *
 * Set these in application.yml under the mva.idporten prefix.
 * See docs/vat-filing.md for step-by-step registration instructions.
 *
 * <pre>
 * mva:
 *   idporten:
 *     client-id: f25edc7b-xxxx-xxxx-xxxx-xxxxxxxxxxxx   # from Digdir selvbetjening
 *     kid: 198f5a9a-xxxx-xxxx-xxxx-xxxxxxxxxxxx          # key ID registered with Digdir
 *     private-key: CHANGE_ME                              # PKCS8 RSA key, base64
 *     redirect-uri: https://your-app.example.com/api/mva/callback
 *     login-domain: https://login.idporten.no
 *     altinn-exchange-url: https://platform.altinn.no/authentication/api/v1/exchange/id-porten
 *     scope: "openid skatteetaten:mvameldinginnsending skatteetaten:mvameldingvalidering"
 * </pre>
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "mva.idporten")
public class IdPortenConfig {

    /** ID-porten client_id as assigned by Digdir. */
    private String clientId;

    /**
     * Key ID (kid) of the RSA key registered with Digdir.
     * Must match the kid in the JWKS you uploaded to Digdir selvbetjening.
     */
    private String kid;

    /**
     * RSA private key in PKCS8 PEM format, base64-encoded (with or without headers).
     * Generate with: openssl genrsa -out key.pem 2048 && openssl pkcs8 -topk8 -nocrypt -in key.pem -out key_pkcs8.pem
     * Register the matching public key at Digdir selvbetjening.
     */
    private String privateKey;

    /** Redirect URI registered with Digdir — must exactly match. */
    private String redirectUri;

    /** ID-porten base domain. Default: https://login.idporten.no */
    private String loginDomain = "https://login.idporten.no";

    /** Altinn token exchange endpoint. */
    private String altinnExchangeUrl =
            "https://platform.altinn.no/authentication/api/v1/exchange/id-porten";

    /** Space-separated OAuth scopes. */
    private String scope =
            "openid skatteetaten:mvameldinginnsending skatteetaten:mvameldingvalidering";

    /** Audience for the client assertion JWT (ID-porten's issuer URL). */
    private String aud = "https://idporten.no";
}
