package ma.sirh.backend.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import ma.sirh.backend.dto.VerifiedSearchRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@EnabledIfEnvironmentVariable(named = "AI_V2_TEST_DATABASE_URL", matches = ".+")
class AiV2DatabaseTest {
    @Test
    void persistsAJobSearchesItsProfileAndRecordsRecruiterAction() {
        var dataSource = new DriverManagerDataSource(System.getenv("AI_V2_TEST_DATABASE_URL"), "sirh",
                System.getenv("POSTGRES_PASSWORD"));
        var jdbc = new JdbcTemplate(dataSource);
        assertEquals("sirh_ai_final", jdbc.queryForObject("SELECT current_database()", String.class));
        var transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        var mapper = new ObjectMapper();
        transaction.executeWithoutResult(status -> {
            status.setRollbackOnly();
            var store = new AiV2Store(jdbc, mapper, mock(CandidateImportService.class));
            String hash = "d".repeat(64);
            byte[] pdf = "%PDF- AI V2 fixture".getBytes(StandardCharsets.UTF_8);
            UUID job = store.submit(hash, pdf).jobId();
            assertEquals(job, store.submit(hash, pdf).jobId());
            var work = store.claim();
            assertNotNull(work);
            assertEquals(job, work.id());
            ArrayNode vector = mapper.createArrayNode().add(1.0);
            for (int i = 1; i < CandidateImportService.DIMENSIONS; i++) vector.add(0.0);
            var analysis = mapper.createObjectNode()
                    .put("status", "DONE").put("pipeline_version", AiV2Store.PIPELINE)
                    .put("prompt_version", "profile-v2.1").put("extraction_model", "fixture")
                    .put("embedding_model", CandidateImportService.EMBEDDING_MODEL).put("embedding_dimensions", 4096)
                    .put("search_text", "Python API");
            analysis.putObject("profile").put("name", "Fictional search candidate").putArray("sections");
            analysis.putObject("structured_profile").putObject("identity").putObject("name")
                    .put("value", "Fictional search candidate");
            analysis.putObject("derived").put("rules_version", "rules-v2.1").putArray("normalized_languages");
            analysis.putArray("blocks").addObject().put("id", 1).put("text", "Python API").putArray("pages").add(1);
            analysis.putArray("passages");
            analysis.putArray("experiences");
            analysis.putArray("entities").addObject().put("kind", "skill").put("raw", "Python")
                    .put("raw_key", "python").put("key", "python").put("canonical", "Python")
                    .put("confidence", 1).put("method", "exact").putArray("provenance")
                    .addObject().put("block_id", 1).put("quote", "Python");
            analysis.withArray("entities").get(0).withArray("candidates");
            analysis.set("profile_embedding", vector);
            store.finish(work, analysis);
            var jobResult = store.get(job);
            long id = jobResult.candidateId();
            assertEquals("SUCCEEDED", jobResult.status());
            assertEquals(id, store.submit(hash, pdf).candidateId());
            assertEquals(0, jdbc.queryForObject(
                    "SELECT count(*) FROM ai_v2.cv_jobs WHERE id=? AND pdf IS NOT NULL", Integer.class, job));

            RestClient.Builder builder = RestClient.builder().baseUrl("http://ai.test");
            MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
            server.expect(requestTo("http://ai.test/v2/parse-search")).andRespond(withSuccess("""
                {"requirements":[{"id":"r1","criterion":"Python","kind":"skill","key":"python",
                    "importance":"mandatory"}],"semantic_intent":"","prompt_version":"search-v2.1",
                  "clarification":null,"notices":[],"needs_clarification":false}
                """, MediaType.APPLICATION_JSON));
            var embeddings = mapper.createObjectNode().put("embedding_model", CandidateImportService.EMBEDDING_MODEL)
                    .put("hyde_count", 0).put("hyde_degraded", false);
            embeddings.putArray("vectors").add(vector);
            server.expect(requestTo("http://ai.test/v2/vectors"))
                    .andRespond(withSuccess(embeddings.toString(), MediaType.APPLICATION_JSON));
            String verdict = """
                [{"id":%d,"rerankingScore":1.0,"finalStatus":"matched","requirements":[
                  {"requirement_id":"r1","verdict":"MET","status":"satisfied"}]}]
                """.formatted(id);
            server.expect(requestTo("http://ai.test/v2/rerank")).andRespond(withSuccess(verdict, MediaType.APPLICATION_JSON));
            var search = new AiV2Search(jdbc, mapper, builder.build(), true, false, 60, 40);
            var response = search.search(new VerifiedSearchRequest("Python", 0, 20));
            assertEquals("MATCH_FOUND", response.path("decision").asText());
            assertEquals("Python", response.path("content").get(0).path("matchingSkills").get(0).asText());
            assertEquals(1.0, response.path("content").get(0).path("semanticSimilarity").asDouble());
            assertTrue(search.recordAction(UUID.fromString(response.path("searchId").asText()), id, "REJECT", "RELEVANCE"));
            assertEquals("RELEVANCE", jdbc.queryForObject(
                    "SELECT reason_code FROM ai_v2.recruiter_actions WHERE candidate_id=?", String.class, id));
            server.verify();
        });
    }
}
