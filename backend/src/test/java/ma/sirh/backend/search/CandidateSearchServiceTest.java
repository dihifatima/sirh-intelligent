package ma.sirh.backend.search;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class CandidateSearchServiceTest {
    static Object row(RowMapper<?> mapper, Map<String, String> values) throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString(anyString())).thenAnswer(c -> values.get(c.<String>getArgument(0)));
        return mapper.mapRow(rs, 0);
    }

    NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class, call -> {
        String method = call.getMethod().getName();
        if (method.equals("queryForObject")) return 1L;
        if (method.equals("queryForList")) return List.of("architecte cloud");
        if (!method.equals("query")) return RETURNS_DEFAULTS.answer(call);
        String sql = call.getArgument(0);
        RowMapper<?> mapper = call.getArgument(2);
        var rows = new ArrayList<Object>();
        if (sql.startsWith("SELECT canonical_key")) {
            rows.add(row(mapper, Map.of("canonical_key", "java", "display_name", "Java")));
        } else if (sql.startsWith("SELECT position_text")) {
            rows.add(row(mapper, Map.of("position_text", "Stagiaire", "organization_or_project_name", "Norsys")));
        } else {
            rows.add(row(mapper, Map.of("full_name", "A", "city", "Fès")));
        }
        return rows;
    });
    CandidateSearchService service = new CandidateSearchService(jdbc);

    @Test void rechercheAvecExplications() {
        var page = service.search(new CandidateSearchRequest(
                "java stagiaire \"norsys\" cloud 100%_!", List.of("Java"), "Fès", 0, 10));
        assertThat(page.totalPages()).isEqualTo(1);
        var result = page.content().getFirst();
        assertThat(result.matchingSkills()).containsExactly("Java");
        assertThat(result.explanations()).hasSize(5);
    }

    @Test void valeursParDefaut() {
        var page = service.search(new CandidateSearchRequest(null, null, null, null, null));
        assertThat(page.size()).isEqualTo(20);
        assertThat(page.content().getFirst().explanations()).isEmpty();
    }

    @Test void criteresInvalides() {
        var tooMany = IntStream.range(0, 31).mapToObj(i -> "s" + i).toList();
        for (var request : new CandidateSearchRequest[] {
                new CandidateSearchRequest("q", null, null, -1, 10),
                new CandidateSearchRequest("q", null, null, 0, 0),
                new CandidateSearchRequest("q", null, null, 0, 101),
                new CandidateSearchRequest("x".repeat(201), null, null, null, null),
                new CandidateSearchRequest("q", null, "x".repeat(101), null, null),
                new CandidateSearchRequest("q", Collections.singletonList(null), null, null, null),
                new CandidateSearchRequest("q", List.of(" "), null, null, null),
                new CandidateSearchRequest("q", List.of("x".repeat(101)), null, null, null),
                new CandidateSearchRequest("q", tooMany, null, null, null)}) {
            assertThatIllegalArgumentException().isThrownBy(() -> service.search(request));
        }
    }
}
