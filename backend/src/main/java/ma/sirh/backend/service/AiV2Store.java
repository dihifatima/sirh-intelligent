package ma.sirh.backend.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import ma.sirh.backend.dto.CvJobResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@ConditionalOnProperty(name = "ai.v2.enabled", havingValue = "true")
public class AiV2Store {
    static final String PIPELINE = "ai-v2.1";
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final CandidateImportService legacy;
    private final AiV2CandidateDetails details;

    AiV2Store(JdbcTemplate jdbc, ObjectMapper mapper, CandidateImportService legacy) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.legacy = legacy;
        this.details = new AiV2CandidateDetails(jdbc);
    }

    @Transactional
    public CvJobService.Submission submit(String hash, byte[] pdf) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", rs -> {}, hash);
        var ready = jdbc.query("""
            SELECT c.id FROM candidates c JOIN ai_v2.profiles p ON p.candidate_id=c.id
            WHERE c.pdf_sha256=? AND p.pipeline_version=?
            """, (rs, number) -> rs.getLong(1), hash, PIPELINE);
        if (!ready.isEmpty()) return new CvJobService.Submission(null, ready.getFirst(), true);
        var active = jdbc.query("""
            SELECT id FROM ai_v2.cv_jobs WHERE sha256=? AND pipeline_version=? AND state <> 'FAILED'
            """, (rs, number) -> rs.getObject(1, UUID.class), hash, PIPELINE);
        if (!active.isEmpty()) return new CvJobService.Submission(active.getFirst(), null, true);
        UUID id = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO ai_v2.cv_jobs(id, sha256, pipeline_version, pdf, state) VALUES (?,?,?,?,'PENDING')
            """, id, hash, PIPELINE, pdf);
        return new CvJobService.Submission(id, null, false);
    }

    CvJobResponse get(UUID id) {
        return jdbc.query("""
            SELECT j.id, j.state, j.reason, j.candidate_id, a.profile::text
            FROM ai_v2.cv_jobs j LEFT JOIN cv_analyses a ON a.candidate_id=j.candidate_id WHERE j.id=?
            """, (rs, index) -> new CvJobResponse(id, switch (rs.getString("state")) {
                case "PROCESSING" -> "RUNNING";
                case "DONE" -> "SUCCEEDED";
                default -> rs.getString("state");
            }, rs.getString("profile") == null ? null : parse(rs.getString("profile")), rs.getString("reason"),
                    (Long) rs.getObject("candidate_id")), id).stream().findFirst().orElse(null);
    }

    record Work(UUID id, String hash, UUID token, byte[] pdf) {}

    @Transactional
    public Work claim() {
        jdbc.update("""
            UPDATE ai_v2.cv_jobs SET state='FAILED', pdf=NULL, reason='Traitement interrompu',
                lease_until=NULL, lease_token=NULL, updated_at=now()
            WHERE state='PROCESSING' AND attempts>=3 AND lease_until<now()
            """);
        UUID token = UUID.randomUUID();
        return jdbc.query("""
            WITH next_job AS (
                SELECT id FROM ai_v2.cv_jobs WHERE pipeline_version=? AND attempts<3
                  AND (state='PENDING' OR (state='PROCESSING' AND lease_until<now()))
                ORDER BY created_at FOR UPDATE SKIP LOCKED LIMIT 1
            )
            UPDATE ai_v2.cv_jobs j SET state='PROCESSING', attempts=attempts+1, lease_token=?,
                lease_until=now()+interval '30 minutes', updated_at=now()
            FROM next_job n WHERE j.id=n.id RETURNING j.id, j.sha256, j.pdf
            """, (rs, index) -> new Work(rs.getObject(1, UUID.class), rs.getString(2), token, rs.getBytes(3)),
                PIPELINE, token).stream().findFirst().orElse(null);
    }

    @Transactional
    public void finish(Work job, JsonNode result) {
        if (result == null || !PIPELINE.equals(result.path("pipeline_version").asText()))
            throw new IllegalArgumentException("Version AI V2 incompatible");
        if (jdbc.query("""
            SELECT id FROM ai_v2.cv_jobs WHERE id=? AND state='PROCESSING' AND lease_token=? FOR UPDATE
            """, (rs, index) -> rs.getObject(1), job.id(), job.token()).isEmpty()) return;
        if ("NEEDS_REVIEW".equals(result.path("status").asText())) {
            jdbc.update("""
                UPDATE ai_v2.cv_jobs SET state='NEEDS_REVIEW', pdf=NULL, lease_until=NULL, lease_token=NULL,
                    reason='CV à vérifier', updated_at=now() WHERE id=?
                """, job.id());
            return;
        }
        if (!"DONE".equals(result.path("status").asText()) || !result.path("passages").isArray())
            throw new IllegalArgumentException("Réponse AI V2 invalide");
        var ids = jdbc.query("SELECT id FROM candidates WHERE pdf_sha256=?",
                (rs, index) -> rs.getLong(1), job.hash());
        long candidateId;
        if (ids.isEmpty() && result.path("passages").isEmpty()) {
            candidateId = saveWithoutPassages(job, result);
        } else {
            candidateId = ids.isEmpty() ? legacy.save(job.id(), job.hash(), result) : ids.getFirst();
        }
        index(candidateId, result);
        jdbc.update("""
            UPDATE ai_v2.cv_jobs SET state='DONE', candidate_id=?, pdf=NULL, lease_until=NULL,
                lease_token=NULL, updated_at=now() WHERE id=?
            """, candidateId, job.id());
    }

    private long saveWithoutPassages(Work job, JsonNode result) {
        JsonNode identity = result.path("profile");
        Long id = jdbc.queryForObject("""
            INSERT INTO candidates(job_id,pdf_sha256,full_name,email,phone,city)
            VALUES (?,?,?,?,?,?) RETURNING id
            """, Long.class, job.id(), job.hash(), identity.path("name").asText(null), identity.path("email").asText(null),
                identity.path("phone").asText(null), identity.path("location").asText(null));
        jdbc.update("""
            INSERT INTO cv_analyses(candidate_id,profile,blocks,embedding_model,embedding_dimensions)
            VALUES (?,?::jsonb,?::jsonb,?,4096)
            """, id, identity.toString(), result.path("blocks").toString(), CandidateImportService.EMBEDDING_MODEL);
        return id;
    }

    @Transactional
    public void index(long id, JsonNode result) {
        if (!PIPELINE.equals(result.path("pipeline_version").asText())
                || !"DONE".equals(result.path("status").asText())
                || !CandidateImportService.EMBEDDING_MODEL.equals(result.path("embedding_model").asText())
                || result.path("embedding_dimensions").asInt() != CandidateImportService.DIMENSIONS
                || !result.path("structured_profile").isObject() || !result.path("profile").isObject()
                || !result.path("derived").isObject() || !result.path("blocks").isArray()
                || !result.path("experiences").isArray() || !result.path("entities").isArray())
            throw new IllegalArgumentException("Représentation AI V2 incompatible");
        jdbc.query("SELECT id FROM candidates WHERE id=? FOR UPDATE", rs -> {}, id);
        JsonNode derived = result.path("derived");
        jdbc.update("""
            INSERT INTO ai_v2.profiles(candidate_id,profile,blocks,legacy_projection,derived,search_text,profile_embedding,pipeline_version,
                rules_version,prompt_version,extraction_model,embedding_model)
            VALUES (?,?::jsonb,?::jsonb,?::jsonb,?::jsonb,to_tsvector('simple',?),?::vector,?,?,?,?,?)
            ON CONFLICT(candidate_id) DO UPDATE SET profile=excluded.profile,blocks=excluded.blocks,
                legacy_projection=excluded.legacy_projection,derived=excluded.derived,
                search_text=excluded.search_text,profile_embedding=excluded.profile_embedding,
                pipeline_version=excluded.pipeline_version,rules_version=excluded.rules_version,
                prompt_version=excluded.prompt_version,extraction_model=excluded.extraction_model,
                embedding_model=excluded.embedding_model,indexed_at=now()
            """, id, result.path("structured_profile").toString(), result.path("blocks").toString(),
                result.path("profile").toString(), derived.toString(), result.path("search_text").asText(),
                CandidateImportService.vector(result.path("profile_embedding")), PIPELINE,
                derived.path("rules_version").asText(), result.path("prompt_version").asText(),
                result.path("extraction_model").asText(), CandidateImportService.EMBEDDING_MODEL);
        jdbc.update("DELETE FROM ai_v2.experiences WHERE candidate_id=?", id);
        int ordinal = 0;
        for (JsonNode experience : result.path("experiences"))
            jdbc.update("""
                INSERT INTO ai_v2.experiences(candidate_id,ordinal,experience,embedding)
                VALUES (?,?,?::jsonb,?::vector)
                """, id, ordinal++, experience.path("experience").toString(),
                    CandidateImportService.vector(experience.path("embedding")));
        jdbc.update("DELETE FROM ai_v2.entity_links WHERE candidate_id=? AND method <> 'human'", id);
        for (JsonNode entity : result.path("entities")) saveLink(id, entity);
        details.addMissingFacts(id, result);
    }

    private void saveLink(long candidateId, JsonNode link) {
        String kind = link.path("kind").asText();
        String raw = link.path("raw").asText();
        String rawKey = link.path("raw_key").asText();
        String canonicalKey = link.path("key").asText(null);
        List<Long> existing = jdbc.query("""
            SELECT DISTINCT e.id FROM ai_v2.entities e LEFT JOIN ai_v2.aliases a ON a.entity_id=e.id
            WHERE e.kind=? AND (e.canonical_key=? OR a.alias_key=? OR a.alias_key=?)
            """, (rs, index) -> rs.getLong(1), kind, canonicalKey, rawKey, canonicalKey);
        Long entityId = null;
        String method = link.path("method").asText();
        Double confidence = link.path("confidence").isNumber() ? link.path("confidence").doubleValue() : null;
        if (existing.size() == 1 && (!"review".equals(method) || jdbc.query("""
            SELECT 1 FROM ai_v2.entity_links WHERE entity_id=? AND kind=? AND raw_key=? AND method='human'
            """, (rs, index) -> rs.getInt(1), existing.getFirst(), kind, rawKey).size() > 0)) {
            entityId = existing.getFirst();
            method = "alias";
            confidence = 1.0;
        } else if (existing.isEmpty() && canonicalKey != null) {
            entityId = jdbc.queryForObject("""
                INSERT INTO ai_v2.entities(kind,canonical_key,label) VALUES (?,?,?)
                ON CONFLICT(kind,canonical_key) DO UPDATE SET label=ai_v2.entities.label RETURNING id
                """, Long.class, kind, canonicalKey, link.path("canonical").asText());
        }
        if (entityId != null) {
            jdbc.update("INSERT INTO ai_v2.aliases VALUES (?,?,?) ON CONFLICT DO NOTHING", entityId, raw, rawKey);
        } else {
            method = "review";
            confidence = null;
        }
        jdbc.update("""
            INSERT INTO ai_v2.entity_links(candidate_id,entity_id,kind,raw_label,raw_key,provenance,method,confidence,suggestions)
            SELECT ?,?,?,?,?,?::jsonb,?,?,?::jsonb WHERE NOT EXISTS (
                SELECT FROM ai_v2.entity_links WHERE candidate_id=? AND kind=? AND raw_label=? AND method='human'
            )
            """, candidateId, entityId, kind, raw, rawKey, link.path("provenance").toString(), method, confidence,
                link.path("candidates").toString(), candidateId, kind, raw);
    }

    void fail(Work job, String reason) {
        jdbc.update("""
            UPDATE ai_v2.cv_jobs SET state='FAILED',pdf=NULL,reason=?,
                lease_until=NULL,lease_token=NULL,updated_at=now() WHERE id=? AND lease_token=?
            """, reason, job.id(), job.token());
    }

    private JsonNode parse(String json) {
        try { return mapper.readTree(json); }
        catch (JsonProcessingException error) { throw new IllegalStateException("Profil historique invalide"); }
    }
}
