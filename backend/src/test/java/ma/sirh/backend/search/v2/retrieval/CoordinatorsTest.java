package ma.sirh.backend.search.v2.retrieval;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import ma.sirh.backend.search.v2.planning.SearchPlanV2Client;
import org.junit.jupiter.api.Test;

class CoordinatorsTest {
    SearchPlanV2Client planner = mock(SearchPlanV2Client.class);
    LocalDate day = LocalDate.of(2026, 1, 1);
    SqlRetrievalRequest sqlRequest = SqlRetrievalRequest.defaults(day);
    HybridRetrievalRequest request = HybridRetrievalRequest.defaults(day);

    @Test void coordinateurSql() {
        var repo = mock(SqlRetrievalRepository.class);
        var coordinator = new SqlRetrievalCoordinator(planner, new SqlPlanCompiler(), repo);
        assertThat(coordinator.retrieve(Plans.clarification(), sqlRequest).status())
                .isEqualTo(SqlRetrievalResult.Status.CLARIFICATION_REQUIRED);
        assertThat(coordinator.retrieve(Plans.semanticOnly(), sqlRequest).status())
                .isEqualTo(SqlRetrievalResult.Status.DEFERRED_TO_SEMANTIC);
        when(planner.prepareSearchV2("java")).thenReturn(Plans.ready());
        coordinator.planAndRetrieve("java", sqlRequest);
        verify(repo).execute(any(), eq(sqlRequest));
        assertThatIllegalArgumentException().isThrownBy(() -> coordinator.retrieve(null, sqlRequest));
        assertThatIllegalArgumentException().isThrownBy(() -> coordinator.retrieve(Plans.ready(), null));
        assertThatIllegalArgumentException().isThrownBy(() -> coordinator.planAndRetrieve("q", null));
    }

    @Test void coordinateurHybride() {
        var embeddings = mock(QueryEmbeddingProvider.class);
        var executor = mock(HybridDbExecutor.class);
        var coordinator = new HybridRetrievalCoordinator(planner, embeddings, new SqlPlanCompiler(), executor);
        assertThat(coordinator.retrieve(Plans.clarification(), request).status())
                .isEqualTo(HybridRetrievalResult.Status.CLARIFICATION_REQUIRED);
        var sansIndice = Plans.with(p -> p.putArray("semantic_hints"));
        var semantiqueSansIndice = Plans.semanticOnly();
        var vide = new ma.sirh.backend.search.v2.planning.SearchPlanV2("search_plan.v2", "m", "1", "1", "fr", "java",
                "ready", null, semantiqueSansIndice.requiredGroups(), semantiqueSansIndice.preferenceGroups(),
                semantiqueSansIndice.atoms(), List.of(), List.of());
        assertThat(coordinator.retrieve(vide, request).status())
                .isEqualTo(HybridRetrievalResult.Status.INCOMPLETE_UNAVAILABLE);

        var result = mock(HybridRetrievalResult.class);
        when(executor.executeSnapshot(any(), any(), anyList(), anyMap(), anyInt(), anyInt())).thenReturn(result);
        coordinator.retrieve(sansIndice, request);
        when(embeddings.embedHints(anyList()))
                .thenReturn(new QueryEmbeddingProvider.BatchResult(Map.of("h1", new double[4096]), 1));
        when(planner.prepareSearchV2("java")).thenReturn(Plans.ready());
        when(planner.prepareSearchV2("java", List.of(), true)).thenReturn(Plans.ready());
        assertThat(coordinator.planAndRetrieve("java", request)).isSameAs(result);
        assertThat(coordinator.planAndRetrieve("java", List.of(), true, request)).isSameAs(result);
        double[] vector = new double[4096];
        vector[0] = 2;
        assertThat(coordinator.retrieveWithVectors(Plans.ready(), request, Map.of("h1", vector))).isSameAs(result);
        assertThatIllegalArgumentException().isThrownBy(
                () -> coordinator.retrieveWithVectors(Plans.ready(), request, Map.of()));
        assertThatIllegalArgumentException().isThrownBy(
                () -> coordinator.retrieveWithVectors(Plans.ready(), request, null));
        assertThatIllegalArgumentException().isThrownBy(() -> coordinator.retrieve(null, request));
        assertThatIllegalArgumentException().isThrownBy(() -> coordinator.retrieve(Plans.ready(), null));
        assertThatIllegalArgumentException().isThrownBy(() -> coordinator.planAndRetrieve("q", null));
    }

    static SqlRetrievalResult.CandidateRetrievalEntry entry(long id) {
        return new SqlRetrievalResult.CandidateRetrievalEntry(id, 1, 1, 0, 0, EvidenceState.SUPPORTED, List.of(),
                List.of(), List.of(), List.of(), List.of(SqlReasonCode.CONFLICT));
    }

    @Test void executeurHybride() {
        var compiler = mock(SqlPlanCompiler.class);
        var sql = mock(SqlRetrievalRepository.class);
        var semantic = mock(SemanticRetrievalRepository.class);
        var executor = new HybridDbExecutor(compiler, sql, semantic);
        var plan = Plans.ready();
        when(compiler.hasStructuredMandatoryAtom(plan)).thenReturn(true);
        var sqlResult = new SqlRetrievalResult("v", day, SqlRetrievalResult.Status.EXECUTED, plan, null,
                new SqlRetrievalResult.BucketPage(List.of(entry(1)), 0, 20, 500, 25, true, 1),
                SqlRetrievalResult.BucketPage.empty(0, 20), List.of(), 1);
        when(sql.execute(any(), any())).thenReturn(sqlResult);
        var hit = new HybridRetrievalResult.SemanticPassageHit(2, 1, 0.9, "h1", "g1", 0, List.of("r1"), 1, 0, "s", "[]");
        when(semantic.execute(any(), anyInt()))
                .thenReturn(new SemanticRetrievalRepository.SemanticQueryResult(List.of(hit), 1, 0, false, 1));
        when(sql.fetchEvidenceBatch(any())).thenReturn(Map.of(2L, entry(2)));
        var vectors = Map.of("h1", new double[4096]);

        var hybrid = executor.executeSnapshot(plan, request, plan.semanticHints(), vectors, 1, 1);
        assertThat(hybrid.sourceMode()).isEqualTo(HybridRetrievalResult.SourceMode.HYBRID);
        assertThat(hybrid.allFusedItems()).hasSize(2);
        assertThat(hybrid.coverage().sqlTruncated()).isTrue();

        var sqlOnly = executor.executeSnapshot(plan, request, List.of(), Map.of(), 0, 0);
        assertThat(sqlOnly.sourceMode()).isEqualTo(HybridRetrievalResult.SourceMode.SQL_ONLY);

        when(compiler.hasStructuredMandatoryAtom(plan)).thenReturn(false);
        var semanticOnly = executor.executeSnapshot(plan, request, plan.semanticHints(), vectors, 0, 1);
        assertThat(semanticOnly.sourceMode()).isEqualTo(HybridRetrievalResult.SourceMode.SEMANTIC_ONLY);
        assertThat(semanticOnly.allFusedItems().getFirst().reasonCodes()).contains(SqlReasonCode.SEMANTIC_ONLY);
    }
}
