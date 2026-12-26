package ma.sirh.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.ResultSet;
import java.util.List;
import ma.sirh.backend.dto.VerifiedSearchRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

class VerifiedSearchServiceTest {
    private final ObjectMapper mapper = new ObjectMapper();

    private ObjectNode preparation(boolean clarification) {
        ObjectNode prepared = mapper.createObjectNode();
        ObjectNode requirement = prepared.putArray("requirements").addObject();
        requirement.put("id", "req_1");
        requirement.put("importance", "mandatory");
        prepared.put("needs_clarification", clarification);
        prepared.put("clarification", clarification ? "Which experience?" : null);
        prepared.put("embedding_model", CandidateImportService.EMBEDDING_MODEL);
        prepared.put("embedding_dimensions", CandidateImportService.DIMENSIONS);
        if (!clarification) {
            ArrayNode vector = prepared.putArray("query_embedding");
            vector.add(1.0);
            for (int i = 1; i < CandidateImportService.DIMENSIONS; i++) vector.add(0.0);
        }
        return prepared;
    }

    private static String verdict(String status) {
        return "{\"assessments\":[{\"requirement_id\":\"req_1\",\"status\":\"" + status
                + "\",\"reason\":\"CV evidence checked\",\"supporting_passages\":[]}],"
                + "\"final_status\":\"" + ("satisfied".equals(status) ? "matched" : "not_matched") + "\"}";
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void rows(JdbcTemplate jdbc, int count) throws Exception {
        when(jdbc.query(anyString(), any(RowMapper.class), any(), any())).thenAnswer(call -> {
            RowMapper rowMapper = call.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            when(rs.getLong("id")).thenReturn(1L, 2L);
            when(rs.getString("full_name")).thenReturn("Nearest", "Qualified");
            when(rs.getString("city")).thenReturn(null, null);
            when(rs.getString("profile")).thenReturn("{\"sections\":[]}", "{\"sections\":[]}");
            when(rs.getString("blocks")).thenReturn("[]", "[]");
            when(rs.getDouble("similarity")).thenReturn(0.9, 0.7);
            var result = new java.util.ArrayList<>();
            for (int i = 0; i < count; i++) result.add(rowMapper.mapRow(rs, i));
            return result;
        });
    }

    @Test
    void nearestCandidateWithoutEvidenceCannotHideLowerVerifiedMatch() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        rows(jdbc, 2);
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://ai.test/prepare-search"))
                .andRespond(withSuccess(preparation(false).toString(), MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://ai.test/verify-candidate"))
                .andRespond(withSuccess(verdict("not_established"), MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://ai.test/verify-candidate"))
                .andRespond(withSuccess(verdict("satisfied"), MediaType.APPLICATION_JSON));
        var service = new VerifiedSearchService(jdbc, builder.build(), mapper);
        JsonNode result = service.search(new VerifiedSearchRequest("Java developer", 0, 5));
        assertFalse(result.path("noMatch").asBoolean());
        assertEquals(1, result.path("totalElements").asInt());
        assertEquals(2, result.path("content").get(0).path("id").asInt());
        assertEquals(1, result.path("excludedCandidates").get(0).path("id").asInt());
        server.verify();
    }

    @Test
    void aVerification502LeavesOtherMatchesAndMarksOnlyTheFailedCandidateUnverified() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        rows(jdbc, 2);
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://ai.test/prepare-search"))
                .andRespond(withSuccess(preparation(false).toString(), MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://ai.test/verify-candidate"))
                .andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        server.expect(requestTo("http://ai.test/verify-candidate"))
                .andRespond(withSuccess(verdict("satisfied"), MediaType.APPLICATION_JSON));
        JsonNode result = new VerifiedSearchService(jdbc, builder.build(), mapper)
                .search(new VerifiedSearchRequest("Java developer", 0, 5));
        assertEquals(1, result.path("totalElements").asInt());
        assertEquals(2, result.path("content").get(0).path("id").asInt());
        JsonNode failed = result.path("excludedCandidates").get(0);
        assertEquals(1, failed.path("id").asInt());
        assertEquals("needs_review", failed.path("finalStatus").asText());
        assertEquals("UNVERIFIED", failed.path("requirements").get(0).path("verdict").asText());
        assertTrue(failed.path("requirements").get(0).path("supporting_passages").isEmpty());
        server.verify();
    }

    @Test
    void noVerifiedCandidateReturnsZeroResults() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        rows(jdbc, 1);
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://ai.test/prepare-search"))
                .andRespond(withSuccess(preparation(false).toString(), MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://ai.test/verify-candidate"))
                .andRespond(withSuccess(verdict("not_established"), MediaType.APPLICATION_JSON));
        var result = new VerifiedSearchService(jdbc, builder.build(), mapper)
                .search(new VerifiedSearchRequest("Driver", 0, 5));
        assertTrue(result.path("noMatch").asBoolean());
        assertTrue(result.path("content").isEmpty());
        server.verify();
    }

    @Test
    void clarificationDoesNotQueryDatabase() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://ai.test/prepare-search"))
                .andRespond(withSuccess(preparation(true).toString(), MediaType.APPLICATION_JSON));
        var result = new VerifiedSearchService(jdbc, builder.build(), mapper)
                .search(new VerifiedSearchRequest("Experience", 0, 5));
        assertEquals("needs_clarification", result.path("searchStatus").asText());
        verifyNoInteractions(jdbc);
        server.verify();
    }

    @Test
    void aiValidationFailureIsNotReportedAsNetworkOutage() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://ai.test/prepare-search"))
                .andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        var service = new VerifiedSearchService(jdbc, builder.build(), mapper);
        SemanticSearchException error = assertThrows(SemanticSearchException.class,
                () -> service.search(new VerifiedSearchRequest("React developer", 0, 5)));
        assertEquals(502, error.status());
        assertEquals("La préparation IA de la recherche a échoué", error.getMessage());
        verifyNoInteractions(jdbc);
        server.verify();
    }
}
