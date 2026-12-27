package ma.sirh.backend.search.v2.retrieval;

import java.util.ArrayList;
import java.util.List;
import ma.sirh.backend.search.v2.planning.SearchPlanV2;

/** Builds experience-duration CTEs using the same parameter stream as the search query. */
final class DurationSqlCompiler {
    private DurationSqlCompiler() {}

    static void append(
            StringBuilder sql,
            int durIdx,
            SearchPlanV2.ExperienceDurationCondition dur,
            String pAsOf,
            SqlParameters params) {
        List<String> scopeClauses = new ArrayList<>();
        if (dur.allowedRelationships() != null && !dur.allowedRelationships().isEmpty()) {
            String pRels = params.addStringList(dur.allowedRelationships());
            String unknownScope = Boolean.FALSE.equals(dur.excludeAmbiguousUnknown())
                    ? " OR a.relationship = 'unknown'" : "";
            scopeClauses.add("(a.activity_kind = 'experience' AND (a.relationship IN (" + pRels + ")" + unknownScope + "))");
        }
        if (dur.allowedProjectCategories() != null && !dur.allowedProjectCategories().isEmpty()) {
            String pCats = params.addStringList(dur.allowedProjectCategories());
            scopeClauses.add("(a.activity_kind = 'project' AND a.project_category IN (" + pCats + "))");
        }
        String scopeFilter = String.join(" OR ", scopeClauses);

        String subjectFilter = "";
        String subjectUnresolvedCheck = "FALSE";
        if (dur.subjectSkillKey() != null && !dur.subjectSkillKey().isBlank()) {
            String pSubj = params.addString(dur.subjectSkillKey());
            subjectFilter =
                    "\n      AND EXISTS (\n"
                    + "        SELECT 1 FROM cv_skill_occurrences so\n"
                    + "        WHERE so.candidate_id = a.candidate_id\n"
                    + "          AND so.activity_id = a.activity_id\n"
                    + "          AND so.activity_kind = a.activity_kind\n"
                    + "          AND so.canonical_key = " + pSubj + "\n"
                    + "          AND (so.claim_flag IS NULL OR so.claim_flag <> 'negated')\n"
                    + "      )";
            subjectUnresolvedCheck =
                    "NOT EXISTS (\n"
                    + "        SELECT 1 FROM cv_skill_occurrences so2\n"
                    + "        WHERE so2.candidate_id = a.candidate_id\n"
                    + "          AND so2.activity_id = a.activity_id\n"
                    + "          AND so2.activity_kind = a.activity_kind\n"
                    + "          AND so2.canonical_key = " + pSubj + "\n"
                    + "          AND so2.needs_review = FALSE\n"
                    + "          AND so2.claim_flag IS NULL\n"
                    + "      )";
        }

        String effEndEarly = "(CASE WHEN a.end_state = 'ongoing' THEN " + pAsOf + " ELSE a.end_earliest_day END)";
        String effEndLate = "(CASE WHEN a.end_state = 'ongoing' THEN " + pAsOf + " ELSE a.end_latest_day END)";
        String isDateInvalidOrIncomplete =
                "(a.date_range_status IN ('invalid', 'incomplete')"
                + " OR a.start_state <> 'exact'"
                + " OR (a.end_state <> 'exact' AND a.end_state <> 'ongoing')"
                + " OR (a.start_earliest_day <= " + pAsOf + " AND a.start_earliest_day > " + effEndLate + "))";
        String isElapsedValid =
                "(NOT " + isDateInvalidOrIncomplete
                + " AND NOT (" + subjectUnresolvedCheck + ")"
                + " AND a.start_earliest_day <= " + pAsOf + ")";

        sql.append(",\ndur_").append(durIdx).append("_raw AS (\n")
                .append("  SELECT\n")
                .append("    a.candidate_id,\n")
                .append("    a.activity_id,\n")
                .append("    (").append(isDateInvalidOrIncomplete).append(" OR (").append(subjectUnresolvedCheck).append(")) AS is_unres,\n")
                .append("    CASE WHEN ").append(isElapsedValid)
                .append(" THEN daterange(a.start_earliest_day, LEAST(").append(effEndLate).append(", ").append(pAsOf).append("), '[]') ELSE NULL END AS outer_span,\n")
                .append("    CASE WHEN ").append(isElapsedValid)
                .append(" AND a.start_latest_day <= LEAST(").append(effEndEarly).append(", ").append(pAsOf).append(")")
                .append(" THEN daterange(a.start_latest_day, LEAST(").append(effEndEarly).append(", ").append(pAsOf).append("), '[]') ELSE NULL END AS inner_span\n")
                .append("  FROM cv_activities a\n")
                .append("  JOIN reliable_facts rf ON rf.candidate_id = a.candidate_id AND rf.is_current = TRUE\n")
                .append("  WHERE (").append(scopeFilter).append(")").append(subjectFilter).append("\n")
                .append("),\ndur_").append(durIdx).append("_ranges AS (\n")
                .append("  SELECT\n")
                .append("    r.candidate_id,\n")
                .append("    COUNT(*)::int AS qual_cnt,\n")
                .append("    COUNT(*) FILTER (WHERE r.is_unres)::int AS unres_cnt,\n")
                .append("    COALESCE(array_to_json(array_agg(r.activity_id ORDER BY r.activity_id))::text, '[]') AS qual_ids_json,\n")
                .append("    COALESCE(array_to_json(array_agg(r.activity_id ORDER BY r.activity_id) FILTER (WHERE r.is_unres))::text, '[]') AS unres_ids_json,\n")
                .append("    range_agg(r.inner_span) FILTER (WHERE r.inner_span IS NOT NULL) AS inner_mr,\n")
                .append("    range_agg(r.outer_span) FILTER (WHERE r.outer_span IS NOT NULL) AS outer_mr\n")
                .append("  FROM dur_").append(durIdx).append("_raw r\n")
                .append("  GROUP BY r.candidate_id\n")
                .append("),\ndur_").append(durIdx).append(" AS MATERIALIZED (\n")
                .append("  SELECT\n")
                .append("    rg.candidate_id,\n")
                .append("    rg.qual_cnt,\n")
                .append("    rg.unres_cnt,\n")
                .append("    rg.qual_ids_json,\n")
                .append("    rg.unres_ids_json,\n")
                .append("    COALESCE((\n")
                .append("      SELECT COUNT(DISTINCT gs.m)::int\n")
                .append("      FROM unnest(rg.inner_mr) AS mr(rng)\n")
                .append("      CROSS JOIN LATERAL generate_series(\n")
                .append("        date_trunc('month', lower(mr.rng))::date,\n")
                .append("        date_trunc('month', upper(mr.rng) - 1)::date,\n")
                .append("        interval '1 month'\n")
                .append("      ) AS gs(m)\n")
                .append("      WHERE lower(mr.rng) <= gs.m::date\n")
                .append("        AND (gs.m + interval '1 month')::date <= upper(mr.rng)\n")
                .append("    ), 0) AS guar_m,\n")
                .append("    COALESCE((\n")
                .append("      SELECT COUNT(DISTINCT gs.m)::int\n")
                .append("      FROM unnest(rg.outer_mr) AS mr(rng)\n")
                .append("      CROSS JOIN LATERAL generate_series(\n")
                .append("        date_trunc('month', lower(mr.rng))::date,\n")
                .append("        date_trunc('month', upper(mr.rng) - 1)::date,\n")
                .append("        interval '1 month'\n")
                .append("      ) AS gs(m)\n")
                .append("    ), 0) AS poss_m\n")
                .append("  FROM dur_").append(durIdx).append("_ranges rg\n")
                .append(")");
    }

}
