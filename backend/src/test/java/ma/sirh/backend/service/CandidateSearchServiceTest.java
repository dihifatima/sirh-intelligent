package ma.sirh.backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;
import ma.sirh.backend.dto.CandidateSearchPage;
import ma.sirh.backend.dto.CandidateSearchRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

@SuppressWarnings({"unchecked", "rawtypes"})
class CandidateSearchServiceTest {

    private final NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
    private final CandidateSearchService service = new CandidateSearchService(jdbc);

    private ResultSet candidateRow(long id, String name, String city) throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getLong("id")).thenReturn(id);
        when(rs.getString("full_name")).thenReturn(name);
        when(rs.getString("city")).thenReturn(city);
        return rs;
    }

    private ResultSet eventRow(String title, String description) throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString("title")).thenReturn(title);
        when(rs.getString("description")).thenReturn(description);
        return rs;
    }

    private void stubCandidates(long total, ResultSet... rows) {
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), eq(Long.class))).thenReturn(total);
        when(jdbc.query(anyString(), any(SqlParameterSource.class), any(RowMapper.class))).thenAnswer(invocation -> {
            RowMapper<?> mapper = invocation.getArgument(2);
            List<Object> result = new ArrayList<>();
            for (int i = 0; i < rows.length; i++) result.add(mapper.mapRow(rows[i], i));
            return result;
        });
    }

    private void stubExplanation(List<String> skills, ResultSet... events) {
        when(jdbc.queryForList(anyString(), anyMap(), eq(String.class))).thenReturn(skills);
        when(jdbc.query(anyString(), anyMap(), any(RowMapper.class))).thenAnswer(invocation -> {
            RowMapper<?> mapper = invocation.getArgument(2);
            List<Object> result = new ArrayList<>();
            for (int i = 0; i < events.length; i++) result.add(mapper.mapRow(events[i], i));
            return result;
        });
    }

    private static CandidateSearchRequest request(String query, List<String> skills, String city, Integer page, Integer size) {
        return new CandidateSearchRequest(query, skills, city, page, size);
    }

    @ParameterizedTest
    @CsvSource({"-1,20", "0,0", "0,101"})
    void search_rejectsInvalidPagination(int page, int size) {
        assertThatThrownBy(() -> service.search(request(null, null, null, page, size)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Pagination invalide");
    }

    @Test
    void search_rejectsTooLongCriteria() {
        assertThatThrownBy(() -> service.search(request("x".repeat(201), null, null, null, null)))
                .hasMessage("Critère trop long");
        assertThatThrownBy(() -> service.search(request(null, null, "x".repeat(101), null, null)))
                .hasMessage("Critère trop long");
    }

    @Test
    void search_rejectsInvalidRequiredSkills() {
        assertThatThrownBy(() -> service.search(request(null, Arrays.asList("Java", null), null, null, null)))
                .hasMessage("Compétence obligatoire invalide");
        assertThatThrownBy(() -> service.search(request(null, List.of(" "), null, null, null)))
                .hasMessage("Compétence obligatoire invalide");
        assertThatThrownBy(() -> service.search(request(null, List.of("x".repeat(101)), null, null, null)))
                .hasMessage("Compétence obligatoire invalide");

        List<String> tooMany = IntStream.range(0, 31).mapToObj(i -> "skill" + i).toList();
        assertThatThrownBy(() -> service.search(request(null, tooMany, null, null, null)))
                .hasMessage("Trop de compétences obligatoires");
    }

    @Test
    void search_withoutCriteria_usesDefaultsAndNoFilter() {
        stubCandidates(0);

        CandidateSearchPage page = service.search(request(null, null, null, null, null));

        assertThat(page.page()).isZero();
        assertThat(page.size()).isEqualTo(20);
        assertThat(page.totalElements()).isZero();
        assertThat(page.totalPages()).isZero();
        assertThat(page.content()).isEmpty();

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForObject(sql.capture(), any(SqlParameterSource.class), eq(Long.class));
        assertThat(sql.getValue()).isEqualTo("SELECT count(*) FROM candidates c WHERE 1=1");
    }

    @Test
    void search_buildsFilteredQuery_andEscapesTerms() {
        stubCandidates(25);

        CandidateSearchPage page = service.search(
                request("\"machine learning\" Java 50%_!", List.of("Java", " Spring "), " Marrakech ", 1, 10));

        assertThat(page.page()).isEqualTo(1);
        assertThat(page.size()).isEqualTo(10);
        assertThat(page.totalElements()).isEqualTo(25);
        assertThat(page.totalPages()).isEqualTo(3);

        ArgumentCaptor<String> countSql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<SqlParameterSource> source = ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbc).queryForObject(countSql.capture(), source.capture(), eq(Long.class));
        assertThat(countSql.getValue()).contains("lower(c.city) = :city", "lower(rs.name) = :skill0",
                "lower(rs.name) = :skill1", ":term0", ":term2", "ESCAPE '!'");

        MapSqlParameterSource params = (MapSqlParameterSource) source.getValue();
        assertThat(params.getValue("city")).isEqualTo("marrakech");
        assertThat(params.getValue("skill0")).isEqualTo("java");
        assertThat(params.getValue("skill1")).isEqualTo("spring");
        assertThat(params.getValue("term0")).isEqualTo("%machine learning%");
        assertThat(params.getValue("term1")).isEqualTo("%java%");
        assertThat(params.getValue("term2")).isEqualTo("%50!%!_!!%");
        assertThat(params.getValue("limit")).isEqualTo(10);
        assertThat(params.getValue("offset")).isEqualTo(10L);

        ArgumentCaptor<String> selectSql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(selectSql.capture(), any(SqlParameterSource.class), any(RowMapper.class));
        assertThat(selectSql.getValue()).contains("ORDER BY c.id LIMIT :limit OFFSET :offset");
    }

    @Test
    void search_explainsMatches() throws Exception {
        stubCandidates(1, candidateRow(1L, "Salma El Amrani", "Marrakech"));
        stubExplanation(List.of("Java", "Spring", "Docker"),
                eventRow("Développeur Backend", null),
                eventRow(null, "Méthode Agile"));

        CandidateSearchPage page = service.search(
                request("spring backend agile rust", List.of("Java"), null, null, null));

        assertThat(page.content()).hasSize(1);
        var result = page.content().get(0);
        assertThat(result.id()).isEqualTo(1L);
        assertThat(result.name()).isEqualTo("Salma El Amrani");
        assertThat(result.city()).isEqualTo("Marrakech");
        assertThat(result.matchingSkills()).containsExactly("Java", "Spring");
        assertThat(result.explanations()).containsExactly(
                "Compétences obligatoires présentes : Java",
                "« spring » présent dans les compétences",
                "« backend » présent dans un titre de parcours",
                "« agile » présent dans une description de parcours");
    }

    @Test
    void search_requiredSkillsOnly_doesNotLoadEvents() throws Exception {
        stubCandidates(1, candidateRow(1L, "Salma El Amrani", "Marrakech"));
        stubExplanation(List.of("Java", "Docker"));

        CandidateSearchPage page = service.search(request(null, List.of("java"), null, null, null));

        assertThat(page.content().get(0).matchingSkills()).containsExactly("Java");
        assertThat(page.content().get(0).explanations())
                .containsExactly("Compétences obligatoires présentes : Java");
        verify(jdbc, never()).query(anyString(), anyMap(), any(RowMapper.class));
    }
}