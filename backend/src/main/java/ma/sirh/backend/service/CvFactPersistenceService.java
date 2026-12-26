package ma.sirh.backend.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Date;
import java.sql.Types;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Validates and persists Step 03 normalized V2 CV facts atomically inside the caller's transaction.
 */
@Service
public class CvFactPersistenceService {
    public static final String SUPPORTED_SCHEMA_VERSION = "cv_v2.1";
    public static final String SUPPORTED_NORMALIZATION_VERSION = "1";
    public static final String SUPPORTED_RULES_VERSION = "1";
    public static final String PROJECTION_VERSION = "1";

    private static final Set<String> RELATIONSHIPS = Set.of(
            "employment", "internship", "apprenticeship", "freelance", "unknown");
    private static final Set<String> CONTRACT_TYPES = Set.of("cdi", "cdd", "permanent", "fixed_term");
    private static final Set<String> WORK_SCHEDULES = Set.of("full_time", "part_time");
    private static final Set<String> PROJECT_CATEGORIES = Set.of(
            "academic", "personal", "open_source", "professional", "unknown");
    private static final Set<String> DATE_RANGE_STATUSES = Set.of("bounded", "ongoing", "incomplete", "invalid");
    private static final Set<String> DATE_ENDPOINT_STATES = Set.of("exact", "ongoing", "unknown", "invalid");
    private static final Set<String> DATE_PRECISIONS = Set.of("year", "month", "day");
    private static final Set<String> SKILL_CONTEXTS = Set.of(
            "declared_skill", "employment", "internship", "apprenticeship",
            "freelance", "unknown_experience", "project");
    private static final Set<String> CLAIM_FLAGS = Set.of("negated", "aspirational_or_learning");
    private static final Set<String> CEFR_LEVELS = Set.of("A1", "A2", "B1", "B2", "C1", "C2");

    private final JdbcTemplate jdbc;
    private final ObjectMapper canonicalMapper;

    public CvFactPersistenceService(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.canonicalMapper = mapper.copy().configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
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
        if (!SUPPORTED_SCHEMA_VERSION.equals(schemaVersion)) {
            throw new IllegalArgumentException("Version schema_version V2 non supportée");
        }
        String extractionModel = requiredText(extractionV2, "model", "extraction_v2.model");
        JsonNode draft = requiredObject(extractionV2, "draft", "extraction_v2.draft");
        JsonNode normalized = requiredObject(extractionV2, "normalized", "extraction_v2.normalized");

        String normVersion = requiredText(normalized, "version", "extraction_v2.normalized.version");
        if (!SUPPORTED_NORMALIZATION_VERSION.equals(normVersion)) {
            throw new IllegalArgumentException("Version de normalisation V2 non supportée");
        }
        String rulesVersion = requiredText(normalized, "rules_version", "extraction_v2.normalized.rules_version");
        if (!SUPPORTED_RULES_VERSION.equals(rulesVersion)) {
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
                validateRef(issueRef, draft, validBlockIds, "normalized.issues[" + i + "].evidence_ref");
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
                PROJECTION_VERSION,
                fingerprint,
                toJson(issues));

        // 2. Approved residence (never promote unapproved draft residence!)
        persistResidence(candidateId, normalized.get("residence"), approvedLocation, draft, validBlockIds);

        // 3. Declared titles & derived role signals
        persistRoles(candidateId, requiredArray(normalized, "titles", "normalized.titles"), draft, validBlockIds);

        // 4. Activities (experiences + projects) — returns activity_id -> activity_kind
        Map<String, String> activities = persistActivities(
                candidateId,
                requiredArray(normalized, "experiences", "normalized.experiences"),
                requiredArray(normalized, "projects", "normalized.projects"),
                draft,
                validBlockIds);

        // 5. Skills & occurrences (enforces activity_id & activity_kind ownership)
        persistSkills(
                candidateId,
                requiredArray(normalized, "skills", "normalized.skills"),
                activities,
                draft,
                validBlockIds);

        // 6. Languages
        persistLanguages(
                candidateId,
                requiredArray(normalized, "languages", "normalized.languages"),
                draft,
                validBlockIds);

        // 7. Education
        persistEducation(
                candidateId,
                requiredArray(normalized, "education", "normalized.education"),
                draft,
                validBlockIds);

        // 8. Certifications
        persistCertifications(
                candidateId,
                requiredArray(normalized, "certifications", "normalized.certifications"),
                draft,
                validBlockIds);
    }

    private void persistResidence(
            long candidateId,
            JsonNode residence,
            String approvedLocation,
            JsonNode draft,
            Set<Integer> validBlockIds) {
        if (residence == null || residence.isNull()) {
            return;
        }
        if (!residence.isObject()) {
            throw new IllegalArgumentException("Objet normalized.residence invalide");
        }
        if (approvedLocation == null || approvedLocation.isBlank()) {
            throw new IllegalArgumentException("Résidence normalisée refusée sans location approuvée");
        }
        String cityKey = requiredText(residence, "city_key", "normalized.residence.city_key");
        String cityDisplay = requiredText(residence, "city_display", "normalized.residence.city_display");
        Ref cityRef = validateRef(residence.get("city_ref"), draft, validBlockIds, "normalized.residence.city_ref");

        String countryKey = optionalText(residence, "country_key");
        String countryDisplay = optionalText(residence, "country_display");
        JsonNode countryRefNode = residence.get("country_ref");
        Ref countryRef = null;
        if (countryKey != null || countryDisplay != null || (countryRefNode != null && !countryRefNode.isNull())) {
            if (countryKey == null || countryDisplay == null || countryRefNode == null || countryRefNode.isNull()) {
                throw new IllegalArgumentException("Preuve pays incomplète dans normalized.residence");
            }
            countryRef = validateRef(countryRefNode, draft, validBlockIds, "normalized.residence.country_ref");
        }

        jdbc.update(
                """
                INSERT INTO cv_residences(
                    candidate_id, city_key, city_display, city_pointer, city_block_id,
                    country_key, country_display, country_pointer, country_block_id
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                candidateId,
                cityKey,
                cityDisplay,
                cityRef.pointer(),
                cityRef.blockId(),
                countryKey,
                countryDisplay,
                countryRef == null ? null : countryRef.pointer(),
                countryRef == null ? null : countryRef.blockId());
    }

    private void persistRoles(long candidateId, JsonNode titles, JsonNode draft, Set<Integer> validBlockIds) {
        List<Object[]> batch = new ArrayList<>();
        Set<String> seenRoleKeys = new HashSet<>();
        for (int i = 0; i < titles.size(); i++) {
            JsonNode title = titles.get(i);
            String path = "normalized.titles[" + i + "]";
            if (!title.isObject()) {
                throw new IllegalArgumentException("Objet invalide : " + path);
            }
            String recordId = requiredText(title, "id", path + ".id");
            String normalizedText = requiredText(title, "normalized_text", path + ".normalized_text");
            String roleFamily = optionalText(title, "role_family");
            Ref ref = validateRef(title.get("evidence_ref"), draft, validBlockIds, path + ".evidence_ref");
            String declaredRoleKey = roleFamily != null ? roleFamily : "title:" + recordId;
            if (!seenRoleKeys.add("declared_title|" + recordId + "|" + declaredRoleKey)) {
                throw new IllegalArgumentException("Titre dupliqué : " + path);
            }
            batch.add(new Object[]{
                    candidateId, recordId, "declared_title", declaredRoleKey,
                    normalizedText, roleFamily, null, "declared",
                    ref.pointer(), ref.blockId(), "[]"
            });

            JsonNode signals = requiredArray(title, "derived_signals", path + ".derived_signals");
            for (int j = 0; j < signals.size(); j++) {
                JsonNode signal = signals.get(j);
                String sPath = path + ".derived_signals[" + j + "]";
                if (!signal.isObject()) {
                    throw new IllegalArgumentException("Signal invalide : " + sPath);
                }
                String signalKey = requiredText(signal, "signal", sPath + ".signal");
                String ruleId = requiredText(signal, "rule_id", sPath + ".rule_id");
                String assertionLevel = requiredText(signal, "assertion_level", sPath + ".assertion_level");
                if (!"retrieval_signal_only".equals(assertionLevel)) {
                    throw new IllegalArgumentException("Niveau d'assertion invalide : " + sPath);
                }
                JsonNode supporting = requiredArray(signal, "supporting_refs", sPath + ".supporting_refs");
                if (supporting.isEmpty()) {
                    throw new IllegalArgumentException("Signal sans preuve : " + sPath);
                }
                Ref firstSupport = null;
                for (int k = 0; k < supporting.size(); k++) {
                    Ref validated = validateRef(supporting.get(k), draft, validBlockIds, sPath + ".supporting_refs[" + k + "]");
                    if (firstSupport == null) firstSupport = validated;
                }
                if (!seenRoleKeys.add("derived_signal|" + recordId + "|" + signalKey)) {
                    throw new IllegalArgumentException("Signal dérivé dupliqué : " + sPath);
                }
                batch.add(new Object[]{
                        candidateId, recordId, "derived_signal", signalKey,
                        null, roleFamily, ruleId, assertionLevel,
                        firstSupport.pointer(), firstSupport.blockId(), toJson(supporting)
                });
            }
        }
        if (!batch.isEmpty()) {
            jdbc.batchUpdate(
                    """
                    INSERT INTO cv_roles(
                        candidate_id, record_id, origin, role_key, normalized_text,
                        role_family, rule_id, assertion_level,
                        evidence_pointer, evidence_block_id, supporting_refs
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb))
                    """,
                    batch);
        }
    }

    private Map<String, String> persistActivities(
            long candidateId,
            JsonNode experiences,
            JsonNode projects,
            JsonNode draft,
            Set<Integer> validBlockIds) {
        Map<String, String> activityKinds = new HashMap<>();
        List<Object[]> batch = new ArrayList<>();

        for (int i = 0; i < experiences.size(); i++) {
            JsonNode exp = experiences.get(i);
            String path = "normalized.experiences[" + i + "]";
            if (!exp.isObject()) throw new IllegalArgumentException("Objet invalide : " + path);
            String id = requiredText(exp, "id", path + ".id");
            int sectionIndex = requiredNonNegativeInt(exp, "section_index", path + ".section_index");
            String relationship = requiredEnum(exp, "relationship", RELATIONSHIPS, path + ".relationship");
            String contractType = optionalEnum(exp, "contract_type", CONTRACT_TYPES, path + ".contract_type");
            String workSchedule = optionalEnum(exp, "work_schedule", WORK_SCHEDULES, path + ".work_schedule");
            String workCityKey = optionalText(exp, "work_city_key");
            String workCityDisplay = optionalText(exp, "work_city_display");

            if (activityKinds.putIfAbsent(id, "experience") != null) {
                throw new IllegalArgumentException("Identifiant d'activité dupliqué : " + path);
            }

            ObjectNode refs = canonicalMapper.createObjectNode();
            String company = resolveOptionalFactText(exp.get("company_ref"), "company_ref", refs, draft, validBlockIds, path);
            String position = resolveOptionalFactText(exp.get("position_ref"), "position_ref", refs, draft, validBlockIds, path);
            resolveOptionalFactText(exp.get("employment_type_ref"), "employment_type_ref", refs, draft, validBlockIds, path);
            resolveOptionalFactText(exp.get("work_city_ref"), "work_city_ref", refs, draft, validBlockIds, path);
            validateRefArray(exp.get("skill_refs"), "skill_refs", refs, draft, validBlockIds, path);
            validateRefArray(exp.get("responsibility_refs"), "responsibility_refs", refs, draft, validBlockIds, path);

            ParsedRange range = parseAndValidateDateRange(exp.get("date_range"), refs, draft, validBlockIds, path + ".date_range");
            batch.add(new Object[]{
                    candidateId, id, sectionIndex, "experience",
                    relationship, contractType, workSchedule, workCityKey, workCityDisplay,
                    null, company, position,
                    range.status(),
                    range.start().state(), range.start().value(), range.start().precision(),
                    toSqlDate(range.start().earliest()), toSqlDate(range.start().latest()),
                    range.end().state(), range.end().value(), range.end().precision(),
                    toSqlDate(range.end().earliest()), toSqlDate(range.end().latest()),
                    range.issueCodesJson(), toJson(refs)
            });
        }

        for (int i = 0; i < projects.size(); i++) {
            JsonNode proj = projects.get(i);
            String path = "normalized.projects[" + i + "]";
            if (!proj.isObject()) throw new IllegalArgumentException("Objet invalide : " + path);
            String id = requiredText(proj, "id", path + ".id");
            int sectionIndex = requiredNonNegativeInt(proj, "section_index", path + ".section_index");
            String category = requiredEnum(proj, "category", PROJECT_CATEGORIES, path + ".category");

            if (activityKinds.putIfAbsent(id, "project") != null) {
                throw new IllegalArgumentException("Identifiant d'activité dupliqué : " + path);
            }

            ObjectNode refs = canonicalMapper.createObjectNode();
            String projectName = resolveOptionalFactText(proj.get("name_ref"), "name_ref", refs, draft, validBlockIds, path);
            resolveOptionalFactText(proj.get("project_type_ref"), "project_type_ref", refs, draft, validBlockIds, path);
            validateRefArray(proj.get("skill_refs"), "skill_refs", refs, draft, validBlockIds, path);
            validateRefArray(proj.get("activity_refs"), "activity_refs", refs, draft, validBlockIds, path);

            ParsedRange range = parseAndValidateDateRange(proj.get("date_range"), refs, draft, validBlockIds, path + ".date_range");
            batch.add(new Object[]{
                    candidateId, id, sectionIndex, "project",
                    null, null, null, null, null,
                    category, projectName, null,
                    range.status(),
                    range.start().state(), range.start().value(), range.start().precision(),
                    toSqlDate(range.start().earliest()), toSqlDate(range.start().latest()),
                    range.end().state(), range.end().value(), range.end().precision(),
                    toSqlDate(range.end().earliest()), toSqlDate(range.end().latest()),
                    range.issueCodesJson(), toJson(refs)
            });
        }

        if (!batch.isEmpty()) {
            int[] types = {
                    Types.BIGINT, Types.VARCHAR, Types.INTEGER, Types.VARCHAR,
                    Types.VARCHAR, Types.VARCHAR, Types.VARCHAR, Types.VARCHAR, Types.VARCHAR,
                    Types.VARCHAR, Types.VARCHAR, Types.VARCHAR,
                    Types.VARCHAR,
                    Types.VARCHAR, Types.VARCHAR, Types.VARCHAR, Types.DATE, Types.DATE,
                    Types.VARCHAR, Types.VARCHAR, Types.VARCHAR, Types.DATE, Types.DATE,
                    Types.VARCHAR, Types.VARCHAR
            };
            jdbc.batchUpdate(
                    """
                    INSERT INTO cv_activities(
                        candidate_id, activity_id, section_index, activity_kind,
                        relationship, contract_type, work_schedule, work_city_key, work_city_display,
                        project_category, organization_or_project_name, position_text,
                        date_range_status,
                        start_state, start_value, start_precision, start_earliest_day, start_latest_day,
                        end_state, end_value, end_precision, end_earliest_day, end_latest_day,
                        date_issue_codes, evidence_refs
                    ) VALUES (
                        ?, ?, ?, ?,
                        ?, ?, ?, ?, ?,
                        ?, ?, ?,
                        ?,
                        ?, ?, ?, ?, ?,
                        ?, ?, ?, ?, ?,
                        CAST(? AS jsonb), CAST(? AS jsonb)
                    )
                    """,
                    batch,
                    types);
        }
        return activityKinds;
    }

    private void persistSkills(
            long candidateId,
            JsonNode skills,
            Map<String, String> activities,
            JsonNode draft,
            Set<Integer> validBlockIds) {
        List<Object[]> factBatch = new ArrayList<>();
        List<Object[]> occBatch = new ArrayList<>();
        Set<String> seenSkillKeys = new HashSet<>();
        Set<String> seenOccKeys = new HashSet<>();

        for (int i = 0; i < skills.size(); i++) {
            JsonNode skill = skills.get(i);
            String path = "normalized.skills[" + i + "]";
            if (!skill.isObject()) throw new IllegalArgumentException("Objet invalide : " + path);
            String canonicalKey = requiredText(skill, "canonical_key", path + ".canonical_key");
            if (!seenSkillKeys.add(canonicalKey)) {
                throw new IllegalArgumentException("Clé compétence dupliquée : " + path);
            }
            String displayName = requiredText(skill, "display_name", path + ".display_name");
            boolean knownAlias = requiredBoolean(skill, "known_alias", path + ".known_alias");
            boolean declared = requiredBoolean(skill, "declared", path + ".declared");
            boolean needsReview = requiredBoolean(skill, "needs_review", path + ".needs_review");
            JsonNode contexts = requiredArray(skill, "contexts", path + ".contexts");
            for (int c = 0; c < contexts.size(); c++) {
                if (!contexts.get(c).isTextual() || !SKILL_CONTEXTS.contains(contexts.get(c).asText())) {
                    throw new IllegalArgumentException("Contexte de compétence invalide : " + path + ".contexts[" + c + "]");
                }
            }
            factBatch.add(new Object[]{
                    candidateId, canonicalKey, displayName, knownAlias, declared, needsReview, toJson(contexts)
            });

            JsonNode occurrences = requiredArray(skill, "occurrences", path + ".occurrences");
            if (occurrences.isEmpty()) {
                throw new IllegalArgumentException("Compétence sans occurrence : " + path);
            }
            for (int j = 0; j < occurrences.size(); j++) {
                JsonNode occ = occurrences.get(j);
                String oPath = path + ".occurrences[" + j + "]";
                if (!occ.isObject()) throw new IllegalArgumentException("Occurrence invalide : " + oPath);
                String context = requiredEnum(occ, "context", SKILL_CONTEXTS, oPath + ".context");
                String activityId = optionalText(occ, "activity_id");
                String activityKind = null;
                if ("declared_skill".equals(context)) {
                    if (activityId != null) {
                        throw new IllegalArgumentException("Compétence déclarée liée à une activité : " + oPath);
                    }
                } else {
                    if (activityId == null) {
                        throw new IllegalArgumentException("Occurrence d'activité sans activity_id : " + oPath);
                    }
                    String expectedKind = "project".equals(context) ? "project" : "experience";
                    String actualKind = activities.get(activityId);
                    if (actualKind == null) {
                        throw new IllegalArgumentException("Référence d'activité introuvable : " + oPath);
                    }
                    if (!expectedKind.equals(actualKind)) {
                        throw new IllegalArgumentException("Incohérence de type d'activité : " + oPath);
                    }
                    activityKind = actualKind;
                }
                Ref ref = validateRef(occ.get("evidence_ref"), draft, validBlockIds, oPath + ".evidence_ref");
                boolean occReview = requiredBoolean(occ, "needs_review", oPath + ".needs_review");
                String claimFlag = optionalEnum(occ, "claim_flag", CLAIM_FLAGS, oPath + ".claim_flag");

                String dedupKey = canonicalKey + "|" + context + "|" + (activityId == null ? "<null>" : activityId)
                        + "|" + ref.pointer() + "|" + ref.blockId();
                if (!seenOccKeys.add(dedupKey)) {
                    throw new IllegalArgumentException("Occurrence de compétence dupliquée : " + oPath);
                }
                occBatch.add(new Object[]{
                        candidateId, canonicalKey, context, activityId, activityKind,
                        ref.pointer(), ref.blockId(), occReview, claimFlag
                });
            }
        }

        if (!factBatch.isEmpty()) {
            jdbc.batchUpdate(
                    """
                    INSERT INTO cv_skill_facts(
                        candidate_id, canonical_key, display_name, known_alias, declared, needs_review, contexts
                    ) VALUES (?, ?, ?, ?, ?, ?, CAST(? AS jsonb))
                    """,
                    factBatch);
        }
        if (!occBatch.isEmpty()) {
            jdbc.batchUpdate(
                    """
                    INSERT INTO cv_skill_occurrences(
                        candidate_id, canonical_key, context, activity_id, activity_kind,
                        evidence_pointer, evidence_block_id, needs_review, claim_flag
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    occBatch);
        }
    }

    private void persistLanguages(long candidateId, JsonNode languages, JsonNode draft, Set<Integer> validBlockIds) {
        List<Object[]> batch = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        for (int i = 0; i < languages.size(); i++) {
            JsonNode lang = languages.get(i);
            String path = "normalized.languages[" + i + "]";
            if (!lang.isObject()) throw new IllegalArgumentException("Objet invalide : " + path);
            String code = requiredText(lang, "code", path + ".code");
            String displayName = requiredText(lang, "display_name", path + ".display_name");
            boolean knownCode = requiredBoolean(lang, "known_code", path + ".known_code");
            boolean hasConflict = requiredBoolean(lang, "has_conflict", path + ".has_conflict");
            JsonNode occs = requiredArray(lang, "occurrences", path + ".occurrences");
            if (occs.isEmpty()) throw new IllegalArgumentException("Langue sans occurrence : " + path);
            for (int j = 0; j < occs.size(); j++) {
                JsonNode occ = occs.get(j);
                String oPath = path + ".occurrences[" + j + "]";
                if (!occ.isObject()) throw new IllegalArgumentException("Occurrence langue invalide : " + oPath);
                String occId = requiredText(occ, "id", oPath + ".id");
                if (!seenIds.add(occId)) {
                    throw new IllegalArgumentException("Occurrence langue dupliquée : " + oPath);
                }
                String cefr = optionalEnum(occ, "cefr_level", CEFR_LEVELS, oPath + ".cefr_level");
                String descriptive = optionalText(occ, "descriptive_level");
                Ref nameRef = validateRef(occ.get("name_ref"), draft, validBlockIds, oPath + ".name_ref");
                JsonNode levelRefNode = occ.get("level_ref");
                Ref levelRef = (levelRefNode == null || levelRefNode.isNull())
                        ? null
                        : validateRef(levelRefNode, draft, validBlockIds, oPath + ".level_ref");
                batch.add(new Object[]{
                        candidateId, occId, code, displayName, knownCode, cefr, descriptive, hasConflict,
                        nameRef.pointer(), nameRef.blockId(),
                        levelRef == null ? null : levelRef.pointer(),
                        levelRef == null ? null : levelRef.blockId()
                });
            }
        }
        if (!batch.isEmpty()) {
            jdbc.batchUpdate(
                    """
                    INSERT INTO cv_languages(
                        candidate_id, occurrence_id, language_code, display_name, known_code,
                        cefr_level, descriptive_level, has_conflict,
                        name_pointer, name_block_id, level_pointer, level_block_id
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    batch);
        }
    }

    private void persistEducation(long candidateId, JsonNode education, JsonNode draft, Set<Integer> validBlockIds) {
        List<Object[]> batch = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        for (int i = 0; i < education.size(); i++) {
            JsonNode edu = education.get(i);
            String path = "normalized.education[" + i + "]";
            if (!edu.isObject()) throw new IllegalArgumentException("Objet invalide : " + path);
            String recordId = requiredText(edu, "id", path + ".id");
            if (!seenIds.add(recordId)) throw new IllegalArgumentException("Formation dupliquée : " + path);
            int sectionIndex = requiredNonNegativeInt(edu, "section_index", path + ".section_index");
            String qualificationLabel = optionalText(edu, "qualification_label");
            ObjectNode refs = canonicalMapper.createObjectNode();
            resolveOptionalFactText(edu.get("qualification_ref"), "qualification_ref", refs, draft, validBlockIds, path);
            String institution = resolveOptionalFactText(edu.get("institution_ref"), "institution_ref", refs, draft, validBlockIds, path);
            String datesRaw = resolveOptionalFactText(edu.get("dates_ref"), "dates_ref", refs, draft, validBlockIds, path);
            batch.add(new Object[]{
                    candidateId, recordId, sectionIndex, qualificationLabel, institution, datesRaw, toJson(refs)
            });
        }
        if (!batch.isEmpty()) {
            jdbc.batchUpdate(
                    """
                    INSERT INTO cv_education(
                        candidate_id, record_id, section_index,
                        qualification_label, institution_text, dates_raw, evidence_refs
                    ) VALUES (?, ?, ?, ?, ?, ?, CAST(? AS jsonb))
                    """,
                    batch);
        }
    }

    private void persistCertifications(
            long candidateId,
            JsonNode certifications,
            JsonNode draft,
            Set<Integer> validBlockIds) {
        List<Object[]> batch = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        for (int i = 0; i < certifications.size(); i++) {
            JsonNode cert = certifications.get(i);
            String path = "normalized.certifications[" + i + "]";
            if (!cert.isObject()) throw new IllegalArgumentException("Objet invalide : " + path);
            String recordId = requiredText(cert, "id", path + ".id");
            if (!seenIds.add(recordId)) throw new IllegalArgumentException("Certification dupliquée : " + path);
            int sectionIndex = requiredNonNegativeInt(cert, "section_index", path + ".section_index");
            String label = requiredText(cert, "label", path + ".label");
            ObjectNode refs = canonicalMapper.createObjectNode();
            Ref nameRef = validateRef(cert.get("name_ref"), draft, validBlockIds, path + ".name_ref");
            refs.set("name_ref", refNode(nameRef));
            String issuer = resolveOptionalFactText(cert.get("issuer_ref"), "issuer_ref", refs, draft, validBlockIds, path);
            String dateRaw = resolveOptionalFactText(cert.get("date_ref"), "date_ref", refs, draft, validBlockIds, path);
            batch.add(new Object[]{
                    candidateId, recordId, sectionIndex, label, issuer, dateRaw, toJson(refs)
            });
        }
        if (!batch.isEmpty()) {
            jdbc.batchUpdate(
                    """
                    INSERT INTO cv_certifications(
                        candidate_id, record_id, section_index,
                        label, issuer_text, date_raw, evidence_refs
                    ) VALUES (?, ?, ?, ?, ?, ?, CAST(? AS jsonb))
                    """,
                    batch);
        }
    }

    private ParsedRange parseAndValidateDateRange(
            JsonNode dateRange,
            ObjectNode refs,
            JsonNode draft,
            Set<Integer> validBlockIds,
            String path) {
        if (dateRange == null || !dateRange.isObject()) {
            throw new IllegalArgumentException("Plage de dates manquante : " + path);
        }
        String status = requiredEnum(dateRange, "status", DATE_RANGE_STATUSES, path + ".status");
        ParsedEndpoint start = parseEndpoint(dateRange.get("start"), false, "start_ref", refs, draft, validBlockIds, path + ".start");
        ParsedEndpoint end = parseEndpoint(dateRange.get("end"), true, "end_ref", refs, draft, validBlockIds, path + ".end");
        JsonNode issueCodes = requiredArray(dateRange, "issue_codes", path + ".issue_codes");
        for (int i = 0; i < issueCodes.size(); i++) {
            if (!issueCodes.get(i).isTextual()) {
                throw new IllegalArgumentException("Code d'erreur de date invalide : " + path);
            }
        }
        return new ParsedRange(status, start, end, toJson(issueCodes));
    }

    private ParsedEndpoint parseEndpoint(
            JsonNode endpoint,
            boolean isEnd,
            String refKey,
            ObjectNode refs,
            JsonNode draft,
            Set<Integer> validBlockIds,
            String path) {
        if (endpoint == null || !endpoint.isObject()) {
            throw new IllegalArgumentException("Borne de date manquante : " + path);
        }
        String state = requiredEnum(endpoint, "state", DATE_ENDPOINT_STATES, path + ".state");
        if (!isEnd && "ongoing".equals(state)) {
            throw new IllegalArgumentException("Date de début ongoing interdite : " + path);
        }
        String value = optionalText(endpoint, "value");
        String precision = optionalEnum(endpoint, "precision", DATE_PRECISIONS, path + ".precision");
        JsonNode refNode = endpoint.get("evidence_ref");
        if (refNode != null && !refNode.isNull()) {
            Ref ref = validateRef(refNode, draft, validBlockIds, path + ".evidence_ref");
            refs.set(refKey, refNode(ref));
        }

        if ("exact".equals(state)) {
            if (value == null || precision == null) {
                throw new IllegalArgumentException("Date exacte incomplète : " + path);
            }
            LocalDate[] bounds = dayBounds(value, precision, path);
            return new ParsedEndpoint(state, value, precision, bounds[0], bounds[1]);
        }
        if (value != null || precision != null) {
            throw new IllegalArgumentException("Date non-exacte ne doit pas porter value/precision : " + path);
        }
        return new ParsedEndpoint(state, null, null, null, null);
    }

    private static LocalDate[] dayBounds(String value, String precision, String path) {
        try {
            return switch (precision) {
                case "year" -> {
                    if (!value.matches("\\d{4}")) throw new IllegalArgumentException("Format année invalide : " + path);
                    int year = Integer.parseInt(value);
                    yield new LocalDate[]{LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31)};
                }
                case "month" -> {
                    YearMonth ym = YearMonth.parse(value);
                    yield new LocalDate[]{ym.atDay(1), ym.atEndOfMonth()};
                }
                case "day" -> {
                    LocalDate day = LocalDate.parse(value);
                    yield new LocalDate[]{day, day};
                }
                default -> throw new IllegalArgumentException("Précision de date invalide : " + path);
            };
        } catch (DateTimeParseException | NumberFormatException error) {
            throw new IllegalArgumentException("Date calendaire invalide : " + path);
        }
    }

    private String resolveOptionalFactText(
            JsonNode refNode,
            String key,
            ObjectNode refs,
            JsonNode draft,
            Set<Integer> validBlockIds,
            String path) {
        if (refNode == null || refNode.isNull()) {
            return null;
        }
        Ref ref = validateRef(refNode, draft, validBlockIds, path + "." + key);
        refs.set(key, refNode(ref));
        JsonNode target = resolvePointer(draft, ref.pointer(), path + "." + key);
        return optionalText(target, "text");
    }

    private void validateRefArray(
            JsonNode arrayNode,
            String key,
            ObjectNode refs,
            JsonNode draft,
            Set<Integer> validBlockIds,
            String path) {
        if (arrayNode == null || arrayNode.isNull()) return;
        if (!arrayNode.isArray()) {
            throw new IllegalArgumentException("Liste de preuves invalide : " + path + "." + key);
        }
        var out = canonicalMapper.createArrayNode();
        for (int i = 0; i < arrayNode.size(); i++) {
            Ref ref = validateRef(arrayNode.get(i), draft, validBlockIds, path + "." + key + "[" + i + "]");
            out.add(refNode(ref));
        }
        refs.set(key, out);
    }

    private Ref validateRef(JsonNode node, JsonNode draft, Set<Integer> validBlockIds, String path) {
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("Preuve manquante ou invalide : " + path);
        }
        String pointer = requiredText(node, "json_pointer", path + ".json_pointer");
        if (!pointer.startsWith("/")) {
            throw new IllegalArgumentException("Pointeur JSON invalide : " + path);
        }
        JsonNode blockNode = node.get("block_id");
        if (blockNode == null || !blockNode.isInt()) {
            throw new IllegalArgumentException("block_id invalide : " + path);
        }
        int blockId = blockNode.asInt();
        if (blockId < 1 || !validBlockIds.contains(blockId)) {
            throw new IllegalArgumentException("block_id hors analyse : " + path);
        }
        JsonNode resolved = resolvePointer(draft, pointer, path);
        if (!resolved.isObject() || !resolved.path("block_id").isInt() || resolved.path("block_id").asInt() != blockId) {
            throw new IllegalArgumentException("Preuve incohérente avec le draft : " + path);
        }
        return new Ref(pointer, blockId);
    }

    private static JsonNode resolvePointer(JsonNode root, String pointer, String path) {
        JsonNode current = root;
        String[] tokens = pointer.split("/", -1);
        for (int i = 1; i < tokens.length; i++) {
            String token = tokens[i].replace("~1", "/").replace("~0", "~");
            if (current.isArray()) {
                int idx;
                try {
                    idx = Integer.parseInt(token);
                } catch (NumberFormatException error) {
                    throw new IllegalArgumentException("Index JSON pointer invalide : " + path);
                }
                if (idx < 0 || idx >= current.size()) {
                    throw new IllegalArgumentException("Index JSON pointer hors limites : " + path);
                }
                current = current.get(idx);
            } else if (current.isObject()) {
                if (!current.has(token)) {
                    throw new IllegalArgumentException("Chemin JSON pointer introuvable : " + path);
                }
                current = current.get(token);
            } else {
                throw new IllegalArgumentException("Traversée JSON pointer invalide : " + path);
            }
        }
        return current;
    }

    private ObjectNode refNode(Ref ref) {
        ObjectNode node = canonicalMapper.createObjectNode();
        node.put("json_pointer", ref.pointer());
        node.put("block_id", ref.blockId());
        return node;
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

    private String toJson(JsonNode node) {
        try {
            return canonicalMapper.writeValueAsString(node);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Sérialisation JSON impossible", error);
        }
    }

    private static Date toSqlDate(LocalDate value) {
        return value == null ? null : Date.valueOf(value);
    }

    private static JsonNode requiredObject(JsonNode parent, String field, String path) {
        JsonNode value = parent.get(field);
        if (value == null || !value.isObject()) throw new IllegalArgumentException("Objet requis manquant : " + path);
        return value;
    }

    private static JsonNode requiredArray(JsonNode parent, String field, String path) {
        JsonNode value = parent.get(field);
        if (value == null || !value.isArray()) throw new IllegalArgumentException("Liste requise manquante : " + path);
        return value;
    }

    private static String requiredText(JsonNode parent, String field, String path) {
        String value = optionalText(parent, field);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Texte requis manquant : " + path);
        return value;
    }

    private static String optionalText(JsonNode parent, String field) {
        JsonNode value = parent == null ? null : parent.get(field);
        if (value == null || value.isNull()) return null;
        if (!value.isTextual()) throw new IllegalArgumentException("Type texte attendu : " + field);
        return value.asText();
    }

    private static boolean requiredBoolean(JsonNode parent, String field, String path) {
        JsonNode value = parent.get(field);
        if (value == null || !value.isBoolean()) throw new IllegalArgumentException("Booléen requis : " + path);
        return value.asBoolean();
    }

    private static int requiredNonNegativeInt(JsonNode parent, String field, String path) {
        JsonNode value = parent.get(field);
        if (value == null || !value.isInt() || value.asInt() < 0) {
            throw new IllegalArgumentException("Entier >= 0 requis : " + path);
        }
        return value.asInt();
    }

    private static String requiredEnum(JsonNode parent, String field, Set<String> allowed, String path) {
        String value = requiredText(parent, field, path);
        if (!allowed.contains(value)) throw new IllegalArgumentException("Valeur non autorisée : " + path);
        return value;
    }

    private static String optionalEnum(JsonNode parent, String field, Set<String> allowed, String path) {
        String value = optionalText(parent, field);
        if (value == null) return null;
        if (!allowed.contains(value)) throw new IllegalArgumentException("Valeur non autorisée : " + path);
        return value;
    }

    private record Ref(String pointer, int blockId) {}
    private record ParsedEndpoint(String state, String value, String precision, LocalDate earliest, LocalDate latest) {}
    private record ParsedRange(String status, ParsedEndpoint start, ParsedEndpoint end, String issueCodesJson) {}
}
