package ma.sirh.backend.enrichment;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;

class AiLinkedInIngestClientTest {
    RestClient http;
    MockRestServiceServer server;
    List<Long> delays = new ArrayList<>();
    static final String OK = "{\"profile\":{}}";

    @BeforeEach void setUp() {
        var builder = RestClient.builder().baseUrl("http://ai");
        server = MockRestServiceServer.bindTo(builder).build();
        http = builder.build();
    }

    void repond(ResponseCreator... responses) {
        for (var response : responses) {
            server.expect(requestTo("http://ai/ingest-linkedin-v2")).andRespond(response);
        }
    }

    Object ingest(int attempts) {
        return new AiLinkedInIngestClient(http, attempts, 100, delays::add)
                .ingest(new ObjectMapper().createObjectNode());
    }

    @Test void succesApresRetries() {
        repond(withStatus(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", "2"),
                withStatus(HttpStatus.BAD_GATEWAY).header("Retry-After", "abc"),
                withStatus(HttpStatus.SERVICE_UNAVAILABLE).header("Retry-After", "100"),
                withException(new IOException()),
                withSuccess(OK, MediaType.APPLICATION_JSON));
        assertThat(ingest(5)).isNotNull();
        assertThat(delays).containsExactly(2000L, 200L, 30000L, 800L);
        server.verify();
    }

    @Test void profilInexploitable() {
        repond(withStatus(HttpStatus.UNPROCESSABLE_ENTITY));
        assertThatIllegalArgumentException().isThrownBy(() -> ingest(1));
    }

    @Test void quota() {
        repond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        assertThatThrownBy(() -> ingest(1)).isInstanceOf(EnrichmentException.class).hasMessageContaining("429");
    }

    @Test void erreurServeur() {
        repond(withServerError());
        assertThatThrownBy(() -> ingest(1)).hasMessageContaining("500");
    }

    @Test void injoignable() {
        repond(withException(new IOException()));
        assertThatThrownBy(() -> ingest(0)).hasMessageContaining("injoignable");
    }

    @Test void reponsesInvalides() {
        repond(withSuccess("[]", MediaType.APPLICATION_JSON), withSuccess("{}", MediaType.APPLICATION_JSON),
                withSuccess());
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> ingest(1)).isInstanceOf(EnrichmentException.class);
        }
    }

    @Test void attenteInterrompue() {
        repond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        var client = new AiLinkedInIngestClient(http);
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> client.ingest(new ObjectMapper().createObjectNode()))
                    .hasMessageContaining("interrompue");
        } finally {
            Thread.interrupted();
        }
    }
}
