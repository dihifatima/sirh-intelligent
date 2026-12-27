package ma.sirh.backend.health;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import java.io.IOException;
import java.net.SocketTimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;

class HealthTest {
    AiHealthResponse check(ResponseCreator response) {
        var builder = RestClient.builder().baseUrl("http://ai");
        var server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://ai/health")).andRespond(response);
        return new AiHealthService(builder.build()).check();
    }

    @Test void up() {
        assertThat(check(withSuccess("{\"status\":\"UP\"}", MediaType.APPLICATION_JSON)).status()).isEqualTo("UP");
    }

    @Test void reponseInvalide() {
        assertThat(check(withSuccess("{\"status\":\"KO\"}", MediaType.APPLICATION_JSON)).status()).isEqualTo("DOWN");
        assertThat(check(withSuccess()).status()).isEqualTo("DOWN");
    }

    @Test void timeoutEtPanne() {
        assertThat(check(withException(new SocketTimeoutException())).detail()).contains("Délai");
        assertThat(check(withException(new IOException())).detail()).isEqualTo("FastAPI indisponible");
    }

    @Test void controleurs() {
        assertThat(new HealthController(new HealthService()).health().status()).isEqualTo("UP");
        AiHealthService service = mock(AiHealthService.class);
        var controller = new AiHealthController(service);
        when(service.check()).thenReturn(new AiHealthResponse("UP", "ok"), new AiHealthResponse("DOWN", "ko"));
        assertThat(controller.health().getStatusCode().value()).isEqualTo(200);
        assertThat(controller.health().getStatusCode().value()).isEqualTo(503);
    }
}
