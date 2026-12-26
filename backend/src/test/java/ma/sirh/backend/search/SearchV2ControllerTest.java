package ma.sirh.backend.search;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import ma.sirh.backend.ingestion.CandidateImportService;
import ma.sirh.backend.search.v2.retrieval.HybridRetrievalResult;
import ma.sirh.backend.search.v2.verification.VerificationV2WireModels;
import ma.sirh.backend.search.v2.verification.VerifiedSearchV2Coordinator;
import ma.sirh.backend.search.v2.verification.VerifiedSearchV2Result;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class SearchV2ControllerTest {
    @MockitoBean CandidateImportService importer;
    @MockitoBean org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;
    @MockitoBean ma.sirh.backend.candidate.CandidateRepository candidates;
    @MockitoBean ma.sirh.backend.ingestion.CvFactPersistenceService cvFactPersistenceService;
    @MockitoBean ma.sirh.backend.candidate.CandidateQueryService candidateQueryService;
    @MockitoBean ma.sirh.backend.search.CandidateSearchService candidateSearchService;
    @MockitoBean ma.sirh.backend.auth.ConseillerAuthService conseillerAuthService;
    @MockitoBean VerifiedSearchV2Coordinator verifiedSearchV2Coordinator;
    @Autowired JwtEncoder encoder;
    @Autowired MockMvc mvc;

    private String conseillerToken() {
        Instant now = Instant.now();
        return encoder.encode(JwtEncoderParameters.from(
                JwsHeader.with(MacAlgorithm.HS256).build(),
                JwtClaimsSet.builder()
                        .issuer("sirh-backend")
                        .subject("conseiller")
                        .issuedAt(now)
                        .expiresAt(now.plusSeconds(300))
                        .claim("scope", "conseiller")
                        .build())).getTokenValue();
    }

    @Test
    void requiresAuthentication() throws Exception {
        mvc.perform(post("/api/candidates/search/v2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"Java developer\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsBlankQueryWith400() throws Exception {
        mvc.perform(post("/api/candidates/search/v2")
                        .header("Authorization", "Bearer " + conseillerToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"   \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").exists());
    }

    @Test
    void delegatesToVerifiedSearchV2CoordinatorAndReturnsResult() throws Exception {
        VerifiedSearchV2Result stub = new VerifiedSearchV2Result(
                VerificationV2WireModels.EXPECTED_SCHEMA_VERSION,
                LocalDate.of(2026, 12, 26),
                VerifiedSearchV2Result.OverallStatus.EMPTY_SHORTLIST,
                null,
                null,
                null,
                HybridRetrievalResult.CoverageInfo.empty(100, 100, 60),
                VerifiedSearchV2Result.VerificationCoverage.empty(),
                VerifiedSearchV2Result.Telemetry.zero(1, 1),
                VerifiedSearchV2Result.MatchedPage.empty(0, 20),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of());

        when(verifiedSearchV2Coordinator.searchAndVerify(eq("Développeur backend Spring Boot"), any(), any()))
                .thenReturn(stub);

        mvc.perform(post("/api/candidates/search/v2")
                        .header("Authorization", "Bearer " + conseillerToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"Développeur backend Spring Boot\",\"asOf\":\"2026-12-26\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.schemaVersion").value("verification.v2"))
                .andExpect(jsonPath("$.overallStatus").value("EMPTY_SHORTLIST"))
                .andExpect(jsonPath("$.telemetry.plannerCalls").value(1));

        // /api/candidates/search/verified also defaults to the V2 response!
        mvc.perform(post("/api/candidates/search/verified")
                        .header("Authorization", "Bearer " + conseillerToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"Développeur backend Spring Boot\",\"page\":0,\"size\":20}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.schemaVersion").value("verification.v2"))
                .andExpect(jsonPath("$.overallStatus").value("EMPTY_SHORTLIST"));
    }

    @Test
    void propagatesSemanticSearchExceptionStatus() throws Exception {
        when(verifiedSearchV2Coordinator.searchAndVerify(any(), any(), any()))
                .thenThrow(new SemanticSearchException(502, "Service IA indisponible"));

        mvc.perform(post("/api/candidates/search/v2")
                        .header("Authorization", "Bearer " + conseillerToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"Java developer\"}"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error").value("Service IA indisponible"));
    }
}
