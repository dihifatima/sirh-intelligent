package ma.sirh.backend.candidate;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class CandidateQueryServiceTest {
    CandidateRepository repository = mock(CandidateRepository.class);
    List<Map<String, Object>> activities = new ArrayList<>();
    List<Map<String, Object>> education = new ArrayList<>();

    static ResultSet row(Map<String, Object> values) throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString(anyString())).thenAnswer(c -> values.get(c.<String>getArgument(0)));
        return rs;
    }

    static Map<String, Object> map(String... pairs) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < pairs.length; i += 2) m.put(pairs[i], pairs[i + 1]);
        return m;
    }

    /** Exécute les RowMapper réels sur les lignes correspondant à la table interrogée. */
    JdbcTemplate jdbc(String... storedJson) {
        return mock(JdbcTemplate.class, invocation -> {
            if (!invocation.getMethod().getName().equals("query")) {
                return RETURNS_DEFAULTS.answer(invocation);
            }
            String sql = invocation.getArgument(0);
            RowMapper<?> mapper = invocation.getArgument(1);
            List<Map<String, Object>> rows =
                    sql.contains("FROM cv_activities\n") || sql.contains("SELECT activity_kind") ? activities
                    : sql.contains("FROM cv_education") ? education
                    : sql.contains("FROM cv_analyses") ? Arrays.stream(storedJson).map(json -> map("profile", json, "blocks", "[]")).toList() : List.of(map());
            List<Object> result = new ArrayList<>();
            for (var values : rows) result.add(mapper.mapRow(row(values), 0));
            return result;
        });
    }

    CandidateProfile profile(String... storedJson) {
        JdbcTemplate jdbc = jdbc(storedJson);
        var candidate = new Candidate();
        candidate.id = 1L;
        candidate.fullName = "Test";
        when(repository.findById(1L)).thenReturn(Optional.of(candidate));
        return new CandidateQueryService(repository, jdbc, new ObjectMapper()).get(1);
    }

    @Test void candidatAbsent() {
        assertThat(new CandidateQueryService(repository, jdbc(), new ObjectMapper()).get(9)).isNull();
    }

    @Test void evenementsTriesEtTitres() {
        activities.add(map("activity_kind", "project", "organization_or_project_name", "App"));
        activities.add(map("relationship", "internship", "position_text", "Stagiaire", "start_value", "2025"));
        activities.add(map("activity_kind", "job", "position_text", " ", "start_value", "2020"));
        education.add(map("qualification_label", "Master"));
        education.add(map("institution_text", "EMSI"));
        education.add(map());
        var profile = profile();
        assertThat(profile.name()).isEqualTo("Test");
        assertThat(profile.analysis()).isNull();
        assertThat(profile.events()).extracting(CandidateProfile.Event::title)
                .startsWith("job", "Stagiaire")
                .contains("App", "Master", "EMSI", "Formation");
        assertThat(profile.events()).extracting(CandidateProfile.Event::type).contains(
                CandidateProfile.EventType.PROJECT, CandidateProfile.EventType.INTERNSHIP,
                CandidateProfile.EventType.EXPERIENCE, CandidateProfile.EventType.EDUCATION,
                CandidateProfile.EventType.CERTIFICATION);
    }

    @Test void analyse() {
        assertThat(profile("{\"extraction_v2\":{\"a\":1}}").analysis().has("a")).isTrue();
        assertThat(profile("{\"b\":2}").analysis().has("b")).isTrue();
        assertThatIllegalStateException().isThrownBy(() -> profile("{"));
    }

    @Test @SuppressWarnings("unchecked")
    void listePaginee() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(21L, (Long) null);
        when(jdbc.query(anyString(), any(RowMapper.class), any(), any())).thenAnswer(c -> {
            RowMapper<CandidateSummary> mapper = c.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            when(rs.getLong("id")).thenReturn(1L);
            return List.of(mapper.mapRow(rs, 0));
        });
        var service = new CandidateQueryService(repository, jdbc, new ObjectMapper());
        var page = service.list(1, 10);
        assertThat(page.totalPages()).isEqualTo(3);
        assertThat(page.content()).hasSize(1);
        assertThat(service.list(0, 10).totalPages()).isZero();
    }
}
