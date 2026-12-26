package ma.sirh.backend.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.util.List;
import ma.sirh.backend.dto.VerifiedSearchRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class AiV2SearchTest {
    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void mandatoryFailureStopsBeforeEmbeddingsAndExplainsFilter() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq(AiV2Store.PIPELINE))).thenReturn(0);
        when(jdbc.query(contains("filter_status"), any(RowMapper.class), eq(false), anyString(),
                eq(AiV2Store.PIPELINE), eq(CandidateImportService.EMBEDDING_MODEL))).thenAnswer(call -> {
            ResultSet row = mock(ResultSet.class);
            when(row.getLong(1)).thenReturn(42L);
            when(row.getString(2)).thenReturn("{\"r1\":\"MISSING\"}");
            return List.of(((RowMapper) call.getArgument(1)).mapRow(row, 0));
        });
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://ai.test/v2/parse-search")).andRespond(withSuccess("""
            {"requirements":[{"id":"r1","criterion":"48 mois professionnels","kind":"professional",
                "importance":"mandatory","minimum":48}],
              "prompt_version":"search-v2.1","clarification":null,"notices":[],"needs_clarification":false}
            """, MediaType.APPLICATION_JSON));
        var service = new AiV2Search(jdbc, new ObjectMapper(), builder.build(), false, true, 60, 40);
        var result = service.search(new VerifiedSearchRequest("Au moins quatre ans", 0, 20));
        assertEquals("NO_SUITABLE_CANDIDATE", result.path("decision").asText());
        assertEquals(1, result.path("filters").get(0).path("eliminated").asInt());
        assertTrue(result.path("explanation").asText().contains("48 mois professionnels"));
        assertTrue(result.path("content").isEmpty());
        verify(jdbc).update(contains("INSERT INTO ai_v2.search_events"), any(), eq("NO_SUITABLE_CANDIDATE"),
                anyString(), eq("search-v2.1"), anyString());
        server.verify();
    }
}
