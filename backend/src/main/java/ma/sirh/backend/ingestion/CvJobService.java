package ma.sirh.backend.ingestion;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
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
import ma.sirh.backend.candidate.CandidateRepository;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Service
public class CvJobService {
    private static final int MAX_STORED_JOBS = 100;
    private final RestClient client;
    private final CandidateImportService importer;
    private final CandidateRepository candidates;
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
        return job == null ? null : new CvJobResponse(id, job.status, job.result, job.error,
                job.candidateId, job.errorCode, job.alreadyImported);
    }

    private void process(Job job, byte[] pdf) {
        job.status = "RUNNING";
        try {
            MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_PDF);
            form.add("file", new HttpEntity<>(new org.springframework.core.io.ByteArrayResource(pdf) {
                @Override public String getFilename() { return "cv.pdf"; }
            }, headers));
            JsonNode result = client.post().uri("/analyze-pdf")
                    .contentType(MediaType.MULTIPART_FORM_DATA).body(form).retrieve().body(JsonNode.class);
            if (result == null || !result.isObject()) {
                fail(job, new Failure("CV_RESPONSE_INVALID", "Réponse du service d’analyse invalide."));
                return;
            }
            job.candidateId = importer.save(job.id, job.pdfSha256, result);
            // Return the clean V2 extraction payload (draft + normalized) by default without echoing vectors.
            JsonNode profile = result.path("profile");
            JsonNode extractionV2 = profile.path("extraction_v2");
            job.result = extractionV2.isObject() ? extractionV2 : profile;
            job.status = "SUCCEEDED";
        } catch (RestClientResponseException error) {
            fail(job, upstreamFailure(error));
        } catch (RestClientException error) {
            fail(job, isTimeout(error)
                    ? new Failure("CV_ANALYSIS_TIMEOUT", "Délai d’analyse du CV dépassé.")
                    : new Failure("CV_SERVICE_UNAVAILABLE", "Service d’analyse indisponible."));
        } catch (DataIntegrityViolationException error) {
            if (!reuseAfterCollision(job, error)) fail(job, PERSISTENCE_FAILURE);
        } catch (RuntimeException error) {
            fail(job, PERSISTENCE_FAILURE);
        } finally {
            synchronized (this) {
                activeByHash.remove(job.pdfSha256, job.id);
            }
        }
    }

    private record Failure(String code, String message) {}

    private static final Failure PERSISTENCE_FAILURE =
            new Failure("CV_PERSISTENCE_FAILED", "Échec de l’enregistrement du profil extrait.");

    private static void fail(Job job, Failure failure) {
        job.errorCode = failure.code();
        job.error = failure.message();
        job.status = "FAILED";
    }

    private static boolean isTimeout(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof SocketTimeoutException || cause instanceof HttpTimeoutException) return true;
        }
        return false;
    }

    private boolean reuseAfterCollision(Job job, DataIntegrityViolationException error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConstraintViolationException violation
                    && "uq_candidates_pdf_sha256".equals(violation.getConstraintName())) {
                try {
                    var existing = candidates.findByPdfSha256(job.pdfSha256);
                    if (existing.isEmpty()) return false;
                    job.candidateId = existing.get().id;
                    job.alreadyImported = true;
                    job.status = "SUCCEEDED";
                    return true;
                } catch (RuntimeException lookupFailed) {
                    return false;
                }
            }
        }
        return false;
    }

    private static Failure upstreamFailure(RestClientResponseException response) {
        String code = "";
        try {
            JsonNode body = response.getResponseBodyAs(JsonNode.class);
            if (body != null) code = body.path("detail").path("code").asText("");
        } catch (RuntimeException invalidBody) {
            // Older or unavailable services may return a non-JSON error.
        }
        return switch (code) {
            case "PDF_TOO_LARGE" -> new Failure(code, "Le PDF dépasse 10 Mo.");
            case "PDF_TOO_MANY_PAGES" -> new Failure(code, "Le PDF dépasse 10 pages.");
            case "PDF_TOO_MUCH_TEXT" -> new Failure(code, "Le PDF dépasse 24 000 caractères extraits.");
            case "PDF_REQUIRED" -> new Failure(code, "Choisissez un fichier PDF.");
            case "PDF_INVALID" -> new Failure(code, "Le PDF est illisible ou corrompu.");
            case "PDF_ENCRYPTED" -> new Failure(code, "Retirez le mot de passe du PDF avant de l’importer.");
            case "PDF_NO_TEXT" -> new Failure(code, "Le PDF ne contient aucun texte extractible.");
            case "PDF_CONVERSION_FAILED" -> new Failure(code, "La conversion du PDF a échoué.");
            case "CV_NO_INDEXABLE_CONTENT" -> new Failure(code, "Aucun passage d’expérience, de projet ou de compétences n’a été identifié.");
            case "CV_CONFIGURATION_FAILED" -> new Failure(code, "Service d’analyse indisponible.");
            case "CV_PROVIDER_UNAVAILABLE" -> new Failure(code, "Le fournisseur d’extraction est indisponible.");
            case "CV_EXTRACTION_FAILED" -> new Failure(code, "L’extraction du CV ou la validation des preuves a échoué.");
            case "CV_EMBEDDING_FAILED" -> new Failure(code, "L’indexation du CV a échoué.");
            default -> new Failure("CV_UPSTREAM_FAILED", "Le service d’analyse a refusé l’extraction.");
        };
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
        volatile String errorCode;
        volatile Long candidateId;
        volatile boolean alreadyImported;
        Job(UUID id, String pdfSha256) { this.id = id; this.pdfSha256 = pdfSha256; }
    }
}
