package ma.sirh.backend.enrichment;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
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

    private final EnrichmentRunRepository runs;
    private final ApifyLinkedInClient apify;
    private final LinkedInProfileIngestor ingestor;
    private final int maxProfiles;
    private final int dailyRuns;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(
            1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(2), runnable -> {
                Thread thread = new Thread(runnable, "enrichment-worker");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());

    public EnrichmentService(
            EnrichmentRunRepository runs,
            ApifyLinkedInClient apify,
            LinkedInProfileIngestor ingestor,
            @Value("${enrichment.max-profiles:350}") int maxProfiles,
            @Value("${enrichment.daily-runs:5}") int dailyRuns) {
        this.runs = runs;
        this.apify = apify;
        this.ingestor = ingestor;
        this.maxProfiles = Math.max(1, Math.min(maxProfiles, HARD_PROFILE_LIMIT));
        this.dailyRuns = Math.max(1, dailyRuns);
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
        Integer today = runs.countToday();
        if (today != null && today >= dailyRuns) {
            throw new IllegalStateException("Quota quotidien d'enrichissement atteint (" + dailyRuns + ")");
        }

        long id = runs.createQueued(query, location, limit, username);
        try {
            worker.execute(() -> execute(id, query, location, title, limit));
        } catch (RejectedExecutionException busy) {
            runs.markFailed(id, "Un enrichissement est déjà en cours");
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
        long id = runs.createReplay(apifyRunId, query, location, requestedProfiles, username);
        try {
            worker.execute(() -> executeReplay(id, apifyRunId));
        } catch (RejectedExecutionException busy) {
            runs.markFailed(id, "Un enrichissement est déjà en cours");
            throw new IllegalStateException("Un enrichissement est déjà en cours");
        }
        return id;
    }

    void execute(long id, String query, String location, String title, int limit) {
        runs.markRunning(id);
        try {
            ApifyLinkedInClient.Start start = apify.start(query, location, title, limit);
            runs.recordApifyRunId(id, start.runId());
            ApifyLinkedInClient.Result result = apify.waitForDataset(start.runId(), start.datasetId());
            ingestDataset(id, result, BigDecimal.valueOf(result.costUsd()));
        } catch (EnrichmentException failure) {
            runs.markFailed(id, failure.getMessage());
        } catch (RuntimeException failure) {
            log.warn("Enrichment run {} failed", id, failure);
            runs.markFailed(id, "Import interrompu");
        }
    }

    void executeReplay(long id, String apifyRunId) {
        runs.markRunning(id);
        try {
            ApifyLinkedInClient.Result result = apify.fetchRunDataset(apifyRunId);
            ingestDataset(id, result, BigDecimal.ZERO);
        } catch (EnrichmentException | IllegalArgumentException failure) {
            runs.markFailed(id, failure.getMessage());
        } catch (RuntimeException failure) {
            log.warn("Enrichment replay {} failed", id, failure);
            runs.markFailed(id, "Reprise interrompue");
        }
    }

    private void ingestDataset(long id, ApifyLinkedInClient.Result result, BigDecimal recordedCost) {
        int found = result.items().size();
        runs.recordDataset(id, found, recordedCost);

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
                switch (ingestor.ingest(profile)) {
                    case IMPORTED -> {
                        imported++;
                        consecutiveFailures = 0;
                    }
                    case DUPLICATE -> duplicates++;
                    case SKIPPED -> skipped++;
                    case MISSING_EMAIL -> {
                        noEmail++;
                        skipped++;
                    }
                }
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

        runs.complete(id, finalStatus, found, imported, duplicates, skipped, recordedCost, summaryError);
    }

    public List<EnrichmentRunResponse> recent() {
        return runs.recent();
    }

    public EnrichmentRunResponse get(long id) {
        return runs.get(id);
    }
}
