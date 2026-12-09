package ma.sirh.backend.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

class RateLimitInterceptorTest {
    private final ObjectMapper mapper = new ObjectMapper();

    private RateLimitInterceptor interceptor(boolean enabled, int searchMax, int aiConcurrency) {
        return new RateLimitInterceptor(mapper, enabled, 1000,
                searchMax, 60, 5, 60, 120, 60, aiConcurrency);
    }

    private static MockHttpServletRequest aiSearchRequest() {
        return new MockHttpServletRequest("POST", "/api/candidates/search/verified");
    }

    private static void authenticate(String name) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                name, "n/a", List.of(new SimpleGrantedAuthority("SCOPE_conseiller"))));
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void rejectsRequestsAboveTheQuotaWithRetryAfter() throws Exception {
        RateLimitInterceptor interceptor = interceptor(true, 1, 3);
        authenticate("conseiller");

        MockHttpServletRequest first = aiSearchRequest();
        MockHttpServletResponse firstResponse = new MockHttpServletResponse();
        assertTrue(interceptor.preHandle(first, firstResponse, new Object()));
        interceptor.afterCompletion(first, firstResponse, new Object(), null);

        MockHttpServletResponse secondResponse = new MockHttpServletResponse();
        assertFalse(interceptor.preHandle(aiSearchRequest(), secondResponse, new Object()));
        assertEquals(429, secondResponse.getStatus());
        assertNotNull(secondResponse.getHeader("Retry-After"));
    }

    @Test
    void rejectsASecondConcurrentAiRequestForTheSameUser() throws Exception {
        RateLimitInterceptor interceptor = interceptor(true, 10, 3);
        authenticate("conseiller");

        MockHttpServletRequest first = aiSearchRequest();
        MockHttpServletResponse firstResponse = new MockHttpServletResponse();
        assertTrue(interceptor.preHandle(first, firstResponse, new Object()));

        MockHttpServletResponse secondResponse = new MockHttpServletResponse();
        assertFalse(interceptor.preHandle(aiSearchRequest(), secondResponse, new Object()));
        assertEquals(429, secondResponse.getStatus());

        interceptor.afterCompletion(first, firstResponse, new Object(), null);
        MockHttpServletResponse thirdResponse = new MockHttpServletResponse();
        assertTrue(interceptor.preHandle(aiSearchRequest(), thirdResponse, new Object()));
    }

    @Test
    void ignoresUnpricedRoutesAndDisabledConfiguration() throws Exception {
        authenticate("conseiller");
        RateLimitInterceptor interceptor = interceptor(true, 10, 3);
        MockHttpServletResponse healthResponse = new MockHttpServletResponse();
        assertTrue(interceptor.preHandle(new MockHttpServletRequest("GET", "/api/health"),
                healthResponse, new Object()));
        assertEquals(200, healthResponse.getStatus());

        RateLimitInterceptor disabled = interceptor(false, 1, 3);
        for (int i = 0; i < 3; i++) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            assertTrue(disabled.preHandle(aiSearchRequest(), response, new Object()));
        }
    }
}
