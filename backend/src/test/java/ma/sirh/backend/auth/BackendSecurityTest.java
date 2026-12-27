package ma.sirh.backend.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@org.springframework.test.context.ContextConfiguration(initializers = ma.sirh.backend.testing.QaDatabaseGuard.class)
@SpringBootTest(properties = {
    "spring.autoconfigure.exclude=",
    "spring.config.import=",
    "spring.datasource.url=${CANDIDATE_TEST_DATABASE_URL}",
    "spring.datasource.username=${CANDIDATE_TEST_DATABASE_USER:sirh}",
    "spring.datasource.password=${CANDIDATE_TEST_DATABASE_PASSWORD}",
    "spring.jpa.hibernate.ddl-auto=validate",
    "ai.service.url=http://127.0.0.1:1",
    "apify.token=",
    "security.conseiller.username=",
    "security.conseiller.password="
})
@AutoConfigureMockMvc
@Transactional
class BackendSecurityTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder passwords;
    @Autowired JwtEncoder encoder;
    @Autowired ObjectMapper mapper;

    @Test void protectsCandidateImportSearchMatchingAndValidatesJwt() throws Exception {
        mvc.perform(get("/api/health")).andExpect(status().isOk());
        mvc.perform(get("/api/candidates")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/candidates/1")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/candidates/search").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/candidates/search/semantic").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/candidates/search/verified").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/candidates/match").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/cv/jobs")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/cv/jobs/" + UUID.randomUUID())).andExpect(status().isUnauthorized());

        String username = "test-" + UUID.randomUUID();
        String password = "local-test-password-long";
        jdbc.update("INSERT INTO conseiller_accounts(username, password_hash) VALUES (?, ?)", username, passwords.encode(password));
        assertTrue(jdbc.queryForObject("SELECT password_hash FROM conseiller_accounts WHERE username = ?", String.class, username).startsWith("$2"));
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(java.util.Map.of("username", username, "password", "wrong-password"))))
                .andExpect(status().isUnauthorized());
        String body = mapper.writeValueAsString(java.util.Map.of("username", username, "password", password));
        String token = mapper.readTree(mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(body)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("accessToken").asText();
        mvc.perform(get("/api/candidates").header("Authorization", "Bearer " + token)).andExpect(status().isOk());
        mvc.perform(get("/api/candidates").header("Authorization", "Bearer " + token + "x")).andExpect(status().isUnauthorized());
        String noExpiry = encoder.encode(JwtEncoderParameters.from(
                JwsHeader.with(MacAlgorithm.HS256).build(),
                JwtClaimsSet.builder().issuer("sirh-backend").subject(username)
                        .claim("scope", "conseiller").build())).getTokenValue();
        mvc.perform(get("/api/candidates").header("Authorization", "Bearer " + noExpiry))
                .andExpect(status().isUnauthorized());
        String noScope = token(username, "", Instant.now().plusSeconds(300));
        mvc.perform(get("/api/candidates").header("Authorization", "Bearer " + noScope)).andExpect(status().isForbidden());
        String expired = token(username, "conseiller", Instant.now().minusSeconds(300));
        mvc.perform(get("/api/candidates").header("Authorization", "Bearer " + expired)).andExpect(status().isUnauthorized());
    }
    @Test void repeatedFailuresReturn429AndIgnoreForwardedIp() throws Exception {
        String body = mapper.writeValueAsString(java.util.Map.of("username", "missing-" + UUID.randomUUID(), "password", "wrong-password"));
        for (int attempt = 1; attempt < 5; attempt++)
            mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(body)
                    .header("X-Forwarded-For", "203.0.113." + attempt)
                    .with(request -> { request.setRemoteAddr("192.0.2.47"); return request; }))
                    .andExpect(status().isUnauthorized());
        var limited = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(body)
                .header("X-Forwarded-For", "203.0.113.99")
                .with(request -> { request.setRemoteAddr("192.0.2.47"); return request; }))
                .andExpect(status().isTooManyRequests()).andReturn().getResponse();
        assertNotNull(limited.getHeader("Retry-After"));
        assertTrue(Long.parseLong(limited.getHeader("Retry-After")) > 0);
        assertFalse(limited.getContentAsString().contains("accessToken"));
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(java.util.Map.of("username", "another-" + UUID.randomUUID(), "password", "wrong")))
                .with(request -> { request.setRemoteAddr("192.0.2.47"); return request; }))
                .andExpect(status().isTooManyRequests());
    }
    private String token(String username, String scope, Instant expires) {
        var claims = JwtClaimsSet.builder().issuer("sirh-backend").subject(username)
                .issuedAt(expires.minusSeconds(60)).expiresAt(expires).claim("scope", scope).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }
}
