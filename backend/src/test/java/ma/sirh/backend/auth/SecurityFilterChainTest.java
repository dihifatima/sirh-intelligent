package ma.sirh.backend.auth;

import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import ma.sirh.backend.health.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(HealthController.class)
@Import(SecurityConfig.class)
class SecurityFilterChainTest {
    @Autowired MockMvc mvc;
    @MockitoBean HealthService service;

    @Test void healthEstPublic() throws Exception {
        when(service.status()).thenReturn(new HealthResponse("UP"));
        mvc.perform(get("/api/health")).andExpect(status().isOk());
    }

    @Test void routeProtegee() throws Exception {
        mvc.perform(get("/api/candidates")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/candidates").with(jwt())).andExpect(status().isForbidden());
        mvc.perform(get("/api/candidates").with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_conseiller"))))
                .andExpect(status().isNotFound());
    }
}
