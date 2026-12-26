package ma.sirh.backend.searchv2;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import ma.sirh.backend.dto.SearchPlanV2;
import ma.sirh.backend.service.CandidateImportService;
import ma.sirh.backend.service.SearchPlanV2Client;
import ma.sirh.backend.service.SemanticSearchException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Offline unit tests for STEP 07: all 10 numerical RRF fusion examples (F01-F10),
 * SearchEmbeddingV2Client validation (H23, H25, H36), clarification/malformed/missing-hints
 * orchestration (H01, H02, H07, H26, H27, H28, H35).
 */
class HybridFusionAndClientUnitTest {
    private static final LocalDate AS_OF = LocalDate.of(2025, 1, 1);
    private final ObjectMapper mapper = new ObjectMapper();
    private final SqlPlanCompiler compiler = new SqlPlanCompiler();

    private String readFixture(String name) throws Exception {
        try (InputStream stream = getClass().getResourceAsStream("/fixtures/search_v2/" + name)) {
            assertNotNull(stream, "Missing fixture: " + name);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void allTenNumericalFusionExamplesF01ThroughF10MatchExactSpec() throws Exception {
        JsonNode root = mapper.readTree(readFixture("step07_acceptance_cases.json"));
        double tol = root.path("absoluteTolerance").asDouble(1e-12);
        JsonNode examples = root.path("fusionExamples");
        assertEquals(10, examples.size());

        for (JsonNode ex : examples) {
            String id = ex.path("id").asText();
            List<Long> sqlIds = new ArrayList<>();
            ex.path("sqlOrderedIds").forEach(n -> sqlIds.add(n.asLong()));
            List<Long> semIds = new ArrayList<>();
            ex.path("semanticOrderedIds").forEach(n -> semIds.add(n.asLong()));
            int k = ex.path("k").asInt();
            int sqlWin = ex.path("sqlWindow").asInt();
            int semWin = ex.path("semanticWindow").asInt();

            ReciprocalRankFusion.FusionOutput out = ReciprocalRankFusion.fuse(sqlIds, semIds, k, sqlWin, semWin);
            JsonNode expected = ex.path("expected");
            assertEquals(expected.size(), out.items().size(), id + " union size");

            for (int i = 0; i < expected.size(); i++) {
                JsonNode exp = expected.get(i);
                ReciprocalRankFusion.FusedRank act = out.items().get(i);
                assertEquals(exp.path("candidateId").asLong(), act.candidateId(), id + " candidateId@" + i);
                if (exp.path("sqlRank").isNull()) assertNull(act.sqlRank(), id + " sqlRank@" + i);
                else assertEquals(exp.path("sqlRank").asInt(), act.sqlRank(), id + " sqlRank@" + i);
                if (exp.path("semanticRank").isNull()) assertNull(act.semanticRank(), id + " semRank@" + i);
                else assertEquals(exp.path("semanticRank").asInt(), act.semanticRank(), id + " semRank@" + i);
                assertEquals(exp.path("rrf").asDouble(), act.rrfScore(), tol, id + " rrf@" + i);
                assertEquals(exp.path("position").asInt(), act.position(), id + " pos@" + i);
            }

            // H27: Pure pagination over F01 with size 2 -> [101, 103] then [102, 104]
            if ("F01_worked".equals(id)) {
                List<Long> page0 = ReciprocalRankFusion.slicePage(out.items(), 0, 2).stream()
                        .map(ReciprocalRankFusion.FusedRank::candidateId).toList();
                List<Long> page1 = ReciprocalRankFusion.slicePage(out.items(), 1, 2).stream()
                        .map(ReciprocalRankFusion.FusedRank::candidateId).toList();
                assertEquals(List.of(101L, 103L), page0);
                assertEquals(List.of(102L, 104L), page1);
            }

            // H28: Truncation flags on F08
            if ("F08_source_windows".equals(id)) {
                assertTrue(out.sqlTruncated());
                assertTrue(out.semanticTruncated());
                assertEquals(3, out.unionSize());
            }
        }
    }

    @Test
    void h01H02H07H35ClarificationMalformedMissingHintsAndLimits() throws Exception {
        SearchPlanV2Client planner = mock(SearchPlanV2Client.class);
        QueryEmbeddingProvider embedder = mock(QueryEmbeddingProvider.class);
        HybridDbExecutor db = mock(HybridDbExecutor.class);
        var coordinator = new HybridRetrievalCoordinator(planner, embedder, compiler, db);

        // H01: Clarification bypasses SQL and embeddings
        SearchPlanV2 clarify = mapper.readValue(readFixture("plan_q31_ambiguous_duration_clarify.json"), SearchPlanV2.class);
        HybridRetrievalResult r01 = coordinator.retrieve(clarify, HybridRetrievalRequest.defaults(AS_OF));
        assertEquals(HybridRetrievalResult.Status.CLARIFICATION_REQUIRED, r01.status());
        assertEquals("ambiguous_experience_scope", r01.clarification().reasonCode());
        assertEquals(0, r01.telemetry().executedSqlStatements());
        assertEquals(0, r01.telemetry().embeddingBatchCallCount());
        verifyNoInteractions(planner, embedder, db);

        // H02: Malformed plan fails before retrieval
        SearchPlanV2 validQ01 = mapper.readValue(readFixture("plan_q01_opening_ready.json"), SearchPlanV2.class);
        SearchPlanV2 badVer = new SearchPlanV2(
                "search_plan.v99", validQ01.plannerModel(), validQ01.promptVersion(),
                validQ01.normalizationRulesVersion(), validQ01.queryLanguage(), validQ01.originalQuery(),
                "ready", null, validQ01.requiredGroups(), validQ01.preferenceGroups(),
                validQ01.atoms(), validQ01.sharedActivityConstraints(), validQ01.semanticHints());
        assertThrows(IllegalArgumentException.class,
                () -> coordinator.retrieve(badVer, HybridRetrievalRequest.defaults(AS_OF)));
        verifyNoInteractions(planner, embedder, db);

        // H07: Semantic-only plan lacking usable hints -> INCOMPLETE_UNAVAILABLE (no false no-match)
        String q = "Conception d'architecture distribuée";
        var semAtom = new SearchPlanV2.Atom("r1", "semantic_capability", "positive",
                List.of(new SearchPlanV2.SourceSpan(q, 0, q.length())),
                "semantic_passage", "semantic_and_verification", "cv_passages",
                new SearchPlanV2.SemanticCapabilityCondition("semantic_capability", q, null));
        SearchPlanV2 noHintSemPlan = new SearchPlanV2(
                "search_plan.v2", "deepseek/deepseek-v4.1-flash-1214", "2026-12-25.v1", "1", "fr", q,
                "ready", null,
                List.of(new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1"))))),
                List.of(), List.of(semAtom), List.of(), List.of());
        HybridRetrievalResult r07 = coordinator.retrieve(noHintSemPlan, HybridRetrievalRequest.defaults(AS_OF));
        assertEquals(HybridRetrievalResult.Status.INCOMPLETE_UNAVAILABLE, r07.status());
        assertEquals(HybridRetrievalResult.SourceMode.NONE, r07.sourceMode());
        verifyNoInteractions(planner, embedder, db);

        // H35: Invalid limits rejected cleanly
        assertThrows(IllegalArgumentException.class, () -> new HybridRetrievalRequest(AS_OF, 0, 100, 100, 0, 20, 0, 20, null));
        assertThrows(IllegalArgumentException.class, () -> new HybridRetrievalRequest(AS_OF, 60, 0, 100, 0, 20, 0, 20, null));
        assertThrows(IllegalArgumentException.class, () -> new HybridRetrievalRequest(AS_OF, 60, 100, -1, 0, 20, 0, 20, null));
        assertThrows(IllegalArgumentException.class, () -> new HybridRetrievalRequest(AS_OF, 60, 50000, 100, 0, 20, 0, 20, null));
        assertThrows(IllegalArgumentException.class, () -> new HybridRetrievalRequest(AS_OF, 60, 100, 100, 0, 200, 0, 20, null));
    }

    @Test
    void h23H25H26H36EmbeddingClientValidationProviderFailureDbFailureAndPrivacy() {
        var client = new SearchEmbeddingV2Client(RestClient.builder().baseUrl("http://ai.test").build(), mapper);
        Set<String> ids = Set.of("h1");

        // Wrong model
        ObjectNode badModel = mapper.createObjectNode();
        badModel.put("embedding_model", "other/model").put("embedding_dimensions", 4096);
        badModel.putArray("embeddings").addObject().put("id", "h1").set("embedding", unitVecNode(0, 4096));
        assertThrows(SemanticSearchException.class, () -> client.decodeAndValidate(badModel, ids));

        // 4095 dimensions
        ObjectNode badDim = mapper.createObjectNode();
        badDim.put("embedding_model", CandidateImportService.EMBEDDING_MODEL).put("embedding_dimensions", 4096);
        badDim.putArray("embeddings").addObject().put("id", "h1").set("embedding", unitVecNode(0, 4095));
        assertThrows(SemanticSearchException.class, () -> client.decodeAndValidate(badDim, ids));

        // Zero norm
        ObjectNode zeroNorm = mapper.createObjectNode();
        zeroNorm.put("embedding_model", CandidateImportService.EMBEDDING_MODEL).put("embedding_dimensions", 4096);
        ArrayNode zeros = mapper.createArrayNode();
        for (int i = 0; i < 4096; i++) zeros.add(0.0);
        zeroNorm.putArray("embeddings").addObject().put("id", "h1").set("embedding", zeros);
        assertThrows(SemanticSearchException.class, () -> client.decodeAndValidate(zeroNorm, ids));

        // Missing item / duplicate ID
        ObjectNode dupId = mapper.createObjectNode();
        dupId.put("embedding_model", CandidateImportService.EMBEDDING_MODEL).put("embedding_dimensions", 4096);
        ArrayNode arr = dupId.putArray("embeddings");
        arr.addObject().put("id", "h1").set("embedding", unitVecNode(0, 4096));
        arr.addObject().put("id", "h1").set("embedding", unitVecNode(0, 4096));
        assertThrows(SemanticSearchException.class, () -> client.decodeAndValidate(dupId, Set.of("h1", "h2")));

        // H25 + H36: Provider 502 never leaks query marker
        String marker = "PRIVACY_TOKEN_ABC_777";
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://ai.test/embed-search-v2"))
                .andRespond(withStatus(HttpStatus.BAD_GATEWAY).body("secret " + marker));
        var failingClient = new SearchEmbeddingV2Client(builder.build(), mapper);
        SemanticSearchException err = assertThrows(SemanticSearchException.class,
                () -> failingClient.embedHints(List.of(new QueryEmbeddingProvider.HintInput("h1", marker))));
        assertEquals(502, err.status());
        assertFalse(err.getMessage().contains(marker));
        server.verify();

        // H26: Semantic DB repository failure -> controlled 500, never empty success
        NamedParameterJdbcTemplate failingJdbc = mock(NamedParameterJdbcTemplate.class);
        doThrow(new DataAccessResourceFailureException("pgvector down"))
                .when(failingJdbc).query(anyString(), any(SqlParameterSource.class), any(RowCallbackHandler.class));
        var semRepo = new SemanticRetrievalRepository(failingJdbc, compiler);
        String q = "Java";
        var skillAtom = new SearchPlanV2.Atom("r1", "skill", "positive",
                List.of(new SearchPlanV2.SourceSpan("Java", 0, 4)),
                "declared_skill", "structured_only", "cv_skill_occurrences",
                new SearchPlanV2.SkillCondition("skill", "java", "Java", true, true, List.of("declared_skill"), null, null, false));
        var hint = new SearchPlanV2.SemanticHint("h1", "Java", List.of("r1"), "g1", 0);
        SearchPlanV2 plan = new SearchPlanV2(
                "search_plan.v2", "deepseek/deepseek-v4.1-flash-1214", "2026-12-25.v1", "1", "fr", q,
                "ready", null,
                List.of(new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1"))))),
                List.of(), List.of(skillAtom), List.of(), List.of(hint));
        double[] vec = new double[4096];
        vec[0] = 1.0;
        var compiledSem = semRepo.compileSemanticQuery(plan, AS_OF, List.of(hint), Map.of("h1", vec), 10, null);
        SemanticSearchException dbErr = assertThrows(SemanticSearchException.class,
                () -> semRepo.execute(compiledSem, 10));
        assertEquals(500, dbErr.status());
    }

    private ArrayNode unitVecNode(int coord, int dims) {
        ArrayNode node = mapper.createArrayNode();
        for (int i = 0; i < dims; i++) node.add(i == coord ? 1.0 : 0.0);
        return node;
    }
}
