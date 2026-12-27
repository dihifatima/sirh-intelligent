package ma.sirh.backend.config;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;

class AiServiceConfigTest {
    @Test void creeLesClients() {
        var config = new AiServiceConfig();
        assertThat(config.aiRestClient("http://ai", 100)).isNotNull();
        assertThat(config.cvRestClient("http://ai", 100)).isNotNull();
        assertThat(config.searchRestClient("http://ai", 100)).isNotNull();
        assertThat(config.enrichmentRestClient("http://ai", 100)).isNotNull();
    }
}
