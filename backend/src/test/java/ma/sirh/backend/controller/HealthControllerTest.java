package ma.sirh.backend.controller;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import ma.sirh.backend.service.CandidateImportService;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class HealthControllerTest {
    @MockitoBean CandidateImportService importer;
    @MockitoBean ma.sirh.backend.repository.CandidateRepository candidates;
    @MockitoBean ma.sirh.backend.service.CvFactPersistenceService cvFactPersistenceService;
    @MockitoBean ma.sirh.backend.service.CandidateQueryService candidateQueryService;
    @MockitoBean ma.sirh.backend.service.CandidateSearchService candidateSearchService;
    @MockitoBean ma.sirh.backend.service.VerifiedSearchService verifiedSearchService;
    @MockitoBean ma.sirh.backend.service.ConseillerAuthService conseillerAuthService;
    @Autowired MockMvc mvc;

    @Test
    void returnsUp() throws Exception {
        mvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"status\":\"UP\"}"));
    }
}
