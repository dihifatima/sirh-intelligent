package ma.sirh.backend.entity;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import ma.sirh.backend.service.CandidateEmbeddingIndexer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
    "spring.autoconfigure.exclude=",
    "spring.config.import=optional:file:../.env[.properties]",
    "spring.datasource.url=${CANDIDATE_TEST_DATABASE_URL:jdbc:postgresql://127.0.0.1:5434/sirh_candidates_test}",
    "spring.datasource.username=sirh",
    "spring.datasource.password=${POSTGRES_PASSWORD}",
    "spring.jpa.hibernate.ddl-auto=validate",
    "embedding.indexing.enabled=true",
    "embedding.retry-seconds=1"
})
class CandidateEmbeddingIndexerTest {
    private static final String MODEL = "embeddinggemma:300m-qat-q4_0";
    private static final AtomicBoolean unavailable = new AtomicBoolean();
    private static final AtomicInteger calls = new AtomicInteger();
    private static final HttpServer ollama = startServer();
    @Autowired JdbcTemplate jdbc;
    @Autowired CandidateEmbeddingIndexer indexer;

    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        registry.add("embedding.ollama.url", () -> "http://127.0.0.1:" + ollama.getAddress().getPort());
        registry.add("embedding.timeout-seconds", () -> 3);
    }

    private static HttpServer startServer() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/embed", exchange -> {
                calls.incrementAndGet();
                exchange.getRequestBody().readAllBytes();
                if (unavailable.get()) {
                    exchange.sendResponseHeaders(503, -1);
                } else {
                    byte[] body = ("{\"embeddings\":[[" + "0.1,".repeat(767) + "0.1]]}")
                            .getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
                exchange.close();
            });
            server.start();
            return server;
        } catch (Exception error) {
            throw new ExceptionInInitializerError(error);
        }
    }

    @AfterAll static void stopServer() { ollama.stop(0); }

    private CandidateEmbeddingIndexer indexer(long retrySeconds) {
        return new CandidateEmbeddingIndexer(jdbc, "http://127.0.0.1:" + ollama.getAddress().getPort(), MODEL, 3, retrySeconds);
    }

    private long candidate() {
        long id = jdbc.queryForObject("INSERT INTO candidates(job_id, full_name) VALUES (?, 'Indexing Test') RETURNING id",
                Long.class, UUID.randomUUID());
        jdbc.update("INSERT INTO candidate_skills(candidate_id, name, evidence, source_page, source_block) VALUES (?, 'Java', 'preuve', 1, 1)", id);
        jdbc.update("INSERT INTO candidate_events(candidate_id, type, title, evidence, source_page, source_block) VALUES (?, 'PROJECT', 'Projet API', 'preuve', 1, 2)", id);
        return id;
    }

    private int embeddings(long id) {
        return jdbc.queryForObject("SELECT count(*) FROM candidate_embeddings WHERE candidate_id = ?", Integer.class, id);
    }

    private static void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(50);
        }
        fail("Embedding indexing did not reach expected state");
    }

    @Test void indexesAfterImportAndSkipsUnchangedContent() throws Exception {
        unavailable.set(false);
        long id = candidate();
        var service = indexer;
        try {
            service.enqueue(id);
            await(() -> embeddings(id) == 1);
            assertEquals(768, jdbc.queryForObject("SELECT vector_dims(embedding) FROM candidate_embeddings WHERE candidate_id = ?", Integer.class, id));
            int generatedCalls = calls.get();
            service.enqueue(id);
            Thread.sleep(250);
            assertEquals(generatedCalls, calls.get());
            assertEquals(1, embeddings(id));
        } finally {
            jdbc.update("DELETE FROM candidates WHERE id = ?", id);
        }
    }

    @Test void outageKeepsCandidateAndPeriodicRetryRecovers() throws Exception {
        unavailable.set(true);
        long id = candidate();
        var service = indexer;
        try {
            int before = calls.get();
            service.enqueue(id);
            await(() -> calls.get() > before);
            assertEquals(0, embeddings(id));
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM candidate_events WHERE candidate_id = ?", Integer.class, id));
            unavailable.set(false);
            await(() -> embeddings(id) == 1);
        } finally {
            unavailable.set(false);
            jdbc.update("DELETE FROM candidates WHERE id = ?", id);
        }
    }

    @Test void scheduledReconciliationFindsMissingEmbeddingAfterRestart() throws Exception {
        unavailable.set(false);
        long id = candidate();
        var service = indexer(1);
        try {
            await(() -> embeddings(id) == 1);
        } finally {
            service.shutdown();
            jdbc.update("DELETE FROM candidates WHERE id = ?", id);
        }
    }
}
