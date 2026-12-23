package ma.sirh.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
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
 * Runs a LinkedIn profile search through the provider and imports every
 * profile as a candidate: deduplicated, indexed and traceable.
 */
@Service
public class EnrichmentService {
    private static final Logger log = LoggerFactory.getLogger(EnrichmentService.class);
    /** Upper bound regardless of configuration, to protect the provider credit. */
    static final int HARD_PROFILE_LIMIT = 400;
    static final int MAX_CONSECUTIVE_FAILURES = 5;

    private final JdbcTemplate jdbc;
    private final ApifyLinkedInClient client;
    private final ApifyProfileMapper mapper;
    private final AiEmbeddingClient embeddings;
    private final EnrichmentWriter writer;
    private final CandidateRepository candidates;
    private final int maxProfiles;
    private final int dailyRuns;
    private final boolean requireEmail;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(
            1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(2), runnable -> {
                Thread thread = new Thread(runnable, "enrichment-worker");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());

    public EnrichmentService(JdbcTemplate jdbc, ApifyLinkedInClient client, ApifyProfileMapper mapper,
                             AiEmbeddingClient embeddings, EnrichmentWriter writer,
                             CandidateRepository candidates,
                             @Value("${enrichment.max-profiles:25}") int maxProfiles,
                             @Value("${enrichment.daily-runs:2}") int dailyRuns,
                             @Value("${enrichment.require-email:true}") boolean requireEmail) {
        this.jdbc = jdbc;
        this.client = client;
        this.mapper = mapper;
        this.embeddings = embeddings;
        this.writer = writer;
        this.candidates = candidates;
        this.maxProfiles = Math.max(1, Math.min(maxProfiles, HARD_PROFILE_LIMIT));
        this.dailyRuns = Math.max(1, dailyRuns);
        this.requireEmail = requireEmail;
    }

    public long start(EnrichmentRequest request, String username) {
        String query = request == null || request.query() == null ? "" : request.query().strip();
        if (query.isEmpty() || query.length() > 300)
            throw new IllegalArgumentException("Requête requise (1 à 300 caractères)");
        String location = request.location() == null ? "" : request.location().strip();
        if (location.length() > 120) throw new IllegalArgumentException("Localisation trop longue");
        String title = request.currentJobTitle() == null ? "" : request.currentJobTitle().strip();
        if (title.length() > 120) throw new IllegalArgumentException("Intitulé de poste trop long");
        int limit = request.maxProfiles() == null ? 10 : request.maxProfiles();
        if (limit < 1 || limit > maxProfiles)
            throw new IllegalArgumentException("Nombre de profils invalide (1 à " + maxProfiles + ")");
        client.ensureCredit(limit);
        Integer today = jdbc.queryForObject(
                "SELECT count(*) FROM enrichment_runs WHERE started_at >= current_date AND provider = 'APIFY'",
                Integer.class);
        if (today != null && today >= dailyRuns)
            throw new IllegalStateException("Quota quotidien d'enrichissement atteint (" + dailyRuns + ")");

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
        return startReplay(source.apifyRunId(), source.query(), source.location(),
                source.requestedProfiles(), username);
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
            ApifyLinkedInClient.Start start = client.start(query, location, title, limit);
            jdbc.update("UPDATE enrichment_runs SET apify_run_id=? WHERE id=?", start.runId(), id);
            ApifyLinkedInClient.Result result = client.waitForDataset(start.runId(), start.datasetId());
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
            ApifyLinkedInClient.Result result = client.fetchRunDataset(apifyRunId);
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
        // Persist scraped volume and billed cost before indexing starts so mid-batch failures never hide them.
        jdbc.update("UPDATE enrichment_runs SET found_profiles=?, cost_usd=? WHERE id=?",
                found, recordedCost, id);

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
                ApifyProfileMapper.Mapped mapped = mapper.map(profile);
                if (requireEmail && !mapped.hasEmail()) {
                    // No real email from the provider: the profile is not stored.
                    noEmail++;
                    continue;
                }
                if (candidates.findByJobId(mapped.jobId()).isPresent()) {
                    duplicates++;
                    continue;
                }
                mapped.attachEmbeddings(embeddings.embed(mapped.passageTexts()));
                writer.ingest(mapped);
                imported++;
                consecutiveFailures = 0;
            } catch (IllegalArgumentException unusable) {
                // One malformed profile must not abort the whole run.
                skipped++;
                log.warn("Profil fournisseur ignoré: {}", unusable.getMessage());
            } catch (EnrichmentException infra) {
                failed++;
                consecutiveFailures++;
                lastError = infra.getMessage();
                log.warn("Enrichment run {}: échec d'indexation d'un profil ({}): {}",
                        id, consecutiveFailures, infra.getMessage());
                if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                    aborted = true;
                    break;
                }
            } catch (RuntimeException unexpected) {
                failed++;
                consecutiveFailures++;
                lastError = "Erreur d'indexation sur un profil";
                log.warn("Enrichment run {}: erreur inattendue sur un profil", id, unexpected);
                if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                    aborted = true;
                    break;
                }
            }
        }

        if (skipped > 0) log.warn("Enrichment run {}: {} profil(s) ignoré(s)", id, skipped);
        if (noEmail > 0) log.info("Enrichment run {}: {} profil(s) sans email, non importés", id, noEmail);
        int totalSkipped = noEmail + skipped + failed;

        if (failed == 0) {
            jdbc.update("""
                    UPDATE enrichment_runs
                       SET status='SUCCEEDED', found_profiles=?, imported_profiles=?, duplicate_profiles=?,
                           skipped_profiles=?, cost_usd=?, finished_at=now()
                     WHERE id=?
                    """, found, imported, duplicates, totalSkipped, recordedCost, id);
            return;
        }
        if (aborted || (imported == 0 && duplicates == 0)) {
            String reason = aborted
                    ? "Indexation interrompue après " + consecutiveFailures + " échecs consécutifs : " + lastError
                    : lastError;
            jdbc.update("""
                    UPDATE enrichment_runs
                       SET status='FAILED', found_profiles=?, imported_profiles=?, duplicate_profiles=?,
                           skipped_profiles=?, cost_usd=?, error=?, finished_at=now()
                     WHERE id=?
                    """, found, imported, duplicates, totalSkipped, recordedCost, truncate(reason), id);
            return;
        }
        String warning = failed + " profil(s) en échec d'indexation (réimportable via replay) : " + lastError;
        jdbc.update("""
                UPDATE enrichment_runs
                   SET status='SUCCEEDED', found_profiles=?, imported_profiles=?, duplicate_profiles=?,
                       skipped_profiles=?, cost_usd=?, error=?, finished_at=now()
                 WHERE id=?
                """, found, imported, duplicates, totalSkipped, recordedCost, truncate(warning), id);
    }

    private void markFailed(long id, String message) {
        jdbc.update("UPDATE enrichment_runs SET status='FAILED', error=?, finished_at=now() WHERE id=?",
                truncate(message), id);
    }

    private static String truncate(String message) {
        if (message == null) return "Import interrompu";
        return message.length() > 400 ? message.substring(0, 400) : message;
    }

    public EnrichmentRunResponse get(long id) {
        List<EnrichmentRunResponse> rows = list("WHERE id = ?", id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public List<EnrichmentRunResponse> recent() {
        return list("", null);
    }

    private List<EnrichmentRunResponse> list(String where, Object parameter) {
        String sql = """
                SELECT id, status, provider, search_query, location, requested_profiles, found_profiles,
                       imported_profiles, duplicate_profiles, skipped_profiles, cost_usd, apify_run_id,
                       error, started_at, finished_at
                  FROM enrichment_runs
                """ + where + " ORDER BY id DESC LIMIT 20";
        List<Object> parameters = new ArrayList<>();
        if (parameter != null) parameters.add(parameter);
        return jdbc.query(sql,
                (row, index) -> new EnrichmentRunResponse(
                        row.getLong("id"),
                        row.getString("status"),
                        row.getString("provider"),
                        row.getString("search_query"),
                        row.getString("location"),
                        row.getInt("requested_profiles"),
                        (Integer) row.getObject("found_profiles"),
                        (Integer) row.getObject("imported_profiles"),
                        (Integer) row.getObject("duplicate_profiles"),
                        (Integer) row.getObject("skipped_profiles"),
                        row.getBigDecimal("cost_usd"),
                        row.getString("apify_run_id"),
                        row.getString("error"),
                        row.getObject("started_at", OffsetDateTime.class),
                        row.getObject("finished_at", OffsetDateTime.class)),
                parameters.toArray());
    }
}
