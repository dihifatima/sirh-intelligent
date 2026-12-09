package ma.sirh.backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withNoContent;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.io.IOException;
import java.net.SocketTimeoutException;
import ma.sirh.backend.dto.AiHealthResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class AiHealthServiceTest {

    private MockRestServiceServer server;
    private AiHealthService service;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai");
        server = MockRestServiceServer.bindTo(builder).build();
        service = new AiHealthService(builder.build());
    }

    @Test
    void check_up() {
        server.expect(requestTo("http://ai/health"))
                .andRespond(withSuccess("{\"status\":\"UP\",\"detail\":\"x\"}", MediaType.APPLICATION_JSON));

        assertThat(service.check()).isEqualTo(new AiHealthResponse("UP", "FastAPI disponible"));
        server.verify();
    }

    @Test
    void check_statusNotUp() {
        server.expect(requestTo("http://ai/health"))
                .andRespond(withSuccess("{\"status\":\"DOWN\",\"detail\":\"x\"}", MediaType.APPLICATION_JSON));

        assertThat(service.check()).isEqualTo(new AiHealthResponse("DOWN", "Réponse de santé FastAPI invalide"));
    }

    @Test
    void check_emptyBody() {
        server.expect(requestTo("http://ai/health")).andRespond(withNoContent());

        assertThat(service.check()).isEqualTo(new AiHealthResponse("DOWN", "Réponse de santé FastAPI invalide"));
    }

    @Test
    void check_timeout() {
        server.expect(requestTo("http://ai/health")).andRespond(request -> {
            throw new SocketTimeoutException("timeout");
        });

        assertThat(service.check()).isEqualTo(new AiHealthResponse("DOWN", "Délai de réponse FastAPI dépassé"));
    }

    @Test
    void check_ioError() {
        server.expect(requestTo("http://ai/health")).andRespond(request -> {
            throw new IOException("refused");
        });

        assertThat(service.check()).isEqualTo(new AiHealthResponse("DOWN", "FastAPI indisponible"));
    }

    @Test
    void check_httpError() {
        server.expect(requestTo("http://ai/health")).andRespond(withServerError());

        assertThat(service.check()).isEqualTo(new AiHealthResponse("DOWN", "FastAPI indisponible"));
    }
}