package ma.sirh.backend.config;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

class AiServiceConfigTest {

    private static final String URL = "http://localhost:8000";

    private final AiServiceConfig config = new AiServiceConfig();

    @Test
    void aiRestClientIsCreated() {
        RestClient client = config.aiRestClient(URL, 5000);
        assertNotNull(client);
    }

    @Test
    void cvRestClientIsCreated() {
        RestClient client = config.cvRestClient(URL, 60000);
        assertNotNull(client);
    }

    @Test
    void searchRestClientIsCreated() {
        RestClient client = config.searchRestClient(URL, 180000);
        assertNotNull(client);
    }

    @Test
    void eachBeanMethodReturnsADistinctClient() {
        RestClient ai = config.aiRestClient(URL, 1000);
        RestClient cv = config.cvRestClient(URL, 1000);
        RestClient search = config.searchRestClient(URL, 1000);

        assertNotSame(ai, cv);
        assertNotSame(cv, search);
        assertNotSame(ai, search);
    }
}