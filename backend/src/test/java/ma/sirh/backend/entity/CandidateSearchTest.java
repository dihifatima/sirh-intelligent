package ma.sirh.backend.entity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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

@SpringBootTest(properties = {
    "spring.autoconfigure.exclude=",
    "spring.config.import=optional:file:../.env[.properties]",
    "spring.datasource.url=${CANDIDATE_TEST_DATABASE_URL:jdbc:postgresql://127.0.0.1:5434/sirh_candidates_test}",
    "spring.datasource.username=sirh",
    "spring.datasource.password=${POSTGRES_PASSWORD}",
    "spring.jpa.hibernate.ddl-auto=validate"
})
@AutoConfigureMockMvc
@Transactional
@org.springframework.security.test.context.support.WithMockUser(authorities = "SCOPE_conseiller")
class CandidateSearchTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    private long candidate(String name, String city) {
        return jdbc.queryForObject("INSERT INTO candidates(job_id, full_name, city) VALUES (?, ?, ?) RETURNING id",
                Long.class, UUID.randomUUID(), name, city);
    }
    private void skill(long id, String name) {
        jdbc.update("INSERT INTO candidate_skills(candidate_id, name, evidence, source_page, source_block) VALUES (?, ?, ?, 1, 0)",
                id, name, name);
    }
    private void event(long id, String title, String description) {
        jdbc.update("INSERT INTO candidate_events(candidate_id, type, title, description, evidence, source_page, source_block) VALUES (?, 'PROJECT', ?, ?, ?, 1, 0)",
                id, title, description, title);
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

    @Test void combinedFiltersAndFactualReasons() throws Exception {
        long match = candidate("Search Test " + UUID.randomUUID(), "Rabat");
        skill(match, "Java"); skill(match, "Spring Boot");
        event(match, "Développeuse backend", "API de gestion des dossiers");
        long missingSkill = candidate("Search Test " + UUID.randomUUID(), "Rabat");
        skill(missingSkill, "Java"); event(missingSkill, "Développeuse backend", "API de gestion des dossiers");
        long otherCity = candidate("Search Test " + UUID.randomUUID(), "Fès");
        skill(otherCity, "Java"); skill(otherCity, "Spring Boot"); event(otherCity, "Développeuse backend", "API de gestion des dossiers");
        JsonNode result = search("{\"query\":\"backend\",\"requiredSkills\":[\"JAVA\",\"spring boot\"],\"city\":\"rabat\",\"page\":0,\"size\":20}");   
        assertTrue(contains(result, match));
        assertFalse(contains(result, missingSkill));
        assertFalse(contains(result, otherCity));
        JsonNode row = result.get("content").get(0);
        assertEquals(2, row.get("matchingSkills").size());
        assertTrue(row.get("explanations").toString().contains("titre de parcours"));
        JsonNode description = search("""
            {"query":"gestion des dossiers","requiredSkills":[],"city":"Rabat","page":0,"size":20}
            """);
        assertTrue(contains(description, match));
        assertTrue(description.get("content").toString().contains("description de parcours"));
    }

    @Test void missingSkillsPaginationAndEmptyResults() throws Exception {
        String marker = "UniqueSkill" + UUID.randomUUID().toString().replace("-", "");
        long first = candidate("Search Test " + UUID.randomUUID(), "Marrakech");
        long second = candidate("Search Test " + UUID.randomUUID(), "Marrakech");
        skill(first, marker); skill(second, marker);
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

    @Test void multipleTermsAndSkillPhrasesAcrossFields() throws Exception {
        long salma = candidate("Search Salma " + UUID.randomUUID(), "Rabat");
        skill(salma, "Java"); skill(salma, "Spring Boot");
        event(salma, "Développeuse Java", "Application Spring Boot");
        long partial = candidate("Search Partial " + UUID.randomUUID(), "Rabat");
        skill(partial, "Java"); event(partial, "Développeuse Java", "API REST");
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
