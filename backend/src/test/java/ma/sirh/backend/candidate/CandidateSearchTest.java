package ma.sirh.backend.candidate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@org.springframework.test.context.ContextConfiguration(initializers = ma.sirh.backend.testing.QaDatabaseGuard.class)
@SpringBootTest(properties = {
    "spring.autoconfigure.exclude=",
    "spring.config.import=",
    "spring.datasource.url=${CANDIDATE_TEST_DATABASE_URL}",
    "spring.datasource.username=${CANDIDATE_TEST_DATABASE_USER:sirh}",
    "spring.datasource.password=${CANDIDATE_TEST_DATABASE_PASSWORD}",
    "spring.jpa.hibernate.ddl-auto=validate",
    "ai.service.url=http://127.0.0.1:1",
    "apify.token=",
    "security.conseiller.username=",
    "security.conseiller.password="
})
@AutoConfigureMockMvc
@Transactional
@org.springframework.security.test.context.support.WithMockUser(authorities = "SCOPE_conseiller")
class CandidateSearchTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    private long candidate(String name, String city) {
        long id = jdbc.queryForObject(
                "INSERT INTO candidates(job_id, full_name, city) VALUES (?, ?, ?) RETURNING id",
                Long.class,
                UUID.randomUUID(),
                name,
                city);
        jdbc.update(
                """
                INSERT INTO cv_analyses(candidate_id, profile, blocks, embedding_model, embedding_dimensions)
                VALUES (?, '{}'::jsonb, '[]'::jsonb, 'qwen/qwen3-embedding-8b', 4096)
                """,
                id);
        jdbc.update(
                """
                INSERT INTO cv_fact_sets(
                    candidate_id, schema_version, extraction_model,
                    normalization_version, rules_version, projection_version, source_fingerprint
                ) VALUES (?, 'cv_v2.1', 'deepseek/deepseek-v4.1-flash-1214', '1', '1', '1', ?)
                """,
                id,
                "a".repeat(64));
        return id;
    }

    private void skill(long id, String name) {
        String key = name.trim().toLowerCase(Locale.ROOT).replace(" ", "_");
        jdbc.update(
                """
                INSERT INTO cv_skill_facts(candidate_id, canonical_key, display_name, known_alias, declared, needs_review, contexts)
                VALUES (?, ?, ?, true, true, false, '["declared_skill"]'::jsonb)
                """,
                id,
                key,
                name);
    }

    private void activity(long id, String activityId, String positionText, String orgOrProject) {
        jdbc.update(
                """
                INSERT INTO cv_activities(
                    candidate_id, activity_id, section_index, activity_kind, relationship,
                    organization_or_project_name, position_text,
                    date_range_status, start_state, end_state
                ) VALUES (?, ?, 0, 'experience', 'employment', ?, ?, 'incomplete', 'unknown', 'unknown')
                """,
                id,
                activityId,
                orgOrProject,
                positionText);
    }

    private JsonNode search(String body) throws Exception {
        String response = mvc.perform(post("/api/candidates/search").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return mapper.readTree(response);
    }

    private boolean contains(JsonNode result, long id) {
        for (JsonNode row : result.get("content")) if (row.get("id").asLong() == id) return true;
        return false;
    }

    @Test
    void combinedFiltersAndFactualReasons() throws Exception {
        long match = candidate("Search Test " + UUID.randomUUID(), "Rabat");
        skill(match, "Java");
        skill(match, "Spring Boot");
        activity(match, "exp_s0", "Développeuse backend", "API de gestion des dossiers");

        long missingSkill = candidate("Search Test " + UUID.randomUUID(), "Rabat");
        skill(missingSkill, "Java");
        activity(missingSkill, "exp_s0", "Développeuse backend", "API de gestion des dossiers");

        long otherCity = candidate("Search Test " + UUID.randomUUID(), "Fès");
        skill(otherCity, "Java");
        skill(otherCity, "Spring Boot");
        activity(otherCity, "exp_s0", "Développeuse backend", "API de gestion des dossiers");

        JsonNode result = search("{\"query\":\"backend\",\"requiredSkills\":[\"JAVA\",\"spring boot\"],\"city\":\"rabat\",\"page\":0,\"size\":20}");
        assertTrue(contains(result, match));
        assertFalse(contains(result, missingSkill));
        assertFalse(contains(result, otherCity));
        JsonNode row = result.get("content").get(0);
        assertEquals(2, row.get("matchingSkills").size());
        assertTrue(row.get("explanations").toString().contains("titre de parcours"));

        JsonNode orgQuery = search("""
            {"query":"gestion des dossiers","requiredSkills":[],"city":"Rabat","page":0,"size":20}
            """);
        assertTrue(contains(orgQuery, match));
        assertTrue(orgQuery.get("content").toString().contains("organisation ou un projet"));
    }

    @Test
    void missingSkillsPaginationAndEmptyResults() throws Exception {
        String marker = "UniqueSkill" + UUID.randomUUID().toString().replace("-", "");
        long first = candidate("Search Test " + UUID.randomUUID(), "Marrakech");
        long second = candidate("Search Test " + UUID.randomUUID(), "Marrakech");
        skill(first, marker);
        skill(second, marker);

        String body = "{\"query\":\"" + marker + "\",\"requiredSkills\":[],\"page\":0,\"size\":1}";
        JsonNode page0 = search(body);
        JsonNode page1 = search(body.replace("\"page\":0", "\"page\":1"));
        assertEquals(2, page0.get("totalElements").asInt());
        assertEquals(1, page0.get("content").size());
        assertEquals(2, page0.get("totalPages").asInt());
        assertNotEquals(page0.get("content").get(0).get("id").asLong(), page1.get("content").get(0).get("id").asLong());

        JsonNode absent = search("{\"query\":\"" + marker + "\",\"requiredSkills\":[\"Absent\"],\"page\":0,\"size\":20}");
        assertEquals(0, absent.get("totalElements").asInt());
        assertEquals(0, absent.get("content").size());

        JsonNode noSkills = search("{\"query\":\"" + marker + "\",\"page\":0,\"size\":20}");
        assertEquals(2, noSkills.get("totalElements").asInt());
    }

    @Test
    void multipleTermsAndSkillPhrasesAcrossFields() throws Exception {
        long salma = candidate("Search Salma " + UUID.randomUUID(), "Rabat");
        skill(salma, "Java");
        skill(salma, "Spring Boot");
        activity(salma, "exp_s0", "Développeuse Java", "Application Spring Boot");

        long partial = candidate("Search Partial " + UUID.randomUUID(), "Rabat");
        skill(partial, "Java");
        activity(partial, "exp_s0", "Développeuse Java", "API REST");

        for (String query : new String[]{"Java Spring Boot", "Spring Boot Java", "jAvA sPrInG bOoT", "\"Spring Boot\" Java"}) {
            String body = mapper.writeValueAsString(java.util.Map.of("query", query, "city", "RABAT", "page", 0, "size", 20));
            JsonNode result = search(body);
            assertTrue(contains(result, salma), query);
            assertFalse(contains(result, partial), query);
            JsonNode row = result.get("content").get(0);
            assertEquals(2, row.get("matchingSkills").size());
            assertFalse(row.get("explanations").isEmpty());
        }

        JsonNode absent = search("""
            {"query":"Java Spring Boot","requiredSkills":["Python"],"city":"Rabat","page":0,"size":20}
            """);
        assertFalse(contains(absent, salma));

        JsonNode crossField = search("""
            {"query":"Java REST","requiredSkills":["Java"],"city":"Rabat","page":0,"size":20}
            """);
        assertTrue(contains(crossField, partial));
    }
}
