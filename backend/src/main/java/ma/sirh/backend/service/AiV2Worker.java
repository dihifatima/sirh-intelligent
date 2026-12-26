package ma.sirh.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
@EnableScheduling
@ConditionalOnProperty(name = "ai.v2.enabled", havingValue = "true")
class AiV2Worker {
    private static final Logger LOGGER = LoggerFactory.getLogger(AiV2Worker.class);
    private final AiV2Store store;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final RestClient client;
    private final int backfillBatch;

    AiV2Worker(AiV2Store store, JdbcTemplate jdbc, ObjectMapper mapper,
               @Qualifier("cvRestClient") RestClient client,
               @Value("${ai.v2.backfill-batch:0}") int backfillBatch) {
        this.store = store;
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.client = client;
        this.backfillBatch = Math.clamp(backfillBatch, 0, 20);
    }

    @Scheduled(fixedDelayString = "${ai.v2.job-poll-ms:1000}")
    void ingest() {
        AiV2Store.Work work = store.claim();
        if (work == null) return;
        JsonNode result;
        try {
            result = CvJobService.analyze(client, "/v2/analyze-pdf", work.pdf());
        } catch (RestClientException error) {
            String reason = error instanceof RestClientResponseException response
                    ? "Analyse AI V2 refusée (HTTP " + response.getStatusCode().value() + ")"
                    : "Service AI V2 indisponible ou délai dépassé";
            LOGGER.warn("AI V2 analysis failed (jobId={}, reason={})", work.id(), reason);
            store.fail(work, reason);
            return;
        }
        try {
            store.finish(work, result);
        } catch (RuntimeException error) {
            String reason = error instanceof IllegalArgumentException
                    ? "Réponse AI V2 incompatible" : "Échec de la persistance AI V2";
            Throwable cause = error instanceof DataAccessException dataError ? dataError.getMostSpecificCause() : error;
            String sqlState = cause instanceof java.sql.SQLException sqlError ? sqlError.getSQLState() : null;
            LOGGER.warn("AI V2 ingestion failed (jobId={}, type={}, sqlState={})",
                    work.id(), cause.getClass().getSimpleName(), sqlState);
            store.fail(work, reason);
        }
    }

    @Scheduled(fixedDelayString = "${ai.v2.backfill-poll-ms:60000}")
    void backfill() {
        if (backfillBatch == 0) return;
        var rows = jdbc.queryForList("""
            SELECT a.candidate_id, a.blocks::text FROM cv_analyses a
            LEFT JOIN ai_v2.profiles p USING(candidate_id)
            LEFT JOIN ai_v2.backfill_reviews r USING(candidate_id)
            WHERE (p.pipeline_version IS NULL OR p.pipeline_version<>?) AND r.candidate_id IS NULL
            ORDER BY a.candidate_id LIMIT ?
            """, AiV2Store.PIPELINE, backfillBatch);
        for (var row : rows) {
            long id = ((Number) row.get("candidate_id")).longValue();
            try {
                JsonNode result = client.post().uri("/v2/backfill")
                        .body(Map.of("blocks", mapper.readTree((String) row.get("blocks"))))
                        .retrieve().body(JsonNode.class);
                if (result == null) throw new IllegalStateException();
                if ("NEEDS_REVIEW".equals(result.path("status").asText())) {
                    jdbc.update("""
                        INSERT INTO ai_v2.backfill_reviews(candidate_id,reason)
                        VALUES (?,?) ON CONFLICT DO NOTHING
                        """, id, "Extraction structurée à vérifier");
                } else {
                    store.index(id, result);
                }
            } catch (Exception error) {
                LOGGER.warn("AI V2 backfill paused (candidateId={}, type={})", id, error.getClass().getSimpleName());
                return;
            }
        }
    }
}
