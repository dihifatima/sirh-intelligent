package ma.sirh.backend.ingestion;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import ma.sirh.backend.shared.CvFactProjection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import static ma.sirh.backend.ingestion.CvFactValidation.optionalText;
import static ma.sirh.backend.ingestion.CvFactValidation.requiredArray;
import static ma.sirh.backend.ingestion.CvFactValidation.requiredObject;
import static ma.sirh.backend.ingestion.CvFactValidation.requiredText;

/**
 * Validates and persists Step 03 normalized V2 CV facts atomically inside the caller's transaction.
 */
@Service
public class CvFactPersistenceService {

    private final JdbcTemplate jdbc;
    private final ObjectMapper canonicalMapper;
    private final CvFactValidation validation;
    private final CvFactWriter writer;

    public CvFactPersistenceService(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.canonicalMapper = mapper.copy().configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
        this.validation = new CvFactValidation(canonicalMapper);
        this.writer = new CvFactWriter(jdbc, canonicalMapper, validation);
    }

    /**
     * Projects normalized V2 facts when {@code profile.extraction_v2} is present.
     * Deliberate V1 profiles (without {@code extraction_v2}) are ignored cleanly.
     */
    public void persistIfV2(long candidateId, JsonNode profile, Set<Integer> validBlockIds) {
        JsonNode extractionV2 = profile.get("extraction_v2");
        if (extractionV2 == null || extractionV2.isNull()) {
            return;
        }
        if (!extractionV2.isObject()) {
            throw new IllegalArgumentException("Objet extraction_v2 invalide");
        }
        String schemaVersion = requiredText(extractionV2, "schema_version", "extraction_v2.schema_version");
        if (!CvFactProjection.SUPPORTED_SCHEMA_VERSION.equals(schemaVersion)) {
            throw new IllegalArgumentException("Version schema_version V2 non supportée");
        }
        String extractionModel = requiredText(extractionV2, "model", "extraction_v2.model");
        JsonNode draft = requiredObject(extractionV2, "draft", "extraction_v2.draft");
        JsonNode normalized = requiredObject(extractionV2, "normalized", "extraction_v2.normalized");

        String normVersion = requiredText(normalized, "version", "extraction_v2.normalized.version");
        if (!CvFactProjection.SUPPORTED_NORMALIZATION_VERSION.equals(normVersion)) {
            throw new IllegalArgumentException("Version de normalisation V2 non supportée");
        }
        String rulesVersion = requiredText(normalized, "rules_version", "extraction_v2.normalized.rules_version");
        if (!CvFactProjection.SUPPORTED_RULES_VERSION.equals(rulesVersion)) {
            throw new IllegalArgumentException("Version de règles V2 non supportée");
        }
        JsonNode issues = requiredArray(normalized, "issues", "extraction_v2.normalized.issues");
        for (int i = 0; i < issues.size(); i++) {
            JsonNode issue = issues.get(i);
            if (!issue.isObject()) {
                throw new IllegalArgumentException("Issue normalisée invalide à l'index " + i);
            }
            requiredText(issue, "code", "normalized.issues[" + i + "].code");
            JsonNode issueRef = issue.get("evidence_ref");
            if (issueRef != null && !issueRef.isNull()) {
                validation.validateRef(issueRef, draft, validBlockIds, "normalized.issues[" + i + "].evidence_ref");
            }
        }

        String fingerprint = computeFingerprint(draft, normalized);
        String approvedLocation = optionalText(profile, "location");

        // 1. Parent fact set
        jdbc.update(
                """
                INSERT INTO cv_fact_sets(
                    candidate_id, schema_version, extraction_model,
                    normalization_version, rules_version, projection_version,
                    source_fingerprint, issues
                ) VALUES (?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb))
                """,
                candidateId,
                schemaVersion,
                extractionModel,
                normVersion,
                rulesVersion,
                CvFactProjection.PROJECTION_VERSION,
                fingerprint,
                validation.toJson(issues));

        // 2. Approved residence (never promote unapproved draft residence!)
        writer.persistResidence(candidateId, normalized.get("residence"), approvedLocation, draft, validBlockIds);

        // 3. Declared titles & derived role signals
        writer.persistRoles(candidateId, requiredArray(normalized, "titles", "normalized.titles"), draft, validBlockIds);

        // 4. Activities (experiences + projects) — returns activity_id -> activity_kind
        Map<String, String> activities = writer.persistActivities(
                candidateId,
                requiredArray(normalized, "experiences", "normalized.experiences"),
                requiredArray(normalized, "projects", "normalized.projects"),
                draft,
                validBlockIds);

        // 5. Skills & occurrences (enforces activity_id & activity_kind ownership)
        writer.persistSkills(
                candidateId,
                requiredArray(normalized, "skills", "normalized.skills"),
                activities,
                draft,
                validBlockIds);

        // 6. Languages
        writer.persistLanguages(
                candidateId,
                requiredArray(normalized, "languages", "normalized.languages"),
                draft,
                validBlockIds);

        // 7. Education
        writer.persistEducation(
                candidateId,
                requiredArray(normalized, "education", "normalized.education"),
                draft,
                validBlockIds);

        // 8. Certifications
        writer.persistCertifications(
                candidateId,
                requiredArray(normalized, "certifications", "normalized.certifications"),
                draft,
                validBlockIds);
    }

    private String computeFingerprint(JsonNode draft, JsonNode normalized) {
        ObjectNode envelope = canonicalMapper.createObjectNode();
        envelope.set("draft", draft);
        envelope.set("normalized", normalized);
        try {
            byte[] bytes = canonicalMapper.writeValueAsBytes(envelope);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (JsonProcessingException | NoSuchAlgorithmException error) {
            throw new IllegalStateException("Impossible de calculer l'empreinte de projection V2", error);
        }
    }

}
