package ma.sirh.backend.health;

import ma.sirh.backend.ingestion.CandidateImportService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
    "management.endpoints.web.exposure.include=health,info,prometheus",
    "management.endpoint.health.probes.enabled=true",
    "management.endpoint.health.show-details=when_authorized",
    "management.metrics.tags.application=sirh-backend",
    "management.metrics.distribution.percentiles-histogram.http.server.requests=true",
    "management.health.db.enabled=false"
})
@AutoConfigureMockMvc
@AutoConfigureObservability
class ActuatorMonitoringTest {
    @MockitoBean CandidateImportService importer;
    @MockitoBean org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;
    @MockitoBean ma.sirh.backend.candidate.CandidateRepository candidates;
    @MockitoBean ma.sirh.backend.ingestion.CvFactPersistenceService cvFactPersistenceService;
    @MockitoBean ma.sirh.backend.candidate.CandidateQueryService candidateQueryService;
    @MockitoBean ma.sirh.backend.search.CandidateSearchService candidateSearchService;
    @MockitoBean ma.sirh.backend.auth.ConseillerAuthService conseillerAuthService;
    @Autowired MockMvc mvc;

    @Test
    void exposesActuatorHealthWithoutAuth() throws Exception {
        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void exposesPrometheusMetricsWithoutAuth() throws Exception {
        mvc.perform(get("/api/health")).andExpect(status().isOk());
        mvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("jvm_memory_used_bytes")))
                .andExpect(content().string(containsString("http_server_requests_seconds_count")))
                .andExpect(content().string(containsString("application=\"sirh-backend\"")));
    }

    @Test
    void keepsProtectedApiEndpointsSecured() throws Exception {
        mvc.perform(get("/api/candidates"))
                .andExpect(status().isUnauthorized());
    }
}
