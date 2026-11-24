package ma.sirh.backend.entity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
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
class CandidateMatchTest {
    private static final String MODEL = "embeddinggemma:300m-qat-q4_0";
    private static final AtomicInteger calls = new AtomicInteger();
    private static volatile boolean unavailable;
    private static final HttpServer ollama = startServer();
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        registry.add("embedding.ollama.url", () -> "http://127.0.0.1:" + ollama.getAddress().getPort());
        registry.add("embedding.model", () -> MODEL);
    }
    private static HttpServer startServer() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/embed", exchange -> {
                calls.incrementAndGet();
                if (unavailable) { exchange.sendResponseHeaders(503, -1); exchange.close(); return; }
                byte[] response = ("{\"embeddings\":[" + vector(1, 0) + "]}").getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
                exchange.close();
            });
            server.start(); return server;
        } catch (Exception error) { throw new ExceptionInInitializerError(error); }
    }
    @AfterAll static void stop() { ollama.stop(0); }
    private static String vector(double first, double second) {
        return "[" + first + "," + second + "," + "0,".repeat(765) + "0]";
    }
    private long candidate(String name, String city, String vector) {
        long id = jdbc.queryForObject("INSERT INTO candidates(job_id, full_name, city) VALUES (?, ?, ?) RETURNING id",
                Long.class, UUID.randomUUID(), name, city);
        if (vector != null) jdbc.update("INSERT INTO candidate_embeddings(candidate_id, embedding, model_name, content_hash) VALUES (?, CAST(? AS vector), ?, ?)",
                id, vector, MODEL, "a".repeat(64));
        return id;
    }
    private void skill(long id, String name) {
        jdbc.update("INSERT INTO candidate_skills(candidate_id, name, evidence, source_page, source_block) VALUES (?, ?, ?, 1, 0)", id, name, name);
    }
    private void event(long id, String type, String start, String end) {
        jdbc.update("INSERT INTO candidate_events(candidate_id, type, title, start_date, end_date, evidence, source_page, source_block) VALUES (?, ?, 'Développeur', ?, ?, 'preuve', 1, 0)", id, type, start, end);
    }
    private void technologyEvent(long id, String type, String title, String description, String start, String end) {
        jdbc.update("INSERT INTO candidate_events(candidate_id, type, title, description, start_date, end_date, evidence, source_page, source_block) VALUES (?, ?, ?, ?, ?, ?, ?, 2, 4)",
                id, type, title, description, start, end, title + " " + description);
    }
    private JsonNode match(String body, int expectedStatus) throws Exception {
        String json = mvc.perform(post("/api/candidates/match").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().is(expectedStatus)).andReturn().getResponse().getContentAsString();
        return mapper.readTree(json);
    }

    @Test void weightsOverlapStrictSkillsRankingAndPagination() throws Exception {
        long salma = candidate("Salma Matching", "Rabat", vector(1, 0));
        long yasmine = candidate("Yasmine Matching", "Fès", vector(0.8, 0.6));
        long javascript = candidate("JavaScript Matching", "Rabat", vector(1, 0));
        for (long id : new long[]{salma, yasmine}) skill(id, " Java ");
        skill(salma, "Spring Boot");
        skill(javascript, "JavaScript");
        event(salma, "EXPERIENCE", "2023-01", "2023-06");
        event(salma, "EXPERIENCE", "2023-04", "2023-09");
        event(salma, "INTERNSHIP", "2020-01", "2020-12");
        event(salma, "EXPERIENCE", "2024", "2025");
        event(salma, "EXPERIENCE", null, "2026-01");
        event(yasmine, "EXPERIENCE", "2022-01", "2022-12");
        String body = "{\"query\":\"backend\",\"requiredSkills\":[\"java\"],\"preferredSkills\":[\"Spring Boot\"],\"preferredCity\":\"Rabat\",\"minExperienceMonths\":12,\"page\":0,\"size\":1}";
        JsonNode first = match(body, 200);
        JsonNode second = match(body.replace("\"page\":0", "\"page\":1"), 200);
        assertEquals(0, first.path("totalElements").asInt());
        assertTrue(second.path("content").isEmpty());
        String allCities = body.replace("\"preferredCity\":\"Rabat\",", "");
        JsonNode minimumWithoutCity = match(allCities, 200);
        assertEquals(1, minimumWithoutCity.path("totalElements").asInt());
        assertEquals(yasmine, minimumWithoutCity.path("content").get(0).path("id").asLong());
        JsonNode fes = match(body.replace("Rabat", " fEs "), 200);
        assertEquals(1, fes.path("totalElements").asInt());
        assertEquals(yasmine, fes.path("content").get(0).path("id").asLong());
        assertEquals(0, match(body.replace("Rabat", "Marrakech"), 200).path("totalElements").asInt());
        String withoutMinimum = body.replace("\"minExperienceMonths\":12,", "");
        first = match(withoutMinimum, 200);
        second = match(withoutMinimum.replace("\"page\":0", "\"page\":1"), 200);
        assertEquals(1, first.path("totalElements").asInt());
        JsonNode best = first.path("content").get(0);
        assertEquals(salma, best.path("id").asLong());
        assertTrue(second.path("content").isEmpty());
        assertEquals(9, best.path("documentedExperienceMonths").asInt());
        assertEquals(1, best.path("score").asDouble(), 0.0001);
        assertEquals(.75, best.path("appliedWeights").path("semantic").asDouble(), 0.0001);
        assertEquals(" Java ", best.path("matchingSkills").get(0).asText());
        assertFalse(first.toString().contains("JavaScript"));
        assertFalse(best.path("explanations").toString().contains("manquantes : ."));
        JsonNode allCityResults = match(withoutMinimum.replace("\"preferredCity\":\"Rabat\",", "").replace("\"size\":1", "\"size\":100"), 200);
        assertTrue(allCityResults.path("totalElements").asInt() >= 2);
        assertTrue(allCityResults.path("content").findValuesAsText("id").contains(Long.toString(salma)));
        assertTrue(allCityResults.path("content").findValuesAsText("id").contains(Long.toString(yasmine)));
        assertEquals(0, match(body.replace("\"java\"", "\"Python\""), 200).path("totalElements").asInt());
        JsonNode strictAnd = match(withoutMinimum.replace("[\"java\"]", "[\"JAVA\",\"spring boot\"]"), 200);
        assertEquals(1, strictAnd.path("totalElements").asInt());
        assertEquals(salma, strictAnd.path("content").get(0).path("id").asLong());
        assertEquals(0, match(body.replace("\"java\"", "\"Rust\""), 200).path("totalElements").asInt());
    }

    @Test void absentCriteriaRenormalizedAndOllamaUnavailable() throws Exception {
        long id = candidate("Sans dates", "Rabat", vector(1, 0));
        skill(id, "Java");
        int before = calls.get();
        JsonNode city = match("{\"preferredCity\":\"Rabat\",\"requiredSkills\":[\"JAVA\"]}", 200);
        assertEquals(before, calls.get());
        assertEquals(1, city.path("content").get(0).path("appliedWeights").path("city").asDouble());
        assertEquals(1, city.path("content").get(0).path("score").asDouble());
        JsonNode semantic = match("{\"query\":\"backend\",\"requiredSkills\":[\"java\"]}", 200);
        assertEquals(1, semantic.path("content").get(0).path("appliedWeights").path("semantic").asDouble());
        assertEquals(0, semantic.path("content").get(0).path("documentedExperienceMonths").asInt());
        unavailable = true;
        try { assertTrue(match("{\"query\":\"backend\",\"requiredSkills\":[\"java\"]}", 503).path("error").asText().contains("Ollama")); }
        finally { unavailable = false; }
        match("{\"requiredSkills\":[\"java\"]}", 400);
    }

    @Test void technicalMatchingUsesDocumentedEvidenceAndStrictFilters() throws Exception {
        long both = candidate("Both Tech", "Fès", vector(1, 0));
        long spring = candidate("Spring Tech", "Fès", vector(1, 0));
        long react = candidate("React Tech", "Fès", vector(1, 0));
        long absent = candidate("Absent Tech", "Fès", vector(1, 0));
        long js = candidate("JavaScript Tech", "Fès", vector(1, 0));
        long projectOnly = candidate("Projet Tech", "Fès", vector(1, 0));
        skill(both, "Spring Boot"); skill(both, "React");
        skill(spring, "springboot"); skill(react, "React.js"); skill(js, "JavaScript");
        technologyEvent(both, "PROJECT", "Application Spring Boot et React", "Projet web", null, null);
        technologyEvent(both, "INTERNSHIP", "Stage Spring Boot et React", "Développement web", "2023-01", "2023-06");
        technologyEvent(spring, "PROJECT", "API Spring Boot", "Projet web", null, null);
        technologyEvent(react, "EXPERIENCE", "Développeur React", "Développement web", "2023-01", "2023-12");
        technologyEvent(projectOnly, "PROJECT", "Application web", "Développement avec React", null, null);
        skill(js, "JavaScript");
        String request = "{\"query\":\"Développeur Spring Boot et React\",\"preferredCity\":\" fEs \",\"page\":0,\"size\":100}";
        JsonNode results = match(request, 200).path("content");
        JsonNode bothResult = byId(results, both), springResult = byId(results, spring), reactResult = byId(results, react);
        assertEquals(1, bothResult.path("subScores").path("technologies").asDouble());
        assertEquals(.5, springResult.path("subScores").path("technologies").asDouble());
        assertEquals(.5, reactResult.path("subScores").path("technologies").asDouble());
        assertTrue(springResult.path("score").asDouble() <= .5);
        assertTrue(reactResult.path("score").asDouble() <= .5);
        assertEquals(0, byId(results, absent).path("score").asDouble());
        assertEquals(0, byId(results, js).path("score").asDouble());
        assertEquals(.5, byId(results, projectOnly).path("subScores").path("technologies").asDouble());
        assertEquals(.5, byId(results, projectOnly).path("subScores").path("projects").asDouble());
        assertEquals(1, bothResult.path("subScores").path("semantic").asDouble(), .0001);
        assertEquals(.5, springResult.path("subScores").path("semantic").asDouble(), .0001);
        assertTrue(byId(match("{\"query\":\"React\",\"preferredCity\":\"Fès\",\"size\":100}", 200).path("content"), react)
                .path("subScores").path("semantic").asDouble() > 0);
        assertEquals(0, byId(match("{\"query\":\"React\",\"preferredCity\":\"Fès\",\"size\":100}", 200).path("content"), spring)
                .path("subScores").path("semantic").asDouble());
        JsonNode contextual = byId(match("{\"query\":\"Spring Boot avec projets et stages\",\"preferredCity\":\"Fès\",\"size\":100}", 200).path("content"), both);
        assertTrue(contextual.path("subScores").path("semantic").asDouble() >= .5);
        assertTrue(contextual.path("subScores").path("semantic").asDouble() <= 1);
        assertEquals(.5, bothResult.path("appliedWeights").path("technologies").asDouble());
        assertTrue(bothResult.path("score").asDouble() <= 1);
        assertTrue(bothResult.path("score").asDouble() > springResult.path("score").asDouble());
        assertTrue(bothResult.path("explanations").toString().contains("page 2, bloc 4"));
        assertEquals(0, byId(match("{\"query\":\"Développeur Java\",\"preferredCity\":\"Fès\",\"size\":100}", 200).path("content"), js).path("score").asDouble());
        assertEquals(0, match(request.replace("fEs", "Rabat").replace("\"size\":100", "\"size\":100"), 200)
                .path("content").findValuesAsText("id").stream().filter(id -> id.equals(Long.toString(both))).count());
        assertEquals(0, match(request.replace("\"page\":0", "\"requiredSkills\":[\"Rust\"],\"page\":0"), 200).path("totalElements").asInt());
        assertTrue(byId(match(request.replace("\"page\":0", "\"minExperienceMonths\":12,\"page\":0"), 200).path("content"), react).path("id").asLong() == react);
        assertEquals(6.0 / 7.0, byId(match("{\"query\":\"profil backend\",\"requiredSkills\":[\"Spring Boot\"],\"preferredCity\":\"Fès\",\"page\":0,\"size\":100}", 200).path("content"), both)
                .path("appliedWeights").path("semantic").asDouble(), .0001);
    }

    private JsonNode byId(JsonNode results, long id) {
        for (JsonNode result : results) if (result.path("id").asLong() == id) return result;
        fail("Candidat absent du résultat : " + id);
        return null;
    }

    @Test void technicalSemanticBoundsZeroAndNegativeCosine() throws Exception {
        long orthogonal = candidate("Orthogonal Tech", "Fès", vector(0, 1));
        long opposite = candidate("Opposite Tech", "Fès", vector(-1, 0));
        skill(orthogonal, "React"); skill(opposite, "React");
        JsonNode results = match("{\"query\":\"React\",\"preferredCity\":\"Fès\",\"size\":100}", 200).path("content");
        assertEquals(.5, byId(results, orthogonal).path("subScores").path("semantic").asDouble(), .0001);
        assertEquals(0, byId(results, opposite).path("subScores").path("semantic").asDouble(), .0001);
        assertTrue(byId(results, orthogonal).path("score").asDouble() <= 1);
        unavailable = true;
        try { assertTrue(match("{\"query\":\"React\",\"preferredCity\":\"Fès\"}", 503).path("error").asText().contains("Ollama")); }
        finally { unavailable = false; }
    }
}
