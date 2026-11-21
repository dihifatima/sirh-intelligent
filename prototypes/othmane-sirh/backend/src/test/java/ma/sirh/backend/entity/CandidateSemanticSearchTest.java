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
class CandidateSemanticSearchTest {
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
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                if (!body.contains(MODEL)) { exchange.sendResponseHeaders(400, -1); exchange.close(); return; }
                if (unavailable) { exchange.sendResponseHeaders(503, -1); exchange.close(); return; }
                byte[] bytes = ("{\"embeddings\":[" + vector(1, 0) + "]}")
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            server.start(); return server;
        } catch (Exception error) { throw new ExceptionInInitializerError(error); }
    }
    @AfterAll static void stop() { ollama.stop(0); }
    private static String vector(double first, double second) {
        return "[" + first + "," + second + "," + "0,".repeat(765) + "0]";
    }
    private long candidate(String name, String city, String model, String vector) {
        long id = jdbc.queryForObject("INSERT INTO candidates(job_id, full_name, city) VALUES (?, ?, ?) RETURNING id",
                Long.class, UUID.randomUUID(), name, city);
        if (vector != null) jdbc.update("INSERT INTO candidate_embeddings(candidate_id, embedding, model_name, content_hash) VALUES (?, CAST(? AS vector), ?, ?)",
                id, vector, model, "a".repeat(64));
        return id;
    }
    private void skill(long id, String name) {
        jdbc.update("INSERT INTO candidate_skills(candidate_id, name, evidence, source_page, source_block) VALUES (?, ?, ?, 1, 0)", id, name, name);
    }
    private JsonNode search(String body, int expectedStatus) throws Exception {
        String json = mvc.perform(post("/api/candidates/search/semantic").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().is(expectedStatus)).andReturn().getResponse().getContentAsString();
        return mapper.readTree(json);
    }

    @Test void salmaYasmineStrictFiltersRankingAndPagination() throws Exception {
        long salma = candidate("Salma Test", "Rabat", MODEL, vector(1, 0));
        long yasmine = candidate("Yasmine Test", "Rabat", MODEL, vector(0.8, 0.6));
        long javascript = candidate("JavaScript Test", "Rabat", MODEL, vector(1, 0));
        long noVector = candidate("Sans vecteur", "Rabat", MODEL, null);
        long wrongModel = candidate("Autre modèle", "Rabat", "other-model", vector(1, 0));
        for (long id : new long[]{salma, yasmine, noVector, wrongModel}) skill(id, "Java");
        skill(javascript, "JavaScript");
        String body = """
            {"query":"développement backend","requiredSkills":[" java "],"city":"RABAT","page":0,"size":1}
            """;
        int before = calls.get();
        JsonNode first = search(body, 200);
        JsonNode second = search(body.replace("\"page\":0", "\"page\":1"), 200);
        assertEquals(before + 2, calls.get());
        assertEquals(2, first.get("totalElements").asInt());
        assertEquals(2, first.get("totalPages").asInt());
        assertEquals(salma, first.get("content").get(0).get("id").asLong());
        assertEquals(yasmine, second.get("content").get(0).get("id").asLong());
        assertTrue(first.get("content").get(0).get("score").asDouble() > second.get("content").get(0).get("score").asDouble());
        assertEquals("Java", first.get("content").get(0).get("matchingSkills").get(0).asText());
        assertTrue(first.get("content").get(0).get("explanations").toString().contains("similarité cosinus"));
        JsonNode absent = search(body.replace(" java ", "Python"), 200);
        assertEquals(0, absent.get("totalElements").asInt());
        assertEquals(before + 2, calls.get());
        JsonNode otherCity = search(body.replace("RABAT", "Fès"), 200);
        assertEquals(0, otherCity.get("totalElements").asInt());
    }

    @Test void emptyQueryAndOllamaUnavailable() throws Exception {
        long id = candidate("Salma Service Test", "Rabat", MODEL, vector(1, 0));
        skill(id, "Java");
        int before = calls.get();
        search("{\"query\":\"   \",\"requiredSkills\":[\"Java\"]}", 400);
        assertEquals(before, calls.get());
        unavailable = true;
        try {
            JsonNode error = search("{\"query\":\"Java\",\"requiredSkills\":[\"Java\"],\"city\":\"Rabat\"}", 503);
            assertTrue(error.get("error").asText().contains("Ollama"));
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM candidates WHERE id = ?", Integer.class, id));
        } finally { unavailable = false; }
    }
}
