package ma.sirh.backend.service;

import jakarta.annotation.PreDestroy;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(name = "embedding.indexing.enabled", havingValue = "true", matchIfMissing = true)
public class CandidateEmbeddingIndexer {
    private static final Logger log = LoggerFactory.getLogger(CandidateEmbeddingIndexer.class);
    private final CandidateEmbeddingBackfill embeddings;
    private final Set<Long> queued = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "candidate-embedding-indexer");
        thread.setDaemon(true);
        return thread;
    });

    public CandidateEmbeddingIndexer(JdbcTemplate jdbc,
            @Value("${embedding.ollama.url:http://127.0.0.1:11434}") String url,
            @Value("${embedding.model:embeddinggemma:300m-qat-q4_0}") String model,
            @Value("${embedding.timeout-seconds:60}") int timeoutSeconds,
            @Value("${embedding.retry-seconds:60}") long retrySeconds) {
        if (retrySeconds < 1) throw new IllegalArgumentException("Délai de reprise embeddings invalide");
        this.embeddings = new CandidateEmbeddingBackfill(jdbc, url, model, timeoutSeconds);
        worker.scheduleWithFixedDelay(this::retryMissing, retrySeconds, retrySeconds, TimeUnit.SECONDS);
    }

    public void enqueue(long candidateId) {
        if (!queued.add(candidateId)) return;
        worker.execute(() -> {
            try {
                embeddings.index(candidateId);
            } catch (RuntimeException error) {
                log.warn("Indexation embeddings différée ; reprise automatique prévue");
            } finally {
                queued.remove(candidateId);
            }
        });
    }

    private void retryMissing() {
        try {
            embeddings.run();
        } catch (RuntimeException error) {
            log.warn("Reprise embeddings différée ; Ollama ou PostgreSQL indisponible");
        }
    }

    @PreDestroy
    public void shutdown() {
        worker.shutdownNow();
    }
}
