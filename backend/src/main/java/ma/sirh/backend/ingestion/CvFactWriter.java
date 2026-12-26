package ma.sirh.backend.ingestion;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.Date;
import java.sql.Types;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import ma.sirh.backend.ingestion.CvFactValidation.ParsedRange;
import ma.sirh.backend.ingestion.CvFactValidation.Ref;
import org.springframework.jdbc.core.JdbcTemplate;

import static ma.sirh.backend.ingestion.CvFactValidation.optionalEnum;
import static ma.sirh.backend.ingestion.CvFactValidation.optionalText;
import static ma.sirh.backend.ingestion.CvFactValidation.requiredArray;
import static ma.sirh.backend.ingestion.CvFactValidation.requiredBoolean;
import static ma.sirh.backend.ingestion.CvFactValidation.requiredEnum;
import static ma.sirh.backend.ingestion.CvFactValidation.requiredNonNegativeInt;
import static ma.sirh.backend.ingestion.CvFactValidation.requiredText;

/** Writes validated V2 fact rows using the importer's existing transaction. */
final class CvFactWriter {
    private static final Set<String> RELATIONSHIPS = Set.of(
            "employment", "internship", "apprenticeship", "freelance", "unknown");
    private static final Set<String> CONTRACT_TYPES = Set.of("cdi", "cdd", "permanent", "fixed_term");
    private static final Set<String> WORK_SCHEDULES = Set.of("full_time", "part_time");
    private static final Set<String> PROJECT_CATEGORIES = Set.of(
            "academic", "personal", "open_source", "professional", "unknown");
    private static final Set<String> SKILL_CONTEXTS = Set.of(
            "declared_skill", "employment", "internship", "apprenticeship",
            "freelance", "unknown_experience", "project");
    private static final Set<String> CLAIM_FLAGS = Set.of("negated", "aspirational_or_learning");
    private static final Set<String> CEFR_LEVELS = Set.of("A1", "A2", "B1", "B2", "C1", "C2");

    private final JdbcTemplate jdbc;
    private final ObjectMapper canonicalMapper;
    private final CvFactValidation validation;

    CvFactWriter(JdbcTemplate jdbc, ObjectMapper canonicalMapper, CvFactValidation validation) {
        this.jdbc = jdbc;
        this.canonicalMapper = canonicalMapper;
        this.validation = validation;
    }

    void persistResidence(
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
        Ref cityRef = validation.validateRef(residence.get("city_ref"), draft, validBlockIds, "normalized.residence.city_ref");

        String countryKey = optionalText(residence, "country_key");
        String countryDisplay = optionalText(residence, "country_display");
        JsonNode countryRefNode = residence.get("country_ref");
        Ref countryRef = null;
        if (countryKey != null || countryDisplay != null || (countryRefNode != null && !countryRefNode.isNull())) {
            if (countryKey == null || countryDisplay == null || countryRefNode == null || countryRefNode.isNull()) {
                throw new IllegalArgumentException("Preuve pays incomplète dans normalized.residence");
            }
            countryRef = validation.validateRef(countryRefNode, draft, validBlockIds, "normalized.residence.country_ref");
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

    void persistRoles(long candidateId, JsonNode titles, JsonNode draft, Set<Integer> validBlockIds) {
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
            Ref ref = validation.validateRef(title.get("evidence_ref"), draft, validBlockIds, path + ".evidence_ref");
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
                    Ref validated = validation.validateRef(supporting.get(k), draft, validBlockIds, sPath + ".supporting_refs[" + k + "]");
                    if (firstSupport == null) firstSupport = validated;
                }
                if (!seenRoleKeys.add("derived_signal|" + recordId + "|" + signalKey)) {
                    throw new IllegalArgumentException("Signal dérivé dupliqué : " + sPath);
                }
                batch.add(new Object[]{
                        candidateId, recordId, "derived_signal", signalKey,
                        null, roleFamily, ruleId, assertionLevel,
                        firstSupport.pointer(), firstSupport.blockId(), validation.toJson(supporting)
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

    Map<String, String> persistActivities(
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
            String company = validation.resolveOptionalFactText(exp.get("company_ref"), "company_ref", refs, draft, validBlockIds, path);
            String position = validation.resolveOptionalFactText(exp.get("position_ref"), "position_ref", refs, draft, validBlockIds, path);
            validation.resolveOptionalFactText(exp.get("employment_type_ref"), "employment_type_ref", refs, draft, validBlockIds, path);
            validation.resolveOptionalFactText(exp.get("work_city_ref"), "work_city_ref", refs, draft, validBlockIds, path);
            validation.validateRefArray(exp.get("skill_refs"), "skill_refs", refs, draft, validBlockIds, path);
            validation.validateRefArray(exp.get("responsibility_refs"), "responsibility_refs", refs, draft, validBlockIds, path);

            ParsedRange range = validation.parseAndValidateDateRange(exp.get("date_range"), refs, draft, validBlockIds, path + ".date_range");
            batch.add(new Object[]{
                    candidateId, id, sectionIndex, "experience",
                    relationship, contractType, workSchedule, workCityKey, workCityDisplay,
                    null, company, position,
                    range.status(),
                    range.start().state(), range.start().value(), range.start().precision(),
                    toSqlDate(range.start().earliest()), toSqlDate(range.start().latest()),
                    range.end().state(), range.end().value(), range.end().precision(),
                    toSqlDate(range.end().earliest()), toSqlDate(range.end().latest()),
                    range.issueCodesJson(), validation.toJson(refs)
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
            String projectName = validation.resolveOptionalFactText(proj.get("name_ref"), "name_ref", refs, draft, validBlockIds, path);
            validation.resolveOptionalFactText(proj.get("project_type_ref"), "project_type_ref", refs, draft, validBlockIds, path);
            validation.validateRefArray(proj.get("skill_refs"), "skill_refs", refs, draft, validBlockIds, path);
            validation.validateRefArray(proj.get("activity_refs"), "activity_refs", refs, draft, validBlockIds, path);

            ParsedRange range = validation.parseAndValidateDateRange(proj.get("date_range"), refs, draft, validBlockIds, path + ".date_range");
            batch.add(new Object[]{
                    candidateId, id, sectionIndex, "project",
                    null, null, null, null, null,
                    category, projectName, null,
                    range.status(),
                    range.start().state(), range.start().value(), range.start().precision(),
                    toSqlDate(range.start().earliest()), toSqlDate(range.start().latest()),
                    range.end().state(), range.end().value(), range.end().precision(),
                    toSqlDate(range.end().earliest()), toSqlDate(range.end().latest()),
                    range.issueCodesJson(), validation.toJson(refs)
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

    void persistSkills(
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
                    candidateId, canonicalKey, displayName, knownAlias, declared, needsReview, validation.toJson(contexts)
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
                Ref ref = validation.validateRef(occ.get("evidence_ref"), draft, validBlockIds, oPath + ".evidence_ref");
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

    void persistLanguages(long candidateId, JsonNode languages, JsonNode draft, Set<Integer> validBlockIds) {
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
                Ref nameRef = validation.validateRef(occ.get("name_ref"), draft, validBlockIds, oPath + ".name_ref");
                JsonNode levelRefNode = occ.get("level_ref");
                Ref levelRef = (levelRefNode == null || levelRefNode.isNull())
                        ? null
                        : validation.validateRef(levelRefNode, draft, validBlockIds, oPath + ".level_ref");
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

    void persistEducation(long candidateId, JsonNode education, JsonNode draft, Set<Integer> validBlockIds) {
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
            validation.resolveOptionalFactText(edu.get("qualification_ref"), "qualification_ref", refs, draft, validBlockIds, path);
            String institution = validation.resolveOptionalFactText(edu.get("institution_ref"), "institution_ref", refs, draft, validBlockIds, path);
            String datesRaw = validation.resolveOptionalFactText(edu.get("dates_ref"), "dates_ref", refs, draft, validBlockIds, path);
            batch.add(new Object[]{
                    candidateId, recordId, sectionIndex, qualificationLabel, institution, datesRaw, validation.toJson(refs)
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

    void persistCertifications(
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
            Ref nameRef = validation.validateRef(cert.get("name_ref"), draft, validBlockIds, path + ".name_ref");
            refs.set("name_ref", validation.refNode(nameRef));
            String issuer = validation.resolveOptionalFactText(cert.get("issuer_ref"), "issuer_ref", refs, draft, validBlockIds, path);
            String dateRaw = validation.resolveOptionalFactText(cert.get("date_ref"), "date_ref", refs, draft, validBlockIds, path);
            batch.add(new Object[]{
                    candidateId, recordId, sectionIndex, label, issuer, dateRaw, validation.toJson(refs)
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

    private static Date toSqlDate(LocalDate value) {
        return value == null ? null : Date.valueOf(value);
    }

}
