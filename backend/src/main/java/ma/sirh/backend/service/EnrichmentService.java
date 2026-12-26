package ma.sirh.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import ma.sirh.backend.config.EnrichmentException;
import ma.sirh.backend.dto.EnrichmentRequest;
import ma.sirh.backend.dto.EnrichmentRunResponse;
import ma.sirh.backend.repository.CandidateRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Orchestrates LinkedIn profile enrichment via Apify and ingests each profile
 * natively into the V2 normalized schema + pgvector passage index.
 */
@Service
public class EnrichmentService {
    private static final Logger log = LoggerFactory.getLogger(EnrichmentService.class);
    static final int HARD_PROFILE_LIMIT = 400;
    static final int MAX_CONSECUTIVE_FAILURES = 5;

    private final JdbcTemplate jdbc;
    private final ApifyLinkedInClient apify;
    private final AiLinkedInIngestClient ingestor;
    private final EnrichmentWriter writer;
    private final CandidateRepository candidates;
    private final int maxProfiles;
    private final int dailyRuns;
    private final boolean requireEmail;
    private final int retentionMonths;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(
            1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(2), runnable -> {
                Thread thread = new Thread(runnable, "enrichment-worker");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());

    public EnrichmentService(
            JdbcTemplate jdbc,
            ApifyLinkedInClient apify,
            AiLinkedInIngestClient ingestor,
            EnrichmentWriter writer,
            CandidateRepository candidates,
            @Value("${enrichment.max-profiles:350}") int maxProfiles,
            @Value("${enrichment.daily-runs:5}") int dailyRuns,
            @Value("${enrichment.require-email:true}") boolean requireEmail,
            @Value("${enrichment.retention-months:12}") int retentionMonths) {
        this.jdbc = jdbc;
        this.apify = apify;
        this.ingestor = ingestor;
        this.writer = writer;
        this.candidates = candidates;
        this.maxProfiles = Math.max(1, Math.min(maxProfiles, HARD_PROFILE_LIMIT));
        this.dailyRuns = Math.max(1, dailyRuns);
        this.requireEmail = requireEmail;
        this.retentionMonths = Math.max(1, retentionMonths);
    }

    public long start(EnrichmentRequest request, String username) {
        String query = request == null || request.query() == null ? "" : request.query().strip();
        if (query.isEmpty() || query.length() > 300) {
            throw new IllegalArgumentException("Requête requise (1 à 300 caractères)");
        }
        String location = request.location() == null ? "" : request.location().strip();
        if (location.length() > 120) {
            throw new IllegalArgumentException("Localisation trop longue");
        }
        String title = request.currentJobTitle() == null ? "" : request.currentJobTitle().strip();
        if (title.length() > 120) {
            throw new IllegalArgumentException("Intitulé de poste trop long");
        }
        int limit = request.maxProfiles() == null ? 10 : request.maxProfiles();
        if (limit < 1 || limit > maxProfiles) {
            throw new IllegalArgumentException("Nombre de profils invalide (1 à " + maxProfiles + ")");
        }
        apify.ensureCredit(limit);
        Integer today = jdbc.queryForObject(
                "SELECT count(*) FROM enrichment_runs WHERE started_at >= current_date AND provider = 'APIFY'",
                Integer.class);
        if (today != null && today >= dailyRuns) {
            throw new IllegalStateException("Quota quotidien d'enrichissement atteint (" + dailyRuns + ")");
        }

        long id = jdbc.queryForObject("""
                INSERT INTO enrichment_runs(status, provider, search_query, location, requested_profiles, created_by)
                VALUES ('QUEUED', 'APIFY', ?, ?, ?, ?) RETURNING id
                """, Long.class, query, location.isBlank() ? null : location, limit, username);
        try {
            worker.execute(() -> execute(id, query, location, title, limit));
        } catch (RejectedExecutionException busy) {
            markFailed(id, "Un enrichissement est déjà en cours");
            throw new IllegalStateException("Un enrichissement est déjà en cours");
        }
        return id;
    }

    /** Re-imports an existing SIRH enrichment run from its stored Apify dataset without re-scraping. */
    public long replayRun(long sourceRunId, String username) {
        EnrichmentRunResponse source = get(sourceRunId);
        if (source == null) {
            throw new IllegalArgumentException("Run d'enrichissement introuvable");
        }
        if (source.apifyRunId() == null || source.apifyRunId().isBlank()) {
            throw new IllegalArgumentException("Ce run n'a pas d'identifiant Apify réutilisable");
        }
        return startReplay(
                source.apifyRunId(), source.query(), source.location(), source.requestedProfiles(), username);
    }

    /** Re-imports profiles from an existing Apify run ID without triggering a new paid scrape. */
    public long replayApifyRun(String apifyRunId, String username) {
        String cleanId = apifyRunId == null ? "" : apifyRunId.strip();
        if (!cleanId.matches("[A-Za-z0-9_-]{4,64}")) {
            throw new IllegalArgumentException("Identifiant de run Apify invalide");
        }
        return startReplay(cleanId, "Reprise Apify " + cleanId, null, maxProfiles, username);
    }

    private long startReplay(String apifyRunId, String query, String location, int requestedProfiles, String username) {
        long id = jdbc.queryForObject("""
                INSERT INTO enrichment_runs(
                    status, provider, search_query, location, requested_profiles, apify_run_id, cost_usd, created_by)
                VALUES ('QUEUED', 'APIFY_REPLAY', ?, ?, ?, ?, 0, ?) RETURNING id
                """, Long.class, query, location, Math.max(1, requestedProfiles), apifyRunId, username);
        try {
            worker.execute(() -> executeReplay(id, apifyRunId));
        } catch (RejectedExecutionException busy) {
            markFailed(id, "Un enrichissement est déjà en cours");
            throw new IllegalStateException("Un enrichissement est déjà en cours");
        }
        return id;
    }

    void execute(long id, String query, String location, String title, int limit) {
        jdbc.update("UPDATE enrichment_runs SET status='RUNNING' WHERE id=?", id);
        try {
            ApifyLinkedInClient.Start start = apify.start(query, location, title, limit);
            jdbc.update("UPDATE enrichment_runs SET apify_run_id=? WHERE id=?", start.runId(), id);
            ApifyLinkedInClient.Result result = apify.waitForDataset(start.runId(), start.datasetId());
            ingestDataset(id, result, BigDecimal.valueOf(result.costUsd()));
        } catch (EnrichmentException failure) {
            markFailed(id, failure.getMessage());
        } catch (RuntimeException failure) {
            log.warn("Enrichment run {} failed", id, failure);
            markFailed(id, "Import interrompu");
        }
    }

    void executeReplay(long id, String apifyRunId) {
        jdbc.update("UPDATE enrichment_runs SET status='RUNNING' WHERE id=?", id);
        try {
            ApifyLinkedInClient.Result result = apify.fetchRunDataset(apifyRunId);
            ingestDataset(id, result, BigDecimal.ZERO);
        } catch (EnrichmentException | IllegalArgumentException failure) {
            markFailed(id, failure.getMessage());
        } catch (RuntimeException failure) {
            log.warn("Enrichment replay {} failed", id, failure);
            markFailed(id, "Reprise interrompue");
        }
    }

    private void ingestDataset(long id, ApifyLinkedInClient.Result result, BigDecimal recordedCost) {
        int found = result.items().size();
        jdbc.update("UPDATE enrichment_runs SET found_profiles=?, cost_usd=? WHERE id=?", found, recordedCost, id);

        int imported = 0;
        int duplicates = 0;
        int skipped = 0;
        int noEmail = 0;
        int failed = 0;
        int consecutiveFailures = 0;
        boolean aborted = false;
        String lastError = null;

        for (JsonNode profile : result.items()) {
            try {
                String url = linkedinUrl(profile);
                String urn = text(profile, "id");
                if (urn.isBlank()) urn = url;
                if (urn.isBlank()) {
                    skipped++;
                    continue;
                }

                String email = extractEmail(profile);
                if (requireEmail && email.isBlank()) {
                    noEmail++;
                    skipped++;
                    continue;
                }

                String sha = sha256("apify:" + urn);
                if (candidates.findByProviderProfileId(urn).isPresent()
                        || candidates.findByPdfSha256(sha).isPresent()) {
                    duplicates++;
                    continue;
                }

                JsonNode v2Document = ingestor.ingest(profile);
                EnrichmentWriter.Provenance provenance = new EnrichmentWriter.Provenance(
                        UUID.nameUUIDFromBytes(("apify:" + urn).getBytes(StandardCharsets.UTF_8)),
                        sha,
                        url.isBlank() ? null : url,
                        urn,
                        email.isBlank() ? "MISSING" : "DISCOVERED",
                        retentionMonths);
                writer.ingest(provenance, v2Document);
                imported++;
                consecutiveFailures = 0;
            } catch (IllegalArgumentException unexploitable) {
                log.debug("Skipped unexploitable LinkedIn profile in run {}: {}", id, unexploitable.getMessage());
                skipped++;
            } catch (EnrichmentException providerError) {
                failed++;
                consecutiveFailures++;
                lastError = providerError.getMessage();
                log.warn("LinkedIn V2 ingestion failed in run {}: {}", id, providerError.getMessage());
                if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                    aborted = true;
                    break;
                }
            } catch (RuntimeException unexpected) {
                failed++;
                consecutiveFailures++;
                lastError = "Erreur lors de l'enregistrement d'un profil";
                log.warn("Unexpected error ingesting LinkedIn profile in run {}", id, unexpected);
                if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                    aborted = true;
                    break;
                }
            }
        }

        String finalStatus = (aborted || (failed > 0 && imported == 0 && duplicates == 0)) ? "FAILED" : "SUCCEEDED";
        String summaryError = null;
        if (aborted) {
            summaryError = "Arrêt anticipé après " + MAX_CONSECUTIVE_FAILURES
                    + " échecs consécutifs (" + (lastError != null ? lastError : "service indisponible") + ")";
        } else if (failed > 0) {
            summaryError = failed + " profil(s) en erreur" + (lastError != null ? " (" + lastError + ")" : "");
        } else if (found > 0 && imported == 0 && duplicates == 0 && noEmail == found) {
            summaryError = "Aucun profil avec e-mail réel trouvé sur ce lot";
        }

        jdbc.update("""
                UPDATE enrichment_runs
                   SET status=?, found_profiles=?, imported_profiles=?, duplicate_profiles=?,
                       skipped_profiles=?, cost_usd=?, error=?, finished_at=now()
                 WHERE id=?
                """, finalStatus, found, imported, duplicates, skipped, recordedCost, summaryError, id);
    }

    public List<EnrichmentRunResponse> recent() {
        return jdbc.query("""
                SELECT id, status, provider, search_query, location, requested_profiles,
                       found_profiles, imported_profiles, duplicate_profiles, skipped_profiles,
                       cost_usd, apify_run_id, error, started_at, finished_at
                  FROM enrichment_runs
                 ORDER BY started_at DESC
                 LIMIT 20
                """, this::mapRow);
    }

    public EnrichmentRunResponse get(long id) {
        var rows = jdbc.query("""
                SELECT id, status, provider, search_query, location, requested_profiles,
                       found_profiles, imported_profiles, duplicate_profiles, skipped_profiles,
                       cost_usd, apify_run_id, error, started_at, finished_at
                  FROM enrichment_runs
                 WHERE id = ?
                """, this::mapRow, id);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private EnrichmentRunResponse mapRow(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new EnrichmentRunResponse(
                rs.getLong("id"),
                rs.getString("status"),
                rs.getString("provider"),
                rs.getString("search_query"),
                rs.getString("location"),
                rs.getInt("requested_profiles"),
                (Integer) rs.getObject("found_profiles"),
                (Integer) rs.getObject("imported_profiles"),
                (Integer) rs.getObject("duplicate_profiles"),
                (Integer) rs.getObject("skipped_profiles"),
                rs.getBigDecimal("cost_usd"),
                rs.getString("apify_run_id"),
                rs.getString("error"),
                rs.getObject("started_at", OffsetDateTime.class),
                rs.getObject("finished_at", OffsetDateTime.class));
    }

    private void markFailed(long id, String message) {
        jdbc.update("UPDATE enrichment_runs SET status='FAILED', error=?, finished_at=now() WHERE id=?", message, id);
    }

    static String linkedinUrl(JsonNode profile) {
        for (String field : List.of("linkedinUrl", "profileUrl", "url")) {
            String value = text(profile, field);
            if (value.matches("(?i)https?://([a-z]{2,3}\\.)?(www\\.)?linkedin\\.com/.+")) {
                return value;
            }
        }
        String handle = text(profile, "publicIdentifier");
        if (handle.matches("[A-Za-z0-9\\-_%]{3,100}")) {
            return "https://www.linkedin.com/in/" + handle;
        }
        return "";
    }

    static String extractEmail(JsonNode profile) {
        String email = firstEmail(profile.path("emails"));
        if (email.isBlank()) email = text(profile, "email");
        if (email.isBlank()) email = text(profile, "contactEmail");
        return email.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+") ? email : "";
    }

    private static String firstEmail(JsonNode emails) {
        if (emails.isArray()) {
            for (JsonNode entry : emails) {
                String value = entry.isObject() ? text(entry, "email")
                        : entry.isTextual() ? entry.asText("").strip() : "";
                if (!value.isBlank()) return value;
            }
            return "";
        }
        if (emails.isObject()) return text(emails, "email");
        return emails.isTextual() ? emails.asText("").strip() : "";
    }

    private static String text(JsonNode parent, String field) {
        JsonNode value = parent == null ? null : parent.path(field);
        return value == null || value.isNull() || !value.isValueNode() ? "" : value.asText("").strip();
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 indisponible", error);
        }
    }
}
