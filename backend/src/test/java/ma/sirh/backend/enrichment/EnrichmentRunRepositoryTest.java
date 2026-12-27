package ma.sirh.backend.enrichment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class EnrichmentRunRepositoryTest {
    @Test void ecritures() {
        var jdbc = mock(JdbcTemplate.class, invocation ->
                invocation.getMethod().getName().equals("queryForObject")
                        ? (invocation.getArgument(1) == Integer.class ? (Object) 2 : (Object) 7L)
                        : RETURNS_DEFAULTS.answer(invocation));
        var repo = new EnrichmentRunRepository(jdbc);
        assertThat(repo.countToday()).isEqualTo(2);
        assertThat(repo.createQueued("q", "", 1, "u")).isEqualTo(7);
        assertThat(repo.createQueued("q", "Fès", 1, "u")).isEqualTo(7);
        assertThat(repo.createReplay("a", "q", null, 0, "u")).isEqualTo(7);
        repo.markRunning(1);
        repo.recordApifyRunId(1, "a");
        repo.recordDataset(1, 2, BigDecimal.ONE);
        repo.complete(1, "SUCCEEDED", 1, 1, 0, 0, BigDecimal.ONE, null, 1, 0, 0, 0, 0);
        repo.markFailed(1, "ko");
        assertThat(mockingDetails(jdbc).getInvocations().stream()
                .filter(i -> i.getMethod().getName().equals("update"))).hasSize(5);
    }

    @Test @SuppressWarnings("unchecked")
    void lectures() {
        var jdbc = mock(JdbcTemplate.class, invocation -> {
            if (!invocation.getMethod().getName().equals("query")) return RETURNS_DEFAULTS.answer(invocation);
            RowMapper<EnrichmentRunResponse> mapper = invocation.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            when(rs.getLong("id")).thenReturn(4L);
            return List.of(mapper.mapRow(rs, 0));
        });
        var repo = new EnrichmentRunRepository(jdbc);
        assertThat(repo.recent()).hasSize(1);
        assertThat(repo.get(4).id()).isEqualTo(4);
        assertThat(new EnrichmentRunRepository(mock(JdbcTemplate.class)).get(1)).isNull();
    }
}
