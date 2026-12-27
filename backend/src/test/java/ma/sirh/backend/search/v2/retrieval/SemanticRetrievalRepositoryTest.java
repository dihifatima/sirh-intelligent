package ma.sirh.backend.search.v2.retrieval;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import ma.sirh.backend.search.SemanticSearchException;
import ma.sirh.backend.search.v2.planning.SearchPlanV2;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

class SemanticRetrievalRepositoryTest {
    NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
    SemanticRetrievalRepository repo = new SemanticRetrievalRepository(jdbc, new SqlPlanCompiler());
    LocalDate day = LocalDate.of(2026, 1, 1);

    static double[] vector() {
        double[] v = new double[4096];
        v[0] = 1;
        return v;
    }

    SemanticRetrievalRepository.CompiledSemanticSql compile(SearchPlanV2 plan) {
        return repo.compileSemanticQuery(plan, day, plan.semanticHints(), Map.of("h1", vector()), 10, null);
    }

    @Test void compileAvecEtSansCriteresStructures() {
        assertThat(compile(Plans.ready()).sql()).contains("rb_0_0_st", "hint_vectors");
        assertThat(compile(Plans.semanticOnly()).sql()).contains("eligible_cands");
        assertThat(SemanticRetrievalRepository.formatPgVector(vector())).startsWith("[1.0,");
    }

    @Test void entreesInvalides() {
        var plan = Plans.ready();
        for (List<SearchPlanV2.SemanticHint> hints : java.util.Arrays.asList(null, List.<SearchPlanV2.SemanticHint>of())) {
            assertThatIllegalArgumentException().isThrownBy(
                    () -> repo.compileSemanticQuery(plan, day, hints, Map.of(), 10, null));
        }
        assertThatIllegalArgumentException().isThrownBy(
                () -> repo.compileSemanticQuery(plan, day, plan.semanticHints(), Map.of(), 10, null));
        var inconnu = new SearchPlanV2.SemanticHint("h1", "t", List.of("r1"), "g9", 0);
        assertThatIllegalArgumentException().isThrownBy(
                () -> repo.compileSemanticQuery(plan, day, List.of(inconnu), Map.of("h1", vector()), 10, null));
    }

    @Test void execute() {
        var compiled = compile(Plans.ready());
        doAnswer(call -> {
            RowCallbackHandler handler = call.getArgument(2);
            for (Object id : new Object[] {5L, null}) {
                ResultSet rs = mock(ResultSet.class);
                when(rs.getObject("candidate_id")).thenReturn(id);
                when(rs.getLong("eligible_total")).thenReturn(3L);
                when(rs.getLong("sem_total")).thenReturn(2L);
                when(rs.getLong("indexed_eligible_total")).thenReturn(1L);
                handler.processRow(rs);
            }
            return null;
        }).when(jdbc).query(anyString(), any(SqlParameterSource.class), any(RowCallbackHandler.class));
        var result = repo.execute(compiled, 1);
        assertThat(result.hits()).hasSize(1);
        assertThat(result.truncated()).isTrue();
        assertThat(result.candidatesWithoutCompatiblePassages()).isEqualTo(2);
        assertThat(repo.explainAnalyze(compiled)).isEmpty();
    }

    @Test void erreurSql() {
        doThrow(new DataRetrievalFailureException("ko")).when(jdbc)
                .query(anyString(), any(SqlParameterSource.class), any(RowCallbackHandler.class));
        assertThatThrownBy(() -> repo.execute(compile(Plans.ready()), 1)).isInstanceOf(SemanticSearchException.class);
    }
}
