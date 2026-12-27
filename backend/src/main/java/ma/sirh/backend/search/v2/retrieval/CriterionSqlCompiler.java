package ma.sirh.backend.search.v2.retrieval;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import ma.sirh.backend.search.v2.planning.SearchPlanV2;

/** Compiles individual requirements into evidence, signal and reason SQL expressions. */
final class CriterionSqlCompiler {
    private CriterionSqlCompiler() {}

    private static final Map<String, Integer> CEFR_RANK = Map.of(
            "A1", 1, "A2", 2, "B1", 3, "B2", 4, "C1", 5, "C2", 6);

    private static final String CEFR_RANK_SQL =
            "(CASE l.cefr_level "
            + "WHEN 'A1' THEN 1 WHEN 'A2' THEN 2 WHEN 'B1' THEN 3 "
            + "WHEN 'B2' THEN 4 WHEN 'C1' THEN 5 WHEN 'C2' THEN 6 ELSE 0 END)";

    private static final String MISSING_FACT_PREFIX = "WHEN rf.candidate_id IS NULL THEN ";
    private static final String STALE_FACT_PREFIX = "WHEN NOT rf.is_current THEN ";

    static AtomSqlExpr compile(SearchPlanV2.Atom atom, Integer durationCteIdx, SqlParameters params) {
        SearchPlanV2.AtomCondition condition = atom.condition();
        if (condition instanceof SearchPlanV2.ResidenceCondition res) {
            return compileResidence(res, params);
        }
        if (condition instanceof SearchPlanV2.RoleCondition role) {
            return compileRole(role, params);
        }
        if (condition instanceof SearchPlanV2.SkillCondition skill) {
            return compileSkill(skill, atom, params);
        }
        if (condition instanceof SearchPlanV2.ExperienceDurationCondition dur) {
            return compileDuration(dur, durationCteIdx, params);
        }
        if (condition instanceof SearchPlanV2.LanguageCondition lang) {
            return compileLanguage(lang, params);
        }
        if (condition instanceof SearchPlanV2.EducationCondition edu) {
            return compileEducation(edu, params);
        }
        if (condition instanceof SearchPlanV2.CertificationCondition cert) {
            return compileCertification(cert, params);
        }
        if (condition instanceof SearchPlanV2.SemanticCapabilityCondition) {
            return new AtomSqlExpr("'U'", "0", "'SEMANTIC_ONLY'");
        }
        throw new IllegalArgumentException("Unsupported atom condition: " + condition.type());
    }

    private static AtomSqlExpr compileResidence(SearchPlanV2.ResidenceCondition res, SqlParameters params) {
        boolean byCity = res.cityKey() != null && !res.cityKey().isBlank();
        String col = byCity ? "res.city_key" : "res.country_key";
        String expectedKey = byCity ? res.cityKey() : res.countryKey();
        boolean planKeyCanonical = !expectedKey.startsWith("raw:");
        String pKey = params.addString(expectedKey);

        String matchExists = "EXISTS (SELECT 1 FROM cv_residences res WHERE res.candidate_id = c.id AND "
                + col + " = " + pKey + ")";
        String reliableMismatch = planKeyCanonical
                ? "EXISTS (SELECT 1 FROM cv_residences res WHERE res.candidate_id = c.id AND "
                  + col + " IS NOT NULL AND " + col + " NOT LIKE 'raw:%' AND " + col + " <> " + pKey + ")"
                : "FALSE";

        String stateSql = "(CASE " + MISSING_FACT_PREFIX + "'U' " + STALE_FACT_PREFIX + "'U' "
                + "WHEN rf.has_res_issue THEN 'U' "
                + "WHEN " + matchExists + " THEN 'S' "
                + "WHEN " + reliableMismatch + " THEN 'C' ELSE 'U' END)";
        String signalSql = "(CASE WHEN rf.is_current AND NOT rf.has_res_issue AND " + matchExists + " THEN 1 ELSE 0 END)";
        String reasonSql = "(CASE " + MISSING_FACT_PREFIX + "'MISSING_FACTS' " + STALE_FACT_PREFIX + "'STALE_FACTS' "
                + "WHEN rf.has_res_issue THEN 'CONFLICT' "
                + "WHEN " + matchExists + " THEN NULL "
                + "WHEN " + reliableMismatch + " THEN 'RESIDENCE_CONTRADICTED' "
                + "ELSE 'MISSING_FACTS' END)";
        return new AtomSqlExpr(stateSql, signalSql, reasonSql);
    }

    private static AtomSqlExpr compileRole(SearchPlanV2.RoleCondition role, SqlParameters params) {
        String pTitle = params.addString(role.normalizedText().toLowerCase(Locale.ROOT));
        if ("exact_declared_title".equals(role.matchMode())) {
            String exactExists = "EXISTS (SELECT 1 FROM cv_roles ro WHERE ro.candidate_id = c.id "
                    + "AND ro.origin = 'declared_title' AND ro.assertion_level = 'declared' "
                    + "AND lower(ro.normalized_text) = " + pTitle + ")";
            String stateSql = "(CASE " + MISSING_FACT_PREFIX + "'U' " + STALE_FACT_PREFIX + "'U' "
                    + "WHEN " + exactExists + " THEN 'S' ELSE 'U' END)";
            String signalSql = "(CASE WHEN rf.is_current AND " + exactExists + " THEN 1 ELSE 0 END)";
            String reasonSql = "(CASE " + MISSING_FACT_PREFIX + "'MISSING_FACTS' " + STALE_FACT_PREFIX + "'STALE_FACTS' "
                    + "WHEN " + exactExists + " THEN NULL ELSE 'EXACT_TITLE_REQUIRED' END)";
            return new AtomSqlExpr(stateSql, signalSql, reasonSql);
        }

        // Practical role capability: cv_roles provides a retrieval signal only, never final support.
        List<String> roleMatchParts = new ArrayList<>();
        roleMatchParts.add("(ro.origin = 'declared_title' AND lower(ro.normalized_text) = " + pTitle + ")");
        if (role.roleFamily() != null && !role.roleFamily().isBlank()) {
            String pFam = params.addString(role.roleFamily());
            roleMatchParts.add("(ro.role_family = " + pFam + ")");
        }
        if (role.allowedRoleSignals() != null && !role.allowedRoleSignals().isEmpty()) {
            String pSigs = params.addStringList(role.allowedRoleSignals());
            roleMatchParts.add("(ro.origin = 'derived_signal' AND ro.role_key IN (" + pSigs + "))");
        }
        String sigExists = "EXISTS (SELECT 1 FROM cv_roles ro WHERE ro.candidate_id = c.id AND ("
                + String.join(" OR ", roleMatchParts) + "))";
        String signalSql = "(CASE WHEN rf.is_current AND " + sigExists + " THEN 1 ELSE 0 END)";
        String reasonSql = "(CASE " + MISSING_FACT_PREFIX + "'MISSING_FACTS' " + STALE_FACT_PREFIX + "'STALE_FACTS' "
                + "WHEN " + sigExists + " THEN 'ROLE_SIGNAL_ONLY' ELSE 'MISSING_FACTS' END)";
        return new AtomSqlExpr("'U'", signalSql, reasonSql);
    }

    private static AtomSqlExpr compileSkill(SearchPlanV2.SkillCondition skill, SearchPlanV2.Atom atom, SqlParameters params) {
        String pKey = params.addString(skill.canonicalKey());
        String pCtx = params.addStringList(skill.allowedContexts());

        // Negative/exclude polarity: missing facts NEVER prove absence!
        if ("exclude".equals(atom.polarity())) {
            String anyPositiveSkill = "EXISTS (SELECT 1 FROM cv_skill_occurrences so "
                    + "WHERE so.candidate_id = c.id AND so.canonical_key = " + pKey
                    + " AND so.needs_review = FALSE AND so.claim_flag IS NULL)";
            String reasonSql = "(CASE " + MISSING_FACT_PREFIX + "'MISSING_FACTS' " + STALE_FACT_PREFIX + "'STALE_FACTS' "
                    + "WHEN " + anyPositiveSkill + " THEN 'CONFLICT' ELSE 'NEGATIVE_ABSENCE_UNPROVEN' END)";
            return new AtomSqlExpr("'U'", "0", reasonSql);
        }

        String scopedValidExists;
        if (Boolean.TRUE.equals(skill.allowDeclared())) {
            scopedValidExists = "EXISTS (SELECT 1 FROM cv_skill_occurrences so "
                    + "WHERE so.candidate_id = c.id AND so.canonical_key = " + pKey
                    + " AND so.context IN (" + pCtx + ")"
                    + " AND so.needs_review = FALSE AND so.claim_flag IS NULL"
                    + " AND (so.context = 'declared_skill' OR EXISTS ("
                    + "  SELECT 1 FROM cv_activities a WHERE a.candidate_id = so.candidate_id"
                    + "   AND a.activity_id = so.activity_id AND a.activity_kind = so.activity_kind)))";
        } else {
            scopedValidExists = "EXISTS (SELECT 1 FROM cv_skill_occurrences so "
                    + "JOIN cv_activities a ON a.candidate_id = so.candidate_id"
                    + " AND a.activity_id = so.activity_id AND a.activity_kind = so.activity_kind "
                    + "WHERE so.candidate_id = c.id AND so.canonical_key = " + pKey
                    + " AND so.context IN (" + pCtx + ")"
                    + " AND so.needs_review = FALSE AND so.claim_flag IS NULL)";
        }

        String wrongScopeExists = "EXISTS (SELECT 1 FROM cv_skill_occurrences so "
                + "WHERE so.candidate_id = c.id AND so.canonical_key = " + pKey
                + " AND so.needs_review = FALSE AND so.claim_flag IS NULL)";
        String reviewFlagExists = "EXISTS (SELECT 1 FROM cv_skill_occurrences so "
                + "WHERE so.candidate_id = c.id AND so.canonical_key = " + pKey
                + " AND (so.needs_review = TRUE OR so.claim_flag IS NOT NULL))";

        boolean needsExtraVerify = Boolean.TRUE.equals(skill.requiresVerification())
                || (skill.versionConstraint() != null && !skill.versionConstraint().isBlank())
                || (skill.seniorityText() != null && !skill.seniorityText().isBlank());
        String verifyReason = (skill.versionConstraint() != null && !skill.versionConstraint().isBlank())
                ? "'VERSION_VERIFICATION_REQUIRED'"
                : "'SENIORITY_VERIFICATION_REQUIRED'";

        String stateSql = needsExtraVerify
                ? "'U'"
                : "(CASE " + MISSING_FACT_PREFIX + "'U' " + STALE_FACT_PREFIX + "'U' "
                  + "WHEN " + scopedValidExists + " THEN 'S' ELSE 'U' END)";
        String signalSql = "(CASE WHEN rf.is_current AND " + scopedValidExists + " THEN 1 ELSE 0 END)";
        String reasonSql = "(CASE " + MISSING_FACT_PREFIX + "'MISSING_FACTS' " + STALE_FACT_PREFIX + "'STALE_FACTS' "
                + "WHEN " + scopedValidExists + " THEN " + (needsExtraVerify ? verifyReason : "NULL") + " "
                + "WHEN " + wrongScopeExists + " THEN 'WRONG_SCOPE' "
                + "WHEN " + reviewFlagExists + " THEN 'NEEDS_REVIEW_FLAG' "
                + "ELSE 'MISSING_FACTS' END)";
        return new AtomSqlExpr(stateSql, signalSql, reasonSql);
    }

    private static AtomSqlExpr compileDuration(SearchPlanV2.ExperienceDurationCondition dur, Integer durationCteIdx, SqlParameters params) {
        int d = durationCteIdx;
        String dAlias = "d_" + d;
        String pMonths = params.addInt(dur.months());
        boolean hasSubject = dur.subjectSkillKey() != null && !dur.subjectSkillKey().isBlank();

        String guarMeets;
        String possPlausible;
        switch (dur.comparison()) {
            case "eq" -> {
                guarMeets = "(" + dAlias + ".unres_cnt = 0 AND " + dAlias + ".guar_m = " + pMonths
                        + " AND " + dAlias + ".poss_m = " + pMonths + ")";
                possPlausible = "(" + dAlias + ".guar_m <= " + pMonths
                        + " AND " + dAlias + ".poss_m >= " + pMonths
                        + " AND (" + dAlias + ".unres_cnt = 0 OR " + dAlias + ".poss_m > 0))";
            }
            case "gte" -> {
                guarMeets = "(" + dAlias + ".guar_m >= " + pMonths + ")";
                possPlausible = "(" + dAlias + ".poss_m >= " + pMonths + ")";
            }
            case "gt" -> {
                guarMeets = "(" + dAlias + ".guar_m > " + pMonths + ")";
                possPlausible = "(" + dAlias + ".poss_m > " + pMonths + ")";
            }
            case "lte" -> {
                guarMeets = "(" + dAlias + ".unres_cnt = 0 AND " + dAlias + ".poss_m <= " + pMonths + ")";
                possPlausible = "(" + dAlias + ".unres_cnt = 0 AND " + dAlias + ".guar_m <= " + pMonths + ")";
            }
            case "lt" -> {
                guarMeets = "(" + dAlias + ".unres_cnt = 0 AND " + dAlias + ".poss_m < " + pMonths + ")";
                possPlausible = "(" + dAlias + ".unres_cnt = 0 AND " + dAlias + ".guar_m < " + pMonths + ")";
            }
            default -> throw new IllegalArgumentException("Unsupported duration comparator: " + dur.comparison());
        }

        String hasQual = "(COALESCE(" + dAlias + ".qual_cnt, 0) > 0)";
        String wrongScopeSubj = "FALSE";
        if (hasSubject) {
            String pSubj = params.addString(dur.subjectSkillKey());
            wrongScopeSubj = "EXISTS (SELECT 1 FROM cv_skill_occurrences so "
                    + "WHERE so.candidate_id = c.id AND so.canonical_key = " + pSubj
                    + " AND so.needs_review = FALSE AND so.claim_flag IS NULL)";
        }

        if (hasSubject) {
            // Subject-scoped duration: job window never proves continuous skill use -> UNKNOWN + signal.
            String signalSql = "(CASE WHEN rf.is_current AND " + hasQual + " AND " + possPlausible + " THEN 1 ELSE 0 END)";
            String reasonSql = "(CASE " + MISSING_FACT_PREFIX + "'MISSING_FACTS' " + STALE_FACT_PREFIX + "'STALE_FACTS' "
                    + "WHEN " + hasQual + " AND " + guarMeets + " THEN 'SKILL_TIME_UNPROVEN' "
                    + "WHEN " + hasQual + " THEN 'DURATION_REVIEW' "
                    + "WHEN " + wrongScopeSubj + " THEN 'WRONG_SCOPE' "
                    + "ELSE 'MISSING_FACTS' END)";
            return new AtomSqlExpr("'U'", signalSql, reasonSql);
        }

        // General (unscoped-subject) duration: guaranteed coverage meeting bound supports lower bounds!
        String stateSql = "(CASE " + MISSING_FACT_PREFIX + "'U' " + STALE_FACT_PREFIX + "'U' "
                + "WHEN " + hasQual + " AND " + guarMeets + " THEN 'S' ELSE 'U' END)";
        String signalSql = "(CASE WHEN rf.is_current AND " + hasQual + " AND " + possPlausible + " THEN 1 ELSE 0 END)";
        String reasonSql = "(CASE " + MISSING_FACT_PREFIX + "'MISSING_FACTS' " + STALE_FACT_PREFIX + "'STALE_FACTS' "
                + "WHEN " + hasQual + " AND " + guarMeets + " THEN NULL "
                + "WHEN " + hasQual + " THEN 'DURATION_REVIEW' "
                + "ELSE 'MISSING_FACTS' END)";
        return new AtomSqlExpr(stateSql, signalSql, reasonSql);
    }

    private static AtomSqlExpr compileLanguage(SearchPlanV2.LanguageCondition lang, SqlParameters params) {
        String pCode = params.addString(lang.languageCode());
        String conflictExists = "EXISTS (SELECT 1 FROM cv_languages l WHERE l.candidate_id = c.id "
                + "AND l.language_code = " + pCode + " AND l.has_conflict = TRUE)";

        if (lang.cefrLevel() != null && !lang.cefrLevel().isBlank()) {
            int targetRank = CEFR_RANK.get(lang.cefrLevel());
            String pRank = params.addInt(targetRank);
            String op = "eq".equals(lang.cefrComparison()) ? "=" : ">=";
            String cefrMatch = "EXISTS (SELECT 1 FROM cv_languages l WHERE l.candidate_id = c.id "
                    + "AND l.language_code = " + pCode + " AND l.has_conflict = FALSE "
                    + "AND l.cefr_level IS NOT NULL AND " + CEFR_RANK_SQL + " " + op + " " + pRank + ")";
            String descOnly = "EXISTS (SELECT 1 FROM cv_languages l WHERE l.candidate_id = c.id "
                    + "AND l.language_code = " + pCode + " AND l.has_conflict = FALSE "
                    + "AND l.cefr_level IS NULL AND l.descriptive_level IS NOT NULL)";
            String lowerCefr = "EXISTS (SELECT 1 FROM cv_languages l WHERE l.candidate_id = c.id "
                    + "AND l.language_code = " + pCode + " AND l.has_conflict = FALSE AND l.cefr_level IS NOT NULL)";

            String stateSql = "(CASE " + MISSING_FACT_PREFIX + "'U' " + STALE_FACT_PREFIX + "'U' "
                    + "WHEN " + conflictExists + " THEN 'U' "
                    + "WHEN " + cefrMatch + " THEN 'S' ELSE 'U' END)";
            String signalSql = "(CASE WHEN rf.is_current AND NOT " + conflictExists + " AND " + cefrMatch + " THEN 1 ELSE 0 END)";
            String reasonSql = "(CASE " + MISSING_FACT_PREFIX + "'MISSING_FACTS' " + STALE_FACT_PREFIX + "'STALE_FACTS' "
                    + "WHEN " + conflictExists + " THEN 'CONFLICT' "
                    + "WHEN " + cefrMatch + " THEN NULL "
                    + "WHEN " + descOnly + " THEN 'DESCRIPTIVE_LANGUAGE_REVIEW' "
                    + "WHEN " + lowerCefr + " THEN 'WRONG_SCOPE' "
                    + "ELSE 'MISSING_FACTS' END)";
            return new AtomSqlExpr(stateSql, signalSql, reasonSql);
        }

        if (lang.descriptiveLevel() != null && !lang.descriptiveLevel().isBlank()) {
            String langPresent = "EXISTS (SELECT 1 FROM cv_languages l WHERE l.candidate_id = c.id "
                    + "AND l.language_code = " + pCode + " AND l.has_conflict = FALSE)";
            String signalSql = "(CASE WHEN rf.is_current AND NOT " + conflictExists + " AND " + langPresent + " THEN 1 ELSE 0 END)";
            String reasonSql = "(CASE " + MISSING_FACT_PREFIX + "'MISSING_FACTS' " + STALE_FACT_PREFIX + "'STALE_FACTS' "
                    + "WHEN " + conflictExists + " THEN 'CONFLICT' "
                    + "WHEN " + langPresent + " THEN 'DESCRIPTIVE_LANGUAGE_REVIEW' "
                    + "ELSE 'MISSING_FACTS' END)";
            return new AtomSqlExpr("'U'", signalSql, reasonSql);
        }

        String langMatch = "EXISTS (SELECT 1 FROM cv_languages l WHERE l.candidate_id = c.id "
                + "AND l.language_code = " + pCode + " AND l.has_conflict = FALSE)";
        String stateSql = "(CASE " + MISSING_FACT_PREFIX + "'U' " + STALE_FACT_PREFIX + "'U' "
                + "WHEN " + conflictExists + " THEN 'U' "
                + "WHEN " + langMatch + " THEN 'S' ELSE 'U' END)";
        String signalSql = "(CASE WHEN rf.is_current AND NOT " + conflictExists + " AND " + langMatch + " THEN 1 ELSE 0 END)";
        String reasonSql = "(CASE " + MISSING_FACT_PREFIX + "'MISSING_FACTS' " + STALE_FACT_PREFIX + "'STALE_FACTS' "
                + "WHEN " + conflictExists + " THEN 'CONFLICT' "
                + "WHEN " + langMatch + " THEN NULL ELSE 'MISSING_FACTS' END)";
        return new AtomSqlExpr(stateSql, signalSql, reasonSql);
    }

    private static AtomSqlExpr compileEducation(SearchPlanV2.EducationCondition edu, SqlParameters params) {
        String pQual = params.addString(edu.qualificationLabel().toLowerCase(Locale.ROOT));
        String pQualLike = params.addString("%" + escapeLike(edu.qualificationLabel().toLowerCase(Locale.ROOT)) + "%");
        String qualSameRow = "(ed.qualification_label IS NOT NULL AND (lower(ed.qualification_label) = " + pQual
                + " OR lower(ed.qualification_label) LIKE " + pQualLike + " ESCAPE '\\'))";
        if (edu.fieldText() != null && !edu.fieldText().isBlank()) {
            String pFieldLike = params.addString("%" + escapeLike(edu.fieldText().toLowerCase(Locale.ROOT)) + "%");
            String bothSameRow = "EXISTS (SELECT 1 FROM cv_education ed WHERE ed.candidate_id = c.id AND "
                    + qualSameRow + " AND lower(ed.qualification_label) LIKE " + pFieldLike + " ESCAPE '\\')";
            String qualOnly = "EXISTS (SELECT 1 FROM cv_education ed WHERE ed.candidate_id = c.id AND " + qualSameRow + ")";
            String stateSql = "(CASE " + MISSING_FACT_PREFIX + "'U' " + STALE_FACT_PREFIX + "'U' "
                    + "WHEN " + bothSameRow + " THEN 'S' ELSE 'U' END)";
            String signalSql = "(CASE WHEN rf.is_current AND (" + bothSameRow + " OR " + qualOnly + ") THEN 1 ELSE 0 END)";
            String reasonSql = "(CASE " + MISSING_FACT_PREFIX + "'MISSING_FACTS' " + STALE_FACT_PREFIX + "'STALE_FACTS' "
                    + "WHEN " + bothSameRow + " THEN NULL "
                    + "WHEN " + qualOnly + " THEN 'EDUCATION_REVIEW' "
                    + "ELSE 'MISSING_FACTS' END)";
            return new AtomSqlExpr(stateSql, signalSql, reasonSql);
        }
        String eduExists = "EXISTS (SELECT 1 FROM cv_education ed WHERE ed.candidate_id = c.id AND " + qualSameRow + ")";
        String stateSql = "(CASE " + MISSING_FACT_PREFIX + "'U' " + STALE_FACT_PREFIX + "'U' "
                + "WHEN " + eduExists + " THEN 'S' ELSE 'U' END)";
        String signalSql = "(CASE WHEN rf.is_current AND " + eduExists + " THEN 1 ELSE 0 END)";
        String reasonSql = "(CASE " + MISSING_FACT_PREFIX + "'MISSING_FACTS' " + STALE_FACT_PREFIX + "'STALE_FACTS' "
                + "WHEN " + eduExists + " THEN NULL ELSE 'MISSING_FACTS' END)";
        return new AtomSqlExpr(stateSql, signalSql, reasonSql);
    }

    private static AtomSqlExpr compileCertification(SearchPlanV2.CertificationCondition cert, SqlParameters params) {
        String pLabel = params.addString(cert.certificationLabel().toLowerCase(Locale.ROOT));
        String pLike = params.addString("%" + escapeLike(cert.certificationLabel().toLowerCase(Locale.ROOT)) + "%");
        String certExists = "EXISTS (SELECT 1 FROM cv_certifications ct WHERE ct.candidate_id = c.id "
                + "AND (lower(ct.label) = " + pLabel + " OR lower(ct.label) LIKE " + pLike + " ESCAPE '\\'))";
        String stateSql = "(CASE " + MISSING_FACT_PREFIX + "'U' " + STALE_FACT_PREFIX + "'U' "
                + "WHEN " + certExists + " THEN 'S' ELSE 'U' END)";
        String signalSql = "(CASE WHEN rf.is_current AND " + certExists + " THEN 1 ELSE 0 END)";
        String reasonSql = "(CASE " + MISSING_FACT_PREFIX + "'MISSING_FACTS' " + STALE_FACT_PREFIX + "'STALE_FACTS' "
                + "WHEN " + certExists + " THEN NULL ELSE 'MISSING_FACTS' END)";
        return new AtomSqlExpr(stateSql, signalSql, reasonSql);
    }

    static SharedActivitySqlExpr compileSharedActivity(
            CompiledSqlPlan.SharedActivityBinding saBinding,
            List<CompiledSqlPlan.AtomBinding> allAtoms,
            SqlParameters params) {
        String pKinds = params.addStringList(saBinding.constraint().allowedActivityKinds());
        StringBuilder whereClause = new StringBuilder();
        whereClause.append("a.candidate_id = c.id AND a.activity_kind IN (").append(pKinds).append(")");

        for (int atomIdx : saBinding.atomIndices()) {
            SearchPlanV2.Atom member = allAtoms.get(atomIdx).atom();
            if (member.condition() instanceof SearchPlanV2.SkillCondition sc) {
                String pKey = params.addString(sc.canonicalKey());
                String pCtx = params.addStringList(sc.allowedContexts());
                whereClause.append(" AND EXISTS (SELECT 1 FROM cv_skill_occurrences so")
                        .append(" WHERE so.candidate_id = a.candidate_id")
                        .append(" AND so.activity_id = a.activity_id")
                        .append(" AND so.activity_kind = a.activity_kind")
                        .append(" AND so.canonical_key = ").append(pKey)
                        .append(" AND so.context IN (").append(pCtx).append(")")
                        .append(" AND so.needs_review = FALSE AND so.claim_flag IS NULL)");
            } else if (member.condition() instanceof SearchPlanV2.ExperienceDurationCondition dc) {
                if (dc.subjectSkillKey() != null && !dc.subjectSkillKey().isBlank()) {
                    String pKey = params.addString(dc.subjectSkillKey());
                    whereClause.append(" AND EXISTS (SELECT 1 FROM cv_skill_occurrences so")
                            .append(" WHERE so.candidate_id = a.candidate_id")
                            .append(" AND so.activity_id = a.activity_id")
                            .append(" AND so.activity_kind = a.activity_kind")
                            .append(" AND so.canonical_key = ").append(pKey)
                            .append(" AND so.needs_review = FALSE AND so.claim_flag IS NULL)");
                }
            }
        }

        String exists = "EXISTS (SELECT 1 FROM cv_activities a WHERE " + whereClause + ")";
        String witnessIdsJson = "(CASE WHEN rf.is_current THEN COALESCE(("
                + "SELECT array_to_json(array_agg(a.activity_id ORDER BY a.activity_id))::text "
                + "FROM cv_activities a WHERE " + whereClause + "), '[]') ELSE '[]' END)";

        String stateSql = "(CASE WHEN rf.candidate_id IS NULL THEN 'U' WHEN NOT rf.is_current THEN 'U' "
                + "WHEN " + exists + " THEN 'S' ELSE 'U' END)";
        String signalSql = "(CASE WHEN rf.is_current AND " + exists + " THEN 1 ELSE 0 END)";
        String reasonSql = "(CASE WHEN rf.candidate_id IS NULL THEN 'MISSING_FACTS' WHEN NOT rf.is_current THEN 'STALE_FACTS' "
                + "WHEN " + exists + " THEN NULL ELSE 'NO_SHARED_ACTIVITY' END)";
        return new SharedActivitySqlExpr(stateSql, signalSql, reasonSql, witnessIdsJson);
    }

    private static String escapeLike(String literal) {
        return literal.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    record AtomSqlExpr(String stateSql, String signalSql, String reasonSql) {}

    record SharedActivitySqlExpr(
            String stateSql, String signalSql, String reasonSql, String witnessIdsJsonSql) {}

}
