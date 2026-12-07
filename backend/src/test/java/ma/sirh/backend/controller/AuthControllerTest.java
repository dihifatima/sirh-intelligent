package ma.sirh.backend.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.Map;
import ma.sirh.backend.service.ConseillerAuthService;
import ma.sirh.backend.service.LoginRateLimiter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

class AuthControllerTest {

    private static final String IP = "10.0.0.1";

    private ConseillerAuthService auth;
    private LoginRateLimiter limiter;
    private AuthController controller;
    private MockHttpServletRequest servletRequest;

    @BeforeEach
    void setUp() {
        auth = mock(ConseillerAuthService.class);
        limiter = mock(LoginRateLimiter.class);
        controller = new AuthController(auth, limiter);
        servletRequest = new MockHttpServletRequest();
        servletRequest.setRemoteAddr(IP);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> body(ResponseEntity<?> response) {
        return (Map<String, Object>) response.getBody();
    }

    @Test
    void loginReturns429WhenAlreadyRateLimited() {
        doReturn(30L).when(limiter).retryAfter(IP, "bob");

        ResponseEntity<?> response = controller.login(new AuthController.LoginRequest("bob", "pw"), servletRequest);

        assertEquals(429, response.getStatusCode().value());
        assertEquals("30", response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER));
        assertEquals("no-store", response.getHeaders().getCacheControl());
        assertEquals("Trop de tentatives. Réessayez plus tard.", body(response).get("error"));
        verifyNoInteractions(auth);
        verify(limiter, never()).recordFailure(IP, "bob");
    }

    @Test
    void loginReturnsTokenWhenCredentialsAreValid() {
        doReturn("jwt-token").when(auth).login("bob", "pw");

        ResponseEntity<?> response = controller.login(new AuthController.LoginRequest("bob", "pw"), servletRequest);

        Object expiresIn = auth.expiration();
        Map<String, Object> body = body(response);
        assertEquals(200, response.getStatusCode().value());
        assertEquals("no-store", response.getHeaders().getCacheControl());
        assertEquals("jwt-token", body.get("accessToken"));
        assertEquals("Bearer", body.get("tokenType"));
        assertEquals(expiresIn, body.get("expiresIn"));
        verify(limiter).recordSuccess("bob");
        verify(limiter, never()).recordFailure(IP, "bob");
    }

    @Test
    void loginReturns401WhenCredentialsAreInvalid() {
        doReturn(null).when(auth).login("bob", "bad");
        doReturn(0L).when(limiter).recordFailure(IP, "bob");

        ResponseEntity<?> response = controller.login(new AuthController.LoginRequest("bob", "bad"), servletRequest);

        assertEquals(401, response.getStatusCode().value());
        assertEquals("no-store", response.getHeaders().getCacheControl());
        assertEquals("Identifiants invalides", body(response).get("error"));
        verify(limiter).recordFailure(IP, "bob");
        verify(limiter, never()).recordSuccess("bob");
    }

    @Test
    void loginReturns429WhenFailureTriggersRateLimit() {
        doReturn(null).when(auth).login("bob", "bad");
        doReturn(60L).when(limiter).recordFailure(IP, "bob");

        ResponseEntity<?> response = controller.login(new AuthController.LoginRequest("bob", "bad"), servletRequest);

        assertEquals(429, response.getStatusCode().value());
        assertEquals("60", response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER));
        assertEquals("Trop de tentatives. Réessayez plus tard.", body(response).get("error"));
        verify(limiter, never()).recordSuccess("bob");
    }

    @Test
    void loginHandlesNullRequestBodyAs401() {
        doReturn(null).when(auth).login(null, null);
        doReturn(0L).when(limiter).recordFailure(IP, null);

        ResponseEntity<?> response = controller.login(null, servletRequest);

        assertEquals(401, response.getStatusCode().value());
        assertEquals("Identifiants invalides", body(response).get("error"));
        verify(auth).login(null, null);
        verify(limiter).retryAfter(IP, null);
        verify(limiter).recordFailure(IP, null);
        assertNull(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER));
    }
}