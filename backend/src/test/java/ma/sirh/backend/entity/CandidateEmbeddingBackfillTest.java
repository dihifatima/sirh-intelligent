package ma.sirh.backend.entity;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import ma.sirh.backend.service.CandidateEmbeddingBackfill;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
    "spring.autoconfigure.exclude=",
    "spring.config.import=optional:file:../.env[.properties]",
    "spring.datasource.url=${CANDIDATE_TEST_DATABASE_URL:jdbc:postgresql://127.0.0.1:5434/sirh_candidates_test}",
    "spring.datasource.username=sirh",
    "spring.datasource.password=${POSTGRES_PASSWORD}",
    "spring.jpa.hibernate.ddl-auto=validate"
})
@Transactional
class CandidateEmbeddingBackfillTest {
    private static final AtomicInteger calls = new AtomicInteger();
    private static volatile boolean invalid;
    private static volatile boolean unavailable;
    private static final HttpServer ollama = startServer();
    @Autowired JdbcTemplate jdbc;

    private static HttpServer startServer() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/embed", exchange -> {
                calls.incrementAndGet();
                exchange.getRequestBody().readAllBytes();
                if (unavailable) {
                    exchange.sendResponseHeaders(503, -1);
                    exchange.close();
                    return;
                }
                String body = invalid ? "{\"embeddings\":[[1.0]]}" : vectorResponse();
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            server.start();
            return server;
        } catch (Exception error) { throw new ExceptionInInitializerError(error); }
    }
    private static String vectorResponse() {
        return "{\"embeddings\":[[" + "0.1,".repeat(767) + "0.1]]}";
    }
    @AfterAll static void stop() { ollama.stop(0); }
    private CandidateEmbeddingBackfill backfill(String model) {
        return new CandidateEmbeddingBackfill(jdbc, "http://127.0.0.1:" + ollama.getAddress().getPort(), model, 5);
    }
    private long candidate() {
        return jdbc.queryForObject("INSERT INTO candidates(job_id, full_name, email, phone, city) VALUES (?, ?, ?, ?, ?) RETURNING id",
                Long.class, UUID.randomUUID(), "Fictive Salma", "private@example.test", "+212123456", "Rabat");
    }
    private void skill(long id, String name) {
        jdbc.update("INSERT INTO candidate_skills(candidate_id, name, evidence, source_page, source_block) VALUES (?, ?, 'preuve privée', 1, 0)", id, name);
    }

    @Test void deterministicTextIdempotenceAndRegeneration() {
        invalid = false;
        long id = candidate();
        skill(id, "Java");
        jdbc.update("INSERT INTO candidate_events(candidate_id, type, title, organization, description, evidence, source_page, source_block) VALUES (?, 'PROJECT', 'Projet Spring Boot', 'Université', 'API métier', 'source privée', 1, 0)", id);
        var service = backfill("embeddinggemma:300m-qat-q4_0");
        String text = service.semanticText(id);
        assertTrue(text.contains("Compétence : Java"));
        assertTrue(text.contains("Titre : Projet Spring Boot"));
        assertTrue(text.contains("Organisme : Université"));
        assertTrue(text.contains("Description : API métier"));
        assertFalse(text.contains("private@example.test"));
        assertFalse(text.contains("+212123456"));
        assertFalse(text.contains("preuve privée"));
        int before = calls.get();
        int initialGenerated = service.run().generated();
        assertTrue(initialGenerated >= 1);
        assertEquals(768, jdbc.queryForObject("SELECT vector_dims(embedding) FROM candidate_embeddings WHERE candidate_id = ?", Integer.class, id));
        assertEquals(before + initialGenerated, calls.get());
        assertEquals(0, service.run().generated());
        assertEquals(before + initialGenerated, calls.get());
        skill(id, "PostgreSQL");
        assertEquals(1, service.run().generated());
        assertEquals(before + initialGenerated + 1, calls.get());
        int changedModel = backfill("different-model").run().generated();
        assertTrue(changedModel >= 1);
        assertEquals(before + initialGenerated + 1 + changedModel, calls.get());
    }

    @Test void invalidOllamaVectorDoesNotAlterCandidate() {
        invalid = true;
        long id = candidate();
        skill(id, "Python");
        try {
            assertThrows(IllegalStateException.class, () -> backfill("embeddinggemma:300m-qat-q4_0").run());
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM candidate_embeddings WHERE candidate_id = ?", Integer.class, id));
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM candidates WHERE id = ?", Integer.class, id));
        } finally { invalid = false; }
    }

    @Test void unavailableOllamaPreservesCandidateAndEvents() {
        unavailable = true;
        long id = candidate();
        skill(id, "Java");
        jdbc.update("INSERT INTO candidate_events(candidate_id, type, title, evidence, source_page, source_block) VALUES (?, 'PROJECT', 'Projet', 'preuve', 1, 0)", id);
        try {
            var error = assertThrows(IllegalStateException.class, () -> backfill("embeddinggemma:300m-qat-q4_0").run());
            assertTrue(error.getMessage().contains("Ollama embeddings indisponible"));
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM candidates WHERE id = ?", Integer.class, id));
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM candidate_events WHERE candidate_id = ?", Integer.class, id));
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM candidate_embeddings WHERE candidate_id = ?", Integer.class, id));
        } finally { unavailable = false; }
    }
}
