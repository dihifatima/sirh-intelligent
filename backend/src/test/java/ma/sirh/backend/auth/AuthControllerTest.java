package ma.sirh.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;

@ExtendWith(MockitoExtension.class)
class AuthControllerTest {
    @Mock ConseillerAuthService auth;
    @Mock LoginRateLimiter limiter;
    @InjectMocks AuthController controller;
    MockHttpServletRequest http = new MockHttpServletRequest();
    AuthController.LoginRequest request = new AuthController.LoginRequest("u", "p");

    @BeforeEach void setUp() { http.setRemoteAddr("1.2.3.4"); }

    @Test void succes() {
        when(auth.login("u", "p")).thenReturn("jwt");
        when(auth.expiration()).thenReturn(3600L);
        var response = controller.login(request, http);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(((Map<?, ?>) response.getBody()).get("accessToken")).isEqualTo("jwt");
        verify(limiter).recordSuccess("u");
    }

    @Test void dejaBloque() {
        when(limiter.retryAfter("1.2.3.4", "u")).thenReturn(30L);
        var response = controller.login(request, http);
        assertThat(response.getStatusCode().value()).isEqualTo(429);
        assertThat(response.getHeaders().getFirst("Retry-After")).isEqualTo("30");
        verifyNoInteractions(auth);
    }

    @Test void identifiantsInvalides() {
        assertThat(controller.login(request, http).getStatusCode().value()).isEqualTo(401);
        verify(limiter).recordFailure("1.2.3.4", "u");
    }

    @Test void bloqueApresEchec() {
        when(limiter.recordFailure("1.2.3.4", "u")).thenReturn(10L);
        assertThat(controller.login(request, http).getStatusCode().value()).isEqualTo(429);
    }

    @Test void requeteNulle() {
        assertThat(controller.login(null, http).getStatusCode().value()).isEqualTo(401);
        verify(auth).login(null, null);
    }
}
