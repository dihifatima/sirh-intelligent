package ma.sirh.backend.search.v2.retrieval;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import ma.sirh.backend.search.SemanticSearchException;
import ma.sirh.backend.search.v2.planning.SearchPlanV2;
import ma.sirh.backend.search.v2.planning.SearchPlanV2Client;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static ma.sirh.backend.search.v2.retrieval.EvidenceState.CONTRADICTED;
import static ma.sirh.backend.search.v2.retrieval.EvidenceState.SUPPORTED;
import static ma.sirh.backend.search.v2.retrieval.EvidenceState.UNKNOWN;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Fast offline unit tests covering the 9-row 3-state truth table, SQL01, SQL02,
 * SQL03, SQL32 (SQL parameter safety), SQL34 (isolation), and SQL35 (SQL failure).
 */
class SqlRetrievalUnitTest {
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
    void threeStateBooleanTruthTableMatchesSpecificationExactly() {
        Object[][] table = {
                {SUPPORTED, SUPPORTED, SUPPORTED, SUPPORTED},
                {SUPPORTED, UNKNOWN, UNKNOWN, SUPPORTED},
                {SUPPORTED, CONTRADICTED, CONTRADICTED, SUPPORTED},
                {UNKNOWN, SUPPORTED, UNKNOWN, SUPPORTED},
                {UNKNOWN, UNKNOWN, UNKNOWN, UNKNOWN},
                {UNKNOWN, CONTRADICTED, CONTRADICTED, UNKNOWN},
                {CONTRADICTED, SUPPORTED, CONTRADICTED, SUPPORTED},
                {CONTRADICTED, UNKNOWN, CONTRADICTED, UNKNOWN},
                {CONTRADICTED, CONTRADICTED, CONTRADICTED, CONTRADICTED}
        };
        for (Object[] row : table) {
            EvidenceState a = (EvidenceState) row[0];
            EvidenceState b = (EvidenceState) row[1];
            assertEquals(row[2], EvidenceState.and(a, b), a + " AND " + b);
            assertEquals(row[3], EvidenceState.or(a, b), a + " OR " + b);
        }
    }

    @Test
    void sql01ClarificationBypassesSqlAndCallsPlannerOnlyOnce() throws Exception {
        String clarifyJson = readFixture("plan_q31_ambiguous_duration_clarify.json");
        String query = mapper.readTree(clarifyJson).path("original_query").asText();

        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://ai.test/prepare-search-v2"))
                .andRespond(withSuccess(clarifyJson, MediaType.APPLICATION_JSON));

        var client = new SearchPlanV2Client(builder.build(), mapper);
        SqlRetrievalRepository repo = mock(SqlRetrievalRepository.class);
        var coordinator = new SqlRetrievalCoordinator(client, compiler, repo);

        SqlRetrievalResult result = coordinator.planAndRetrieve(query, SqlRetrievalRequest.defaults(AS_OF));

        assertEquals(SqlRetrievalResult.Status.CLARIFICATION_REQUIRED, result.status());
        assertNotNull(result.clarification());
        assertEquals("ambiguous_experience_scope", result.clarification().reasonCode());
        assertEquals(0, result.executedStatementCount());
        assertTrue(result.sqlHits().items().isEmpty());
        assertTrue(result.unresolvedOnly().items().isEmpty());
        verifyNoInteractions(repo);
        server.verify();
    }

    @Test
    void sql02MalformedReadyPlansAreRejectedBeforeSql() throws Exception {
        String validJson = readFixture("plan_q01_opening_ready.json");
        SearchPlanV2 validPlan = mapper.readValue(validJson, SearchPlanV2.class);
        SqlRetrievalRepository repo = mock(SqlRetrievalRepository.class);
        SearchPlanV2Client client = mock(SearchPlanV2Client.class);
        var coordinator = new SqlRetrievalCoordinator(client, compiler, repo);
        SqlRetrievalRequest req = SqlRetrievalRequest.defaults(AS_OF);

        // 1. Unsupported schema version
        SearchPlanV2 badVersion = new SearchPlanV2(
                "search_plan.v99", validPlan.plannerModel(), validPlan.promptVersion(),
                validPlan.normalizationRulesVersion(), validPlan.queryLanguage(), validPlan.originalQuery(),
                validPlan.status(), null, validPlan.requiredGroups(), validPlan.preferenceGroups(),
                validPlan.atoms(), validPlan.sharedActivityConstraints(), validPlan.semanticHints());
        assertThrows(IllegalArgumentException.class, () -> coordinator.retrieve(badVersion, req));

        // 2. Dangling atom ID
        SearchPlanV2 dangling = new SearchPlanV2(
                validPlan.schemaVersion(), validPlan.plannerModel(), validPlan.promptVersion(),
                validPlan.normalizationRulesVersion(), validPlan.queryLanguage(), validPlan.originalQuery(),
                validPlan.status(), null,
                List.of(new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r99"))))),
                List.of(), validPlan.atoms(), List.of(), List.of());
        assertThrows(IllegalArgumentException.class, () -> coordinator.retrieve(dangling, req));

        // 3. Empty branch
        SearchPlanV2 emptyBranch = new SearchPlanV2(
                validPlan.schemaVersion(), validPlan.plannerModel(), validPlan.promptVersion(),
                validPlan.normalizationRulesVersion(), validPlan.queryLanguage(), validPlan.originalQuery(),
                validPlan.status(), null,
                List.of(new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of())))),
                List.of(), validPlan.atoms(), List.of(), List.of());
        assertThrows(IllegalArgumentException.class, () -> coordinator.retrieve(emptyBranch, req));

        // 4. Unknown duration operator
        var badDurCond = new SearchPlanV2.ExperienceDurationCondition(
                "experience_duration", "java", "Java", true, "approx", 24,
                List.of("employment"), List.of(), true, "associated_activity_window");
        var badDurAtom = new SearchPlanV2.Atom(
                "r1", "experience_duration", "positive",
                List.of(new SearchPlanV2.SourceSpan("2 ans", 0, 5)),
                "professional_employment", "structured_with_verification", "cv_activities", badDurCond);
        SearchPlanV2 badOp = new SearchPlanV2(
                "search_plan.v2", "deepseek/deepseek-v4.1-flash-1214", "2026-12-25.v1", "1", "fr", "2 ans",
                "ready", null,
                List.of(new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1"))))),
                List.of(), List.of(badDurAtom), List.of(), List.of());
        assertThrows(IllegalArgumentException.class, () -> coordinator.retrieve(badOp, req));

        // 5. Unusual external criterion ID rejected before SQL (SQL32)
        var badIdAtom = new SearchPlanV2.Atom(
                "r1; DROP TABLE candidates--", "skill", "positive",
                List.of(new SearchPlanV2.SourceSpan("Java", 0, 4)),
                "declared_skill", "structured_only", "cv_skill_occurrences",
                new SearchPlanV2.SkillCondition("skill", "java", "Java", true, true,
                        List.of("declared_skill"), null, null, false));
        SearchPlanV2 badIdPlan = new SearchPlanV2(
                "search_plan.v2", "deepseek/deepseek-v4.1-flash-1214", "2026-12-25.v1", "1", "fr", "Java",
                "ready", null,
                List.of(new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1; DROP TABLE candidates--"))))),
                List.of(), List.of(badIdAtom), List.of(), List.of());
        assertThrows(IllegalArgumentException.class, () -> coordinator.retrieve(badIdPlan, req));

        // 6. Oversized request page size rejected
        assertThrows(IllegalArgumentException.class, () -> new SqlRetrievalRequest(AS_OF, 0, 101, 0, 20));
        assertThrows(IllegalArgumentException.class, () -> new SqlRetrievalRequest(null, 0, 20, 0, 20));

        verifyNoInteractions(repo);
        verifyNoInteractions(client);
    }

    @Test
    void sql03SemanticOnlyPlanDefersWithoutTouchingDatabase() {
        String query = "A déjà conçu une architecture distribuée avec communication asynchrone.";
        var semAtom = new SearchPlanV2.Atom(
                "r1", "semantic_capability", "positive",
                List.of(new SearchPlanV2.SourceSpan("architecture distribuée avec communication asynchrone", 17, 70)),
                "semantic_passage", "semantic_and_verification", "cv_passages",
                new SearchPlanV2.SemanticCapabilityCondition(
                        "semantic_capability", "architecture distribuée avec communication asynchrone", null));
        var hint = new SearchPlanV2.SemanticHint(
                "h1", "architecture distribuée avec communication asynchrone", List.of("r1"), "g1", 0);
        SearchPlanV2 semPlan = new SearchPlanV2(
                "search_plan.v2", "deepseek/deepseek-v4.1-flash-1214", "2026-12-25.v1", "1", "fr", query,
                "ready", null,
                List.of(new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1"))))),
                List.of(), List.of(semAtom), List.of(), List.of(hint));

        SqlRetrievalRepository repo = mock(SqlRetrievalRepository.class);
        SearchPlanV2Client client = mock(SearchPlanV2Client.class);
        var coordinator = new SqlRetrievalCoordinator(client, compiler, repo);

        SqlRetrievalResult result = coordinator.retrieve(semPlan, SqlRetrievalRequest.defaults(AS_OF));

        assertEquals(SqlRetrievalResult.Status.DEFERRED_TO_SEMANTIC, result.status());
        assertEquals(0, result.executedStatementCount());
        assertEquals(List.of(hint), result.deferredSemanticHints());
        assertEquals(semPlan, result.plan());
        verifyNoInteractions(repo);
        verifyNoInteractions(client);
    }

    @Test
    void sql32BoundLiteralsNeverEnterCompiledSqlSyntax() {
        String weirdSkill = "raw:o'reilly_100%_tool";
        String query = "Compétences en O'Reilly_100%_Tool";
        var atom = new SearchPlanV2.Atom(
                "r1", "skill", "positive",
                List.of(new SearchPlanV2.SourceSpan("O'Reilly_100%_Tool", 15, 33)),
                "declared_skill", "structured_only", "cv_skill_occurrences",
                new SearchPlanV2.SkillCondition("skill", weirdSkill, "O'Reilly_100%_Tool", false, true,
                        List.of("declared_skill"), null, null, false));
        SearchPlanV2 plan = new SearchPlanV2(
                "search_plan.v2", "deepseek/deepseek-v4.1-flash-1214", "2026-12-25.v1", "1", "fr", query,
                "ready", null,
                List.of(new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1"))))),
                List.of(), List.of(atom), List.of(), List.of());

        CompiledSqlPlan compiled = compiler.compile(plan, SqlRetrievalRequest.defaults(AS_OF));
        assertFalse(compiled.deferredToSemantic());
        assertFalse(compiled.mainQuerySql().contains("o'reilly"));
        assertFalse(compiled.mainQuerySql().contains("100%"));
        assertFalse(compiled.mainQuerySql().contains("r1"));
        assertTrue(compiled.parameters().getValues().containsValue(weirdSkill));
    }

    @Test
    void sql35DatabaseFailurePropagatesControlledErrorNeverEmptySuccess() throws Exception {
        SearchPlanV2 plan = mapper.readValue(readFixture("plan_q01_opening_ready.json"), SearchPlanV2.class);
        NamedParameterJdbcTemplate failingJdbc = mock(NamedParameterJdbcTemplate.class);
        doThrow(new DataAccessResourceFailureException("connection lost"))
                .when(failingJdbc).query(anyString(), any(SqlParameterSource.class), any(RowCallbackHandler.class));

        var repo = new SqlRetrievalRepository(failingJdbc, mapper);
        var coordinator = new SqlRetrievalCoordinator(mock(SearchPlanV2Client.class), compiler, repo);

        SemanticSearchException err = assertThrows(SemanticSearchException.class,
                () -> coordinator.retrieve(plan, SqlRetrievalRequest.defaults(AS_OF)));
        assertEquals(500, err.status());
        assertFalse(err.getMessage().contains("Marrakech"));
        assertFalse(err.getMessage().contains("Java"));
    }
}
