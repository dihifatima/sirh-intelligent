package ma.sirh.backend.health;

import ma.sirh.backend.ingestion.CandidateImportService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class HealthControllerTest {
    @MockitoBean CandidateImportService importer;
    @MockitoBean org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;
    @MockitoBean ma.sirh.backend.candidate.CandidateRepository candidates;
    @MockitoBean ma.sirh.backend.ingestion.CvFactPersistenceService cvFactPersistenceService;
    @MockitoBean ma.sirh.backend.candidate.CandidateQueryService candidateQueryService;
    @MockitoBean ma.sirh.backend.search.CandidateSearchService candidateSearchService;
    @MockitoBean ma.sirh.backend.auth.ConseillerAuthService conseillerAuthService;
    @Autowired MockMvc mvc;

    @Test
    void returnsUp() throws Exception {
        mvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"status\":\"UP\"}"));
    }
}
