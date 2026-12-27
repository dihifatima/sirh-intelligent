package ma.sirh.backend.search.v2.retrieval;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.List;
import ma.sirh.backend.search.SemanticSearchException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

class SqlRepositoryTest {
    NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
    SqlRetrievalRepository repo = new SqlRetrievalRepository(jdbc, new ObjectMapper());
    SqlRetrievalRequest request = SqlRetrievalRequest.defaults(LocalDate.of(2026, 1, 1));
    CompiledSqlPlan compiled = new SqlPlanCompiler().compile(Plans.ready(), request);

    static ResultSet row(String state, String bucket, Long id, String json) {
        return mock(ResultSet.class, call -> switch (call.getMethod().getName()) {
            case "getString" -> {
                String column = call.getArgument(0);
                if (column.equals("bucket")) yield bucket;
                if (column.endsWith("_st")) yield state;
                if (column.endsWith("_rc")) yield state.equals("S") ? null : "MISSING_FACTS";
                yield json;
            }
            case "getInt" -> 1;
            case "getLong" -> 2L;
            case "getObject" -> id;
            default -> null;
        });
    }

    void rows(ResultSet... rows) {
        doAnswer(call -> {
            RowCallbackHandler handler = call.getArgument(2);
            for (ResultSet rs : rows) handler.processRow(rs);
            return null;
        }).when(jdbc).query(anyString(), any(SqlParameterSource.class), any(RowCallbackHandler.class));
    }

    @Test void separeHitsEtNonResolus() {
        rows(row("S", "HIT", 2L, "[\"a\"]"), row("U", "UNRESOLVED", 3L, "[]"), row("U", "HIT", 4L, "{"),
                row("S", "HIT", null, null));
        var result = repo.execute(compiled, request);
        assertThat(result.sqlHits().items()).hasSize(2);
        assertThat(result.unresolvedOnly().items()).hasSize(1);
        assertThat(result.sqlHits().totalElements()).isEqualTo(2);
    }

    @Test void preuvesParLot() {
        rows(row("S", "SEMANTIC_ONLY", 2L, null));
        assertThat(repo.fetchEvidenceBatch(compiled)).containsKey(2L);
    }

    @Test void erreursSql() {
        doThrow(new DataRetrievalFailureException("ko")).when(jdbc)
                .query(anyString(), any(SqlParameterSource.class), any(RowCallbackHandler.class));
        assertThatThrownBy(() -> repo.execute(compiled, request)).isInstanceOf(SemanticSearchException.class);
        assertThatThrownBy(() -> repo.fetchEvidenceBatch(compiled)).isInstanceOf(SemanticSearchException.class);
    }

    @Test void explain() {
        assertThat(repo.explainAnalyze(compiled)).isEqualTo(List.of());
    }
}
