package ma.sirh.backend.ingestion;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;

class CvFactPersistenceServiceTest {
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    CvFactPersistenceService service = new CvFactPersistenceService(jdbc, V2Fixtures.MAPPER);

    void persist(com.fasterxml.jackson.databind.JsonNode profile) {
        service.persistIfV2(1, profile, Set.of(1));
    }

    @Test void documentCompletPersiste() {
        persist(V2Fixtures.profile());
        verify(jdbc, atLeast(5)).batchUpdate(anyString(), anyList());
        verify(jdbc).batchUpdate(contains("cv_activities"), anyList(), any(int[].class));
    }

    @Test void sansExtractionRienNEstEcrit() {
        persist(V2Fixtures.json("{}"));
        persist(V2Fixtures.json("{'extraction_v2':null}"));
        verifyNoInteractions(jdbc);
        assertThatIllegalArgumentException().isThrownBy(() -> persist(V2Fixtures.json("{'extraction_v2':1}")));
    }

    @Test void listesVidesEtValeursFacultatives() {
        var profile = V2Fixtures.profile();
        var normalized = (com.fasterxml.jackson.databind.node.ObjectNode) profile.at("/extraction_v2/normalized");
        for (String key : List.of("titles", "experiences", "projects", "skills", "languages", "education",
                "certifications", "issues")) {
            normalized.putArray(key);
        }
        normalized.putNull("residence");
        persist(profile);
        verify(jdbc, never()).batchUpdate(anyString(), anyList());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {
        "/schema_version|'v0'", "/model|' '", "/draft|1", "/normalized|1",
        "/normalized/version|'2'", "/normalized/rules_version|'2'", "/normalized/issues|1",
        "/normalized/issues/0|1", "/normalized/issues/0/code|1",
        "/normalized/residence|1", "/normalized/residence/country_ref|null", "/normalized/residence/city_ref|null",
        "/normalized/residence/city_ref|{'json_pointer':'c','block_id':1}",
        "/normalized/residence/city_ref|{'json_pointer':'/c','block_id':'1'}",
        "/normalized/residence/city_ref|{'json_pointer':'/c','block_id':2}",
        "/normalized/residence/city_ref|{'json_pointer':'/zz','block_id':1}",
        "/normalized/residence/city_ref|{'json_pointer':'/c/text','block_id':1}",
        "/normalized/residence/city_ref|{'json_pointer':'/c/text/x','block_id':1}",
        "/draft/c|[]", "/draft/c/block_id|2",
        "/normalized/titles|DUP", "/normalized/titles/0|1", "/normalized/titles/0/derived_signals|DUP",
        "/normalized/titles/0/derived_signals/0|1",
        "/normalized/titles/0/derived_signals/0/assertion_level|'fact'",
        "/normalized/titles/0/derived_signals/0/supporting_refs|[]",
        "/normalized/experiences|DUP", "/normalized/experiences/0|1",
        "/normalized/experiences/0/section_index|-1", "/normalized/experiences/0/relationship|'x'",
        "/normalized/experiences/0/contract_type|'x'", "/normalized/experiences/0/skill_refs|1",
        "/normalized/experiences/0/date_range|null", "/normalized/experiences/0/date_range/status|'x'",
        "/normalized/experiences/0/date_range/start|1", "/normalized/experiences/0/date_range/issue_codes|[1]",
        "/normalized/experiences/0/date_range/start/state|'ongoing'",
        "/normalized/experiences/0/date_range/start/value|null",
        "/normalized/experiences/0/date_range/start/value|'24'",
        "/normalized/experiences/0/date_range/start/precision|'week'",
        "/normalized/experiences/0/date_range/start/precision|'month'",
        "/normalized/experiences/0/date_range/start/precision|'day'",
        "/normalized/experiences/0/date_range/end/value|'2025'",
        "/normalized/projects|DUP", "/normalized/projects/0|1", "/normalized/projects/0/category|'x'",
        "/normalized/skills|DUP", "/normalized/skills/0|1", "/normalized/skills/0/declared|'oui'",
        "/normalized/skills/0/contexts|['x']", "/normalized/skills/0/occurrences|[]",
        "/normalized/skills/0/occurrences|DUP", "/normalized/skills/0/occurrences/0|1",
        "/normalized/skills/0/occurrences/0/context|'declared_skill'",
        "/normalized/skills/0/occurrences/0/context|'employment'",
        "/normalized/skills/0/occurrences/0/activity_id|null",
        "/normalized/skills/0/occurrences/0/activity_id|'zz'",
        "/normalized/skills/0/occurrences/0/claim_flag|'x'",
        "/normalized/languages/0|1", "/normalized/languages/0/occurrences|[]",
        "/normalized/languages/0/occurrences|DUP", "/normalized/languages/0/occurrences/0|1",
        "/normalized/languages/0/occurrences/0/cefr_level|'Z9'",
        "/normalized/education|DUP", "/normalized/education/0|1",
        "/normalized/certifications|DUP", "/normalized/certifications/0|1",
        "/normalized/certifications/0/label|''"
    })
    void documentInvalide(String pointer, String value) {
        assertThatIllegalArgumentException().isThrownBy(() -> persist(V2Fixtures.mutate(pointer, value)));
    }

    @Test void residenceSansLocationApprouvee() {
        var profile = V2Fixtures.profile();
        profile.remove("location");
        assertThatIllegalArgumentException().isThrownBy(() -> persist(profile));
    }

    @Test void datesMoisEtJour() {
        for (String[] date : new String[][] {{"month", "2024-02"}, {"day", "2024-02-03"}}) {
            var profile = V2Fixtures.profile();
            var start = (com.fasterxml.jackson.databind.node.ObjectNode)
                    profile.at("/extraction_v2/normalized/experiences/0/date_range/start");
            start.put("precision", date[0]).put("value", date[1]);
            assertThatCode(() -> persist(profile)).doesNotThrowAnyException();
        }
    }
}
