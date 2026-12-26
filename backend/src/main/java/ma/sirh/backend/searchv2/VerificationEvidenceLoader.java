package ma.sirh.backend.searchv2;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import ma.sirh.backend.service.CvFactPersistenceService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Bounded, read-only batched PostgreSQL evidence loader for STEP 08 verification.
 *
 * <p>Executes a single batched {@code WHERE c.id = ANY(:ids)} query strictly BEFORE any
 * FastAPI/OpenRouter network call (no DB transaction held during network I/O and zero
 * N+1 per-candidate queries). Rechecks candidate authorization, existence, stored analysis
 * versions, and source fingerprint freshness (V37).</p>
 */
@Component
public class VerificationEvidenceLoader {
    private final ObjectProvider<NamedParameterJdbcTemplate> jdbcProvider;
    private final ObjectMapper mapper;
    private final ObjectMapper canonicalMapper;

    public VerificationEvidenceLoader(
            ObjectProvider<NamedParameterJdbcTemplate> jdbcProvider,
            ObjectMapper mapper) {
        this.jdbcProvider = jdbcProvider;
        this.mapper = mapper;
        this.canonicalMapper = mapper.copy().configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
    }

    public enum LoadStatus {
        LOADED,
        NOT_FOUND,
        UNAUTHORIZED,
        STALE_REVISION,
        NO_ANALYSIS
    }

    public record LoadedCandidateEvidence(
            long candidateId,
            LoadStatus status,
            String candidateName,
            String candidateCity,
            JsonNode profile,
            JsonNode blocks,
            boolean factsReliable,
            boolean factsMissing,
            String actualFingerprint) {}

    public record BatchLoadResult(
            Map<Long, LoadedCandidateEvidence> byCandidateId,
            int executedSqlStatements) {}

    /**
     * Load all selected candidates in one batched read-only query.
     * Inaccessible candidates are NEVER queried or returned with any private data.
     */
    @Transactional(readOnly = true, timeout = 15)
    public BatchLoadResult loadBatch(
            List<Long> candidateIds,
            Set<Long> authorizedCandidateIds,
            Map<Long, String> expectedFingerprints) {
        Map<Long, LoadedCandidateEvidence> results = new LinkedHashMap<>();
        if (candidateIds == null || candidateIds.isEmpty()) {
            return new BatchLoadResult(Map.of(), 0);
        }

        List<Long> queryIds = new java.util.ArrayList<>(candidateIds.size());
        for (Long id : candidateIds) {
            if (id == null) {
                continue;
            }
            if (authorizedCandidateIds != null && !authorizedCandidateIds.contains(id)) {
                results.put(id, new LoadedCandidateEvidence(
                        id, LoadStatus.UNAUTHORIZED, null, null, null, null, false, true, null));
            } else if (!results.containsKey(id)) {
                queryIds.add(id);
            }
        }

        if (queryIds.isEmpty()) {
            return new BatchLoadResult(Map.copyOf(results), 0);
        }

        NamedParameterJdbcTemplate jdbc = jdbcProvider.getIfAvailable();
        if (jdbc == null) {
            throw new IllegalStateException("PostgreSQL NamedParameterJdbcTemplate is not configured");
        }

        MapSqlParameterSource params = new MapSqlParameterSource();
        params.addValue("ids", queryIds.toArray(Long[]::new));

        String sql = """
                SELECT
                    c.id,
                    c.full_name,
                    c.city,
                    a.profile::text AS profile_json,
                    a.blocks::text AS blocks_json,
                    fs.schema_version,
                    fs.normalization_version,
                    fs.rules_version,
                    fs.projection_version,
                    fs.source_fingerprint
                FROM candidates c
                LEFT JOIN cv_analyses a ON a.candidate_id = c.id
                LEFT JOIN cv_fact_sets fs ON fs.candidate_id = c.id
                WHERE c.id = ANY(:ids)
                """;

        Map<Long, DbRow> found = new LinkedHashMap<>();
        jdbc.query(sql, params, rs -> {
            long id = rs.getLong("id");
            found.put(id, new DbRow(
                    id,
                    rs.getString("full_name"),
                    rs.getString("city"),
                    rs.getString("profile_json"),
                    rs.getString("blocks_json"),
                    rs.getString("schema_version"),
                    rs.getString("normalization_version"),
                    rs.getString("rules_version"),
                    rs.getString("projection_version"),
                    rs.getString("source_fingerprint")));
        });

        for (Long id : queryIds) {
            DbRow row = found.get(id);
            if (row == null) {
                results.put(id, new LoadedCandidateEvidence(
                        id, LoadStatus.NOT_FOUND, null, null, null, null, false, true, null));
                continue;
            }
            if (row.profileJson() == null || row.profileJson().isBlank()) {
                results.put(id, new LoadedCandidateEvidence(
                        id, LoadStatus.NO_ANALYSIS, row.fullName(), row.city(),
                        mapper.createObjectNode(), mapper.createArrayNode(), false, true, null));
                continue;
            }

            JsonNode profile = parseJson(row.profileJson(), true);
            JsonNode blocks = row.blocksJson() == null || row.blocksJson().isBlank()
                    ? mapper.createArrayNode()
                    : parseJson(row.blocksJson(), false);

            String computedProfileFp = computeProfileRevisionFingerprint(profile);
            boolean factsMissing = row.sourceFingerprint() == null || row.sourceFingerprint().isBlank();
            boolean versionMatches = !factsMissing
                    && CvFactPersistenceService.SUPPORTED_SCHEMA_VERSION.equals(row.schemaVersion())
                    && CvFactPersistenceService.SUPPORTED_NORMALIZATION_VERSION.equals(row.normalizationVersion())
                    && CvFactPersistenceService.SUPPORTED_RULES_VERSION.equals(row.rulesVersion())
                    && CvFactPersistenceService.PROJECTION_VERSION.equals(row.projectionVersion());

            // Check internal drift between cv_analyses.profile.extraction_v2 and cv_fact_sets.source_fingerprint
            String v2Fp = computeV2ExtractionFingerprint(profile);
            boolean fingerprintAligned = !factsMissing
                    && (v2Fp == null || v2Fp.equals(row.sourceFingerprint()));
            boolean factsReliable = versionMatches && fingerprintAligned;

            String actualRevisionFp = v2Fp != null ? v2Fp : computedProfileFp;
            String expectedFp = expectedFingerprints == null ? null : expectedFingerprints.get(id);
            if (expectedFp != null && !expectedFp.equals(actualRevisionFp)) {
                // Candidate CV changed since Step 07 shortlist — never bind stale rank/evidence (V37)!
                results.put(id, new LoadedCandidateEvidence(
                        id, LoadStatus.STALE_REVISION, null, null, null, null, false, factsMissing, actualRevisionFp));
                continue;
            }

            results.put(id, new LoadedCandidateEvidence(
                    id, LoadStatus.LOADED, row.fullName(), row.city(),
                    profile, blocks, factsReliable, factsMissing, actualRevisionFp));
        }

        return new BatchLoadResult(Map.copyOf(results), 1);
    }

    /**
     * Helper to capture current revision fingerprints for a shortlist snapshot so callers
     * can detect CV modifications between Step 07 retrieval and Step 08 verification (V37).
     */
    @Transactional(readOnly = true, timeout = 15)
    public Map<Long, String> captureFingerprints(Collection<Long> candidateIds) {
        if (candidateIds == null || candidateIds.isEmpty()) {
            return Map.of();
        }
        NamedParameterJdbcTemplate jdbc = jdbcProvider.getIfAvailable();
        if (jdbc == null) {
            return Map.of();
        }
        Long[] arr = candidateIds.stream().distinct().toArray(Long[]::new);
        MapSqlParameterSource params = new MapSqlParameterSource("ids", arr);
        Map<Long, String> out = new LinkedHashMap<>();
        jdbc.query(
                """
                SELECT a.candidate_id, a.profile::text AS profile_json, fs.source_fingerprint
                FROM cv_analyses a
                LEFT JOIN cv_fact_sets fs ON fs.candidate_id = a.candidate_id
                WHERE a.candidate_id = ANY(:ids)
                """,
                params,
                rs -> {
                    long id = rs.getLong("candidate_id");
                    JsonNode profile = parseJson(rs.getString("profile_json"), true);
                    String v2Fp = computeV2ExtractionFingerprint(profile);
                    out.put(id, v2Fp != null ? v2Fp : computeProfileRevisionFingerprint(profile));
                });
        return Map.copyOf(out);
    }

    public String computeV2ExtractionFingerprint(JsonNode profile) {
        if (profile == null || !profile.isObject()) {
            return null;
        }
        JsonNode ext = profile.get("extraction_v2");
        if (ext == null || !ext.isObject()) {
            return null;
        }
        JsonNode draft = ext.get("draft");
        JsonNode normalized = ext.get("normalized");
        if (draft == null || !draft.isObject() || normalized == null || !normalized.isObject()) {
            return null;
        }
        ObjectNode envelope = canonicalMapper.createObjectNode();
        envelope.set("draft", draft);
        envelope.set("normalized", normalized);
        return sha256Canonical(envelope);
    }

    public String computeProfileRevisionFingerprint(JsonNode profile) {
        return sha256Canonical(profile == null ? mapper.createObjectNode() : profile);
    }

    private String sha256Canonical(JsonNode node) {
        try {
            byte[] bytes = canonicalMapper.writeValueAsBytes(node);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (JsonProcessingException | NoSuchAlgorithmException error) {
            throw new IllegalStateException("Failed to compute canonical revision fingerprint", error);
        }
    }

    private JsonNode parseJson(String raw, boolean expectObject) {
        try {
            JsonNode parsed = mapper.readTree(raw);
            if (expectObject && (parsed == null || !parsed.isObject())) {
                return mapper.createObjectNode();
            }
            if (!expectObject && (parsed == null || !parsed.isArray())) {
                return mapper.createArrayNode();
            }
            return parsed;
        } catch (JsonProcessingException error) {
            return expectObject ? mapper.createObjectNode() : mapper.createArrayNode();
        }
    }

    private record DbRow(
            long id,
            String fullName,
            String city,
            String profileJson,
            String blocksJson,
            String schemaVersion,
            String normalizationVersion,
            String rulesVersion,
            String projectionVersion,
            String sourceFingerprint) {}
}
