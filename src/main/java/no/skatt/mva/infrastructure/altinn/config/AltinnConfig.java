package no.skatt.mva.infrastructure.altinn.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Getter @Setter
@Component
@ConfigurationProperties(prefix = "mva.altinn")
public class AltinnConfig {
    private String validateUrl =
            "https://idporten.api.skatteetaten.no/api/mva/grensesnittstoette/mva-melding/valider";
    private String mvaInstanceUrl =
            "https://skd.apps.altinn.no/skd/mva-melding-innsending-v1/instances";
}
