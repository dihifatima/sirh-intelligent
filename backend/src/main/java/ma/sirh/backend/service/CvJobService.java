package ma.sirh.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.SocketTimeoutException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import ma.sirh.backend.dto.CvJobResponse;
import ma.sirh.backend.repository.CandidateRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Autowired;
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
    private final CandidateRepository candidates;
    @Autowired(required = false)
    private AiV2Store v2;
    private final ConcurrentHashMap<UUID, Job> jobs = new ConcurrentHashMap<>();
    private final ConcurrentLinkedDeque<UUID> order = new ConcurrentLinkedDeque<>();
    private final Map<String, UUID> activeByHash = new HashMap<>();
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(
            1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(8));

    public CvJobService(@Qualifier("cvRestClient") RestClient client, CandidateImportService importer,
            CandidateRepository candidates) {
        this.client = client;
        this.importer = importer;
        this.candidates = candidates;
    }

    public record Submission(UUID jobId, Long candidateId, boolean reused) {}

    public synchronized Submission submit(byte[] pdf) {
        String hash = sha256(pdf);
        if (v2 != null) return v2.submit(hash, pdf);
        var savedCandidate = candidates.findByPdfSha256(hash);
        if (savedCandidate.isPresent()) return new Submission(null, savedCandidate.get().id, true);
        UUID activeId = activeByHash.get(hash);
        if (activeId != null) {
            Job active = jobs.get(activeId);
            if (active != null && !"SUCCEEDED".equals(active.status) && !"FAILED".equals(active.status))
                return new Submission(activeId, null, true);
            activeByHash.remove(hash);
        }
        while (jobs.size() >= MAX_STORED_JOBS) {
            UUID oldest = order.peekFirst();
            if (oldest == null) break;
            Job existing = jobs.get(oldest);
            if (existing != null && !"SUCCEEDED".equals(existing.status) && !"FAILED".equals(existing.status)) break;
            order.pollFirst();
            jobs.remove(oldest);
        }
        if (jobs.size() >= MAX_STORED_JOBS) {
            throw new RejectedExecutionException("Stockage temporaire des jobs saturé");
        }
        UUID id = UUID.randomUUID();
        Job job = new Job(id, hash);
        jobs.put(id, job);
        order.addLast(id);
        activeByHash.put(hash, id);
        try {
            worker.execute(() -> process(job, pdf));
        } catch (RejectedExecutionException exception) {
            activeByHash.remove(hash);
            order.remove(id);
            jobs.remove(id);
            throw new RejectedExecutionException("File d'attente IA pleine", exception);
        }
        return new Submission(id, null, false);
    }

    public CvJobResponse get(UUID id) {
        Job job = jobs.get(id);
        if (job == null && v2 != null) return v2.get(id);
        return job == null ? null : new CvJobResponse(id, job.status, job.result, job.error, job.candidateId);
    }

    private void process(Job job, byte[] pdf) {
        job.status = "RUNNING";
        try {
            JsonNode result = analyze(client, "/analyze-pdf", pdf);
            if (result == null || !result.isObject()) {
                throw new IllegalStateException("Réponse JSON FastAPI invalide");
            }
            job.candidateId = importer.save(job.id, job.pdfSha256, result);
            // The API job response should not echo thousands of vector values.
            job.result = result.path("profile");
            job.status = "SUCCEEDED";
        } catch (Exception exception) {
            Throwable cause = exception;
            boolean timeout = false;
            while (cause != null) {
                if (cause instanceof SocketTimeoutException) timeout = true;
                cause = cause.getCause();
            }
            job.error = timeout ? "Délai d'extraction FastAPI dépassé" :
                    exception instanceof IllegalStateException ? exception.getMessage() :
                    exception instanceof RestClientResponseException responseError ?
                            "FastAPI a refusé l'extraction (HTTP " + responseError.getStatusCode().value() + ")" :
                    exception instanceof RestClientException ? "FastAPI indisponible" :
                    "Échec de la persistance du profil extrait";
            job.status = "FAILED";
        } finally {
            synchronized (this) {
                activeByHash.remove(job.pdfSha256, job.id);
            }
        }
    }

    static JsonNode analyze(RestClient client, String path, byte[] pdf) {
        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_PDF);
        form.add("file", new HttpEntity<>(new org.springframework.core.io.ByteArrayResource(pdf) {
            @Override public String getFilename() { return "cv.pdf"; }
        }, headers));
        return client.post().uri(path).contentType(MediaType.MULTIPART_FORM_DATA)
                .body(form).retrieve().body(JsonNode.class);
    }

    private static String sha256(byte[] pdf) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(pdf));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 indisponible", error);
        }
    }

    @jakarta.annotation.PreDestroy
    public void shutdown() {
        worker.shutdownNow();
    }

    private static final class Job {
        final UUID id;
        final String pdfSha256;
        volatile String status = "PENDING";
        volatile JsonNode result;
        volatile String error;
        volatile Long candidateId;
        Job(UUID id, String pdfSha256) { this.id = id; this.pdfSha256 = pdfSha256; }
    }
}
