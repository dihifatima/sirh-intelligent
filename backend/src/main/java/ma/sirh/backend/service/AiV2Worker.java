package ma.sirh.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.slf4j.LoggerFactory;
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
        try {
            store.finish(work, CvJobService.analyze(client, "/v2/analyze-pdf", work.pdf()));
        } catch (Exception error) {
            store.fail(work);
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
                LoggerFactory.getLogger(AiV2Worker.class).warn("AI V2 backfill paused after a processing error");
                return;
            }
        }
    }
}
