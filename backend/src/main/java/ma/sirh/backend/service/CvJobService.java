package ma.sirh.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.SocketTimeoutException;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import ma.sirh.backend.dto.CvJobResponse;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpEntity;
import org.springframework.http.MediaType;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Service
public class CvJobService {
    private static final int MAX_STORED_JOBS = 100;
    private final RestClient client;
    private final CandidateImportService importer;
    private final CandidateEmbeddingIndexer indexer;
    private final ConcurrentHashMap<UUID, Job> jobs = new ConcurrentHashMap<>();
    private final ConcurrentLinkedDeque<UUID> order = new ConcurrentLinkedDeque<>();
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(
            1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(8));

    public CvJobService(@Qualifier("cvRestClient") RestClient client, CandidateImportService importer,
            ObjectProvider<CandidateEmbeddingIndexer> indexer) {
        this.client = client;
        this.importer = importer;
        this.indexer = indexer.getIfAvailable();
    }

    public UUID submit(byte[] pdf) {
        return submit(pdf, false);
    }

    public String publicStatus(UUID receipt) {
        Job job = jobs.get(receipt);
        return job == null || !job.publicSubmission ? null : job.response.status();
    }

    public synchronized UUID submit(byte[] pdf, boolean publicSubmission) {
        UUID oldest = null;
        if (jobs.size() >= MAX_STORED_JOBS) {
            oldest = order.peekFirst();
            Job existing = oldest == null ? null : jobs.get(oldest);
            if (existing == null || !existing.isTerminal()) {
                throw new RejectedExecutionException("Stockage temporaire des jobs saturé");
            }
        }
        UUID id = UUID.randomUUID();
        Job job = new Job(id, publicSubmission);
        try {
            worker.execute(() -> process(job, pdf));
        } catch (RejectedExecutionException exception) {
            throw new RejectedExecutionException("File d'attente IA pleine", exception);
        }
        // Preserve existing receipts if the executor rejects the new submission.
        if (oldest != null) {
            order.pollFirst();
            jobs.remove(oldest);
        }
        jobs.put(id, job);
        order.addLast(id);
        return id;
    }

    public CvJobResponse get(UUID id) {
        Job job = jobs.get(id);
        return job == null ? null : job.response;
    }

    private void process(Job job, byte[] pdf) {
        job.response = new CvJobResponse(job.id, "RUNNING", null, null, null);
        try {
            MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_PDF);
            form.add("file", new HttpEntity<>(new org.springframework.core.io.ByteArrayResource(pdf) {
                @Override public String getFilename() { return "cv.pdf"; }
            }, headers));
            JsonNode result = client.post().uri("/extract-pdf")
                    .contentType(MediaType.MULTIPART_FORM_DATA).body(form).retrieve().body(JsonNode.class);
            if (result == null || !result.isObject()) {
                throw new IllegalStateException("Réponse JSON FastAPI invalide");
            }
            Long candidateId = importer.save(job.id, result);
            job.response = new CvJobResponse(job.id, "SUCCEEDED", result, null, candidateId);
            if (indexer != null) {
                try {
                    indexer.enqueue(candidateId);
                } catch (RuntimeException ignored) {
                    // The candidate stays saved; periodic reconciliation indexes it later.
                }
            }
        } catch (Exception exception) {
            Throwable cause = exception;
            boolean timeout = false;
            while (cause != null) {
                if (cause instanceof SocketTimeoutException) timeout = true;
                cause = cause.getCause();
            }
            String error = timeout ? "Délai d'extraction FastAPI dépassé" :
                    exception instanceof IllegalStateException ? exception.getMessage() :
                    exception instanceof RestClientResponseException responseError ?
                            "FastAPI a refusé l'extraction (HTTP " + responseError.getStatusCode().value() + ")" :
                    exception instanceof RestClientException ? "FastAPI indisponible" :
                    "Échec de la persistance du profil extrait";
            job.response = new CvJobResponse(job.id, "FAILED", null, error, null);
        }
    }

    @jakarta.annotation.PreDestroy
    public void shutdown() {
        worker.shutdownNow();
    }

    private static final class Job {
        final UUID id;
        volatile CvJobResponse response;
        final boolean publicSubmission;
        Job(UUID id, boolean publicSubmission) {
            this.id = id;
            this.publicSubmission = publicSubmission;
            this.response = new CvJobResponse(id, "PENDING", null, null, null);
        }

        boolean isTerminal() {
            String status = response.status();
            return "SUCCEEDED".equals(status) || "FAILED".equals(status);
        }
    }
}
