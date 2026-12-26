package ma.sirh.backend.searchv2;

import java.sql.Date;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import ma.sirh.backend.dto.SearchPlanV2;
import ma.sirh.backend.service.CvFactPersistenceService;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.stereotype.Component;

/**
 * Deterministic, allowlisted compiler turning a validated {@link SearchPlanV2}
 * into a single parameterized PostgreSQL 16 query with exact 3-state Kleene
 * Boolean evaluation, Step 03 calendar-month duration bounds, deduplication,
 * deterministic ranking, and bucketed pagination.
 *
 * <p>Security invariant: only compiler-owned constant SQL fragments and numeric
 * counter aliases ({@code a_0}, {@code dur_0}, {@code rg_0}, {@code :p0}) enter
 * SQL syntax. All plan values are bound as typed JDBC parameters.</p>
 */
@Component
public class SqlPlanCompiler {

    private static final Map<String, Integer> CEFR_RANK = Map.of(
            "A1", 1, "A2", 2, "B1", 3, "B2", 4, "C1", 5, "C2", 6);

    private static final String CEFR_RANK_SQL =
            "(CASE l.cefr_level "
            + "WHEN 'A1' THEN 1 WHEN 'A2' THEN 2 WHEN 'B1' THEN 3 "
            + "WHEN 'B2' THEN 4 WHEN 'C1' THEN 5 WHEN 'C2' THEN 6 ELSE 0 END)";

    public CompiledSqlPlan compile(SearchPlanV2 plan, SqlRetrievalRequest request) {
        return compile(plan, request, null);
    }

    /**
     * Package-private overload supporting optional candidate visibility allowlist
     * (used by STEP 07 hybrid retrieval without altering the STEP 06 public contract).
     */
    CompiledSqlPlan compile(SearchPlanV2 plan, SqlRetrievalRequest request, Set<Long> visibleCandidateIds) {
        if (request == null) {
            throw new IllegalArgumentException("SqlRetrievalRequest is required");
        }
        long hitStart = (long) request.hitPage() * request.hitSize() + 1L;
        long hitEnd = hitStart + request.hitSize() - 1L;
        long unresStart = (long) request.unresolvedPage() * request.unresolvedSize() + 1L;
        long unresEnd = unresStart + request.unresolvedSize() - 1L;
        return compileWithRankBounds(plan, request.asOf(), hitStart, hitEnd, unresStart, unresEnd, visibleCandidateIds);
    }

    CompiledSqlPlan compileForWindow(
            SearchPlanV2 plan,
            java.time.LocalDate asOf,
            int sqlWindow,
            int unresolvedPage,
            int unresolvedSize,
            Set<Long> visibleCandidateIds) {
        long unresStart = (long) unresolvedPage * unresolvedSize + 1L;
        long unresEnd = unresStart + unresolvedSize - 1L;
        return compileWithRankBounds(plan, asOf, 1L, sqlWindow, unresStart, unresEnd, visibleCandidateIds);
    }

    private CompiledSqlPlan compileWithRankBounds(
            SearchPlanV2 plan,
            java.time.LocalDate asOf,
            long hitStart,
            long hitEnd,
            long unresStart,
            long unresEnd,
            Set<Long> visibleCandidateIds) {
        if (plan == null) {
            throw new IllegalArgumentException("SearchPlanV2 is required");
        }
        plan.validate(null);
        if (!"ready".equals(plan.status())) {
            throw new IllegalArgumentException("Only ready search plans can be compiled to SQL");
        }

        if (!hasStructuredMandatoryAtom(plan)) {
            return CompiledSqlPlan.deferred(plan);
        }

        var params = new ParamBuilder();
        CoreCteBuild core = buildCoreCtes(plan, asOf, params, visibleCandidateIds, null);
        StringBuilder sql = core.sql;

        // CTE: bucketed — partition into HIT vs UNRESOLVED, rank deterministically, compute totals before paging.
        sql.append(",\nbucketed AS (\n  SELECT\n    s.*,\n")
                .append("    CASE WHEN (s.supp_mand_cnt > 0 OR s.sig_mand_cnt > 0) THEN 'HIT' ELSE 'UNRESOLVED' END AS bucket\n")
                .append("  FROM scored s\n")
                .append("),\nranked AS (\n  SELECT\n    b.*,\n")
                .append("    COUNT(*) OVER (PARTITION BY b.bucket) AS bucket_total,\n")
                .append("    ROW_NUMBER() OVER (\n")
                .append("      PARTITION BY b.bucket\n")
                .append("      ORDER BY b.supp_mand_cnt DESC, b.sig_mand_cnt DESC, b.supp_pref_cnt DESC, b.candidate_id ASC\n")
                .append("    ) AS bucket_rank\n")
                .append("  FROM bucketed b\n")
                .append("),\ntotals AS (\n  SELECT\n")
                .append("    COALESCE(MAX(bucket_total) FILTER (WHERE bucket = 'HIT'), 0) AS hit_total,\n")
                .append("    COALESCE(MAX(bucket_total) FILTER (WHERE bucket = 'UNRESOLVED'), 0) AS unres_total\n")
                .append("  FROM ranked\n")
                .append(")\n");

        String pHitStart = params.addLong(hitStart);
        String pHitEnd = params.addLong(hitEnd);
        String pUnresStart = params.addLong(unresStart);
        String pUnresEnd = params.addLong(unresEnd);

        sql.append("SELECT\n  t.hit_total,\n  t.unres_total,\n  r.*\n")
                .append("FROM totals t\n")
                .append("LEFT JOIN ranked r ON (\n")
                .append("  (r.bucket = 'HIT' AND r.bucket_rank BETWEEN ").append(pHitStart).append(" AND ").append(pHitEnd).append(")\n")
                .append("  OR (r.bucket = 'UNRESOLVED' AND r.bucket_rank BETWEEN ").append(pUnresStart).append(" AND ").append(pUnresEnd).append(")\n")
                .append(")\n")
                .append("ORDER BY (CASE WHEN r.bucket = 'HIT' THEN 0 ELSE 1 END), r.bucket_rank ASC");

        return new CompiledSqlPlan(
                false,
                plan,
                sql.toString(),
                params.source,
                core.atomBindings,
                core.saBindings,
                core.reqGroupBindings,
                core.prefGroupBindings,
                core.durationCteIndices);
    }

    /**
     * Batched Step 06 evidence lookup for a specific list of eligible candidate IDs
     * (used by STEP 07 to attach true SQL evidence to semantic-only hits outside the SQL window).
     */
    CompiledSqlPlan compileEvidenceLookup(SearchPlanV2 plan, java.time.LocalDate asOf, List<Long> candidateIds) {
        plan.validate(null);
        if (candidateIds == null || candidateIds.isEmpty()) {
            throw new IllegalArgumentException("candidateIds must be non-empty");
        }
        var params = new ParamBuilder();
        CoreCteBuild core = buildCoreCtes(plan, asOf, params, null, candidateIds);
        core.sql.append("\nSELECT\n  0::bigint AS hit_total,\n  0::bigint AS unres_total,\n")
                .append("  0 AS bucket_rank,\n  'SEMANTIC_ONLY' AS bucket,\n  s.*\n")
                .append("FROM scored s\nORDER BY s.candidate_id ASC");
        return new CompiledSqlPlan(
                false,
                plan,
                core.sql.toString(),
                params.source,
                core.atomBindings,
                core.saBindings,
                core.reqGroupBindings,
                core.prefGroupBindings,
                core.durationCteIndices);
    }

    /**
     * Reusable eligibility + per-branch viability CTE prefix shared with STEP 07
     * semantic pgvector retrieval so both sources enforce identical access and hard-filter rules.
     */
    EligibilityCtePrefix buildEligibilityCtesForSemantic(
            SearchPlanV2 plan,
            java.time.LocalDate asOf,
            MapSqlParameterSource targetParams,
            Set<Long> visibleCandidateIds) {
        plan.validate(null);
        var params = new ParamBuilder(targetParams);
        if (!hasStructuredMandatoryAtom(plan)) {
            StringBuilder sql = new StringBuilder("WITH eligible_cands AS MATERIALIZED (\n  SELECT c.id AS candidate_id\n  FROM candidates c\n");
            appendVisibilityWhere(sql, visibleCandidateIds, null, params);
            sql.append(")");
            return new EligibilityCtePrefix(sql.toString(), false, Map.of(), params.counter);
        }
        CoreCteBuild core = buildCoreCtes(plan, asOf, params, visibleCandidateIds, null);
        core.sql.append(",\neligible_cands AS MATERIALIZED (\n  SELECT s.*\n  FROM scored s\n)");
        Map<String, Integer> reqGroupIdToIndex = new HashMap<>();
        for (CompiledSqlPlan.GroupBinding gb : core.reqGroupBindings) {
            reqGroupIdToIndex.put(gb.group().id(), gb.index());
        }
        return new EligibilityCtePrefix(core.sql.toString(), true, reqGroupIdToIndex, params.counter);
    }

    record EligibilityCtePrefix(
            String cteSql,
            boolean hasStructuredBranchStates,
            Map<String, Integer> requiredGroupIdToIndex,
            int nextParamCounter) {}

    boolean hasStructuredMandatoryAtom(SearchPlanV2 plan) {
        Map<String, SearchPlanV2.Atom> atomsById = new LinkedHashMap<>();
        for (SearchPlanV2.Atom atom : plan.atoms()) {
            atomsById.put(atom.id(), atom);
        }
        for (SearchPlanV2.CriterionGroup group : plan.requiredGroups()) {
            for (SearchPlanV2.Branch branch : group.anyOf()) {
                for (String atomId : branch.allOf()) {
                    if (!"semantic_capability".equals(atomsById.get(atomId).kind())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private CoreCteBuild buildCoreCtes(
            SearchPlanV2 plan,
            java.time.LocalDate asOf,
            ParamBuilder params,
            Set<Long> visibleCandidateIds,
            List<Long> restrictToCandidateIds) {
        String pSv = params.addString(CvFactPersistenceService.SUPPORTED_SCHEMA_VERSION);
        String pNv = params.addString(CvFactPersistenceService.SUPPORTED_NORMALIZATION_VERSION);
        String pRv = params.addString(CvFactPersistenceService.SUPPORTED_RULES_VERSION);
        String pPv = params.addString(CvFactPersistenceService.PROJECTION_VERSION);
        String pAsOf = params.addDate(Date.valueOf(asOf));

        List<CompiledSqlPlan.AtomBinding> atomBindings = new ArrayList<>();
        Map<String, Integer> atomIdToIndex = new HashMap<>();
        for (int i = 0; i < plan.atoms().size(); i++) {
            SearchPlanV2.Atom atom = plan.atoms().get(i);
            atomBindings.add(new CompiledSqlPlan.AtomBinding(i, atom));
            atomIdToIndex.put(atom.id(), i);
        }

        List<CompiledSqlPlan.SharedActivityBinding> saBindings = new ArrayList<>();
        for (int i = 0; i < plan.sharedActivityConstraints().size(); i++) {
            SearchPlanV2.SharedActivityConstraint sa = plan.sharedActivityConstraints().get(i);
            List<Integer> memberIndices = sa.atomIds().stream().map(atomIdToIndex::get).toList();
            saBindings.add(new CompiledSqlPlan.SharedActivityBinding(i, sa, memberIndices));
        }

        List<CompiledSqlPlan.GroupBinding> reqGroupBindings = buildGroupBindings(
                plan.requiredGroups(), false, atomIdToIndex, saBindings);
        List<CompiledSqlPlan.GroupBinding> prefGroupBindings = buildGroupBindings(
                plan.preferenceGroups(), true, atomIdToIndex, saBindings);

        StringBuilder sql = new StringBuilder();
        sql.append("WITH reliable_facts AS MATERIALIZED (\n")
                .append("  SELECT\n")
                .append("    fs.candidate_id,\n")
                .append("    (fs.schema_version = ").append(pSv)
                .append(" AND fs.normalization_version = ").append(pNv)
                .append(" AND fs.rules_version = ").append(pRv)
                .append(" AND fs.projection_version = ").append(pPv)
                .append(") AS is_current,\n")
                .append("    EXISTS (\n")
                .append("      SELECT 1 FROM jsonb_array_elements(fs.issues) AS iss(elem)\n")
                .append("      WHERE lower(COALESCE(iss.elem->>'code', '')) LIKE '%residence%'\n")
                .append("         OR lower(COALESCE(iss.elem->>'code', '')) LIKE '%location%'\n")
                .append("    ) AS has_res_issue\n")
                .append("  FROM cv_fact_sets fs\n")
                .append(")");

        Map<String, Integer> durationCteIndices = new LinkedHashMap<>();
        int durIdx = 0;
        for (CompiledSqlPlan.AtomBinding binding : atomBindings) {
            if (binding.atom().condition() instanceof SearchPlanV2.ExperienceDurationCondition dur) {
                appendDurationCte(sql, durIdx, dur, pAsOf, params);
                durationCteIndices.put(binding.atom().id(), durIdx);
                durIdx++;
            }
        }

        sql.append(",\natom_eval AS MATERIALIZED (\n")
                .append("  SELECT\n")
                .append("    c.id AS candidate_id,\n")
                .append("    (rf.candidate_id IS NOT NULL) AS has_fs,\n")
                .append("    COALESCE(rf.is_current, FALSE) AS is_cur");

        for (CompiledSqlPlan.AtomBinding binding : atomBindings) {
            int i = binding.index();
            AtomSqlExpr expr = compileAtomSql(binding.atom(), durationCteIndices.get(binding.atom().id()), params);
            sql.append(",\n    ").append(expr.stateSql).append(" AS a_").append(i).append("_st");
            sql.append(",\n    ").append(expr.signalSql).append(" AS a_").append(i).append("_sig");
            sql.append(",\n    ").append(expr.reasonSql).append(" AS a_").append(i).append("_rc");
            if (binding.atom().condition() instanceof SearchPlanV2.ExperienceDurationCondition) {
                int dIdx = durationCteIndices.get(binding.atom().id());
                sql.append(",\n    COALESCE(d_").append(dIdx).append(".guar_m, 0) AS d_").append(dIdx).append("_guar");
                sql.append(",\n    COALESCE(d_").append(dIdx).append(".poss_m, 0) AS d_").append(dIdx).append("_poss");
                sql.append(",\n    COALESCE(d_").append(dIdx).append(".qual_cnt, 0) AS d_").append(dIdx).append("_qcnt");
                sql.append(",\n    COALESCE(d_").append(dIdx).append(".unres_cnt, 0) AS d_").append(dIdx).append("_ucnt");
                sql.append(",\n    COALESCE(d_").append(dIdx).append(".qual_ids_json, '[]') AS d_").append(dIdx).append("_qids");
                sql.append(",\n    COALESCE(d_").append(dIdx).append(".unres_ids_json, '[]') AS d_").append(dIdx).append("_uids");
            }
        }

        for (CompiledSqlPlan.SharedActivityBinding saBinding : saBindings) {
            int j = saBinding.index();
            SharedActivitySqlExpr saExpr = compileSharedActivitySql(saBinding, atomBindings, params);
            sql.append(",\n    ").append(saExpr.stateSql).append(" AS sa_").append(j).append("_st");
            sql.append(",\n    ").append(saExpr.signalSql).append(" AS sa_").append(j).append("_sig");
            sql.append(",\n    ").append(saExpr.reasonSql).append(" AS sa_").append(j).append("_rc");
            sql.append(",\n    ").append(saExpr.witnessIdsJsonSql).append(" AS sa_").append(j).append("_wids");
        }

        sql.append("\n  FROM candidates c\n")
                .append("  LEFT JOIN reliable_facts rf ON rf.candidate_id = c.id\n");
        for (int d = 0; d < durIdx; d++) {
            sql.append("  LEFT JOIN dur_").append(d).append(" d_").append(d)
                    .append(" ON d_").append(d).append(".candidate_id = c.id\n");
        }
        appendVisibilityWhere(sql, visibleCandidateIds, restrictToCandidateIds, params);
        sql.append(")");

        sql.append(",\nbranch_eval AS MATERIALIZED (\n  SELECT ae.*");
        appendBranchColumns(sql, "r", reqGroupBindings, saBindings);
        appendBranchColumns(sql, "p", prefGroupBindings, saBindings);
        sql.append("\n  FROM atom_eval ae\n)");

        sql.append(",\ngroup_eval AS MATERIALIZED (\n  SELECT be.*");
        appendGroupColumns(sql, "r", reqGroupBindings);
        appendGroupColumns(sql, "p", prefGroupBindings);
        sql.append("\n  FROM branch_eval be\n)");

        List<String> reqGroupStateCols = new ArrayList<>();
        List<String> reqSupportedTerms = new ArrayList<>();
        List<String> reqSignaledViableTerms = new ArrayList<>();
        for (CompiledSqlPlan.GroupBinding gb : reqGroupBindings) {
            String stCol = "ge.rg_" + gb.index() + "_st";
            String sigCol = "ge.rg_" + gb.index() + "_sig";
            reqGroupStateCols.add(stCol);
            reqSupportedTerms.add("(CASE WHEN " + stCol + " = 'S' THEN 1 ELSE 0 END)");
            reqSignaledViableTerms.add("(CASE WHEN " + stCol + " = 'U' AND " + sigCol + " = 1 THEN 1 ELSE 0 END)");
        }

        List<String> prefSupportedTerms = new ArrayList<>();
        for (CompiledSqlPlan.GroupBinding gb : prefGroupBindings) {
            prefSupportedTerms.add("(CASE WHEN ge.pg_" + gb.index() + "_st = 'S' THEN 1 ELSE 0 END)");
        }

        String overallReqStateSql = kleeneAndSql(reqGroupStateCols);
        String suppMandSql = String.join(" + ", reqSupportedTerms);
        String sigMandSql = String.join(" + ", reqSignaledViableTerms);
        String suppPrefSql = prefSupportedTerms.isEmpty() ? "0" : String.join(" + ", prefSupportedTerms);

        sql.append(",\nscored AS (\n  SELECT\n    ge.*,\n")
                .append("    ").append(overallReqStateSql).append(" AS overall_req_st,\n")
                .append("    (").append(suppMandSql).append(") AS supp_mand_cnt,\n")
                .append("    (").append(sigMandSql).append(") AS sig_mand_cnt,\n")
                .append("    (").append(suppPrefSql).append(") AS supp_pref_cnt\n")
                .append("  FROM group_eval ge\n")
                .append("  WHERE ").append(overallReqStateSql).append(" <> 'C'\n")
                .append(")");

        return new CoreCteBuild(sql, atomBindings, saBindings, reqGroupBindings, prefGroupBindings, durationCteIndices);
    }

    private void appendVisibilityWhere(
            StringBuilder sql,
            Set<Long> visibleCandidateIds,
            List<Long> restrictToCandidateIds,
            ParamBuilder params) {
        List<String> clauses = new ArrayList<>();
        if (visibleCandidateIds != null) {
            if (visibleCandidateIds.isEmpty()) {
                clauses.add("FALSE");
            } else {
                String pVis = params.addLongList(new ArrayList<>(visibleCandidateIds));
                clauses.add("c.id IN (" + pVis + ")");
            }
        }
        if (restrictToCandidateIds != null) {
            if (restrictToCandidateIds.isEmpty()) {
                clauses.add("FALSE");
            } else {
                String pIds = params.addLongList(restrictToCandidateIds);
                clauses.add("c.id IN (" + pIds + ")");
            }
        }
        if (!clauses.isEmpty()) {
            sql.append("  WHERE ").append(String.join(" AND ", clauses)).append("\n");
        }
    }

    private record CoreCteBuild(
            StringBuilder sql,
            List<CompiledSqlPlan.AtomBinding> atomBindings,
            List<CompiledSqlPlan.SharedActivityBinding> saBindings,
            List<CompiledSqlPlan.GroupBinding> reqGroupBindings,
            List<CompiledSqlPlan.GroupBinding> prefGroupBindings,
            Map<String, Integer> durationCteIndices) {}

    private List<CompiledSqlPlan.GroupBinding> buildGroupBindings(
            List<SearchPlanV2.CriterionGroup> groups,
            boolean preference,
            Map<String, Integer> atomIdToIndex,
            List<CompiledSqlPlan.SharedActivityBinding> saBindings) {
        List<CompiledSqlPlan.GroupBinding> result = new ArrayList<>();
        for (int gIdx = 0; gIdx < groups.size(); gIdx++) {
            SearchPlanV2.CriterionGroup group = groups.get(gIdx);
            List<CompiledSqlPlan.BranchBinding> branches = new ArrayList<>();
            for (int bIdx = 0; bIdx < group.anyOf().size(); bIdx++) {
                SearchPlanV2.Branch branch = group.anyOf().get(bIdx);
                List<Integer> aIndices = branch.allOf().stream().map(atomIdToIndex::get).toList();
                Set<Integer> branchAtomSet = new HashSet<>(aIndices);
                List<Integer> scopedSa = new ArrayList<>();
                for (CompiledSqlPlan.SharedActivityBinding sa : saBindings) {
                    if (branchAtomSet.containsAll(sa.atomIndices())) {
                        scopedSa.add(sa.index());
                    }
                }
                branches.add(new CompiledSqlPlan.BranchBinding(bIdx, aIndices, scopedSa));
            }
            result.add(new CompiledSqlPlan.GroupBinding(gIdx, preference, group, branches));
        }
        return result;
    }

    private void appendBranchColumns(
            StringBuilder sql,
            String prefix,
            List<CompiledSqlPlan.GroupBinding> groupBindings,
            List<CompiledSqlPlan.SharedActivityBinding> allSaBindings) {
        for (CompiledSqlPlan.GroupBinding gb : groupBindings) {
            for (CompiledSqlPlan.BranchBinding bb : gb.branches()) {
                List<String> stateTerms = new ArrayList<>();
                List<String> signalTerms = new ArrayList<>();
                Set<Integer> boundAtomIndices = new HashSet<>();
                for (int saIdx : bb.sharedActivityIndices()) {
                    stateTerms.add("ae.sa_" + saIdx + "_st");
                    signalTerms.add("(ae.sa_" + saIdx + "_st = 'S' OR ae.sa_" + saIdx + "_sig = 1)");
                    boundAtomIndices.addAll(allSaBindings.get(saIdx).atomIndices());
                }
                for (int aIdx : bb.atomIndices()) {
                    stateTerms.add("ae.a_" + aIdx + "_st");
                    if (!boundAtomIndices.contains(aIdx)) {
                        signalTerms.add("(ae.a_" + aIdx + "_st = 'S' OR ae.a_" + aIdx + "_sig = 1)");
                    }
                }
                String colBase = prefix + "b_" + gb.index() + "_" + bb.branchIndex();
                String branchStateSql = kleeneAndSql(stateTerms);
                String branchSignalSql = signalTerms.isEmpty()
                        ? "0"
                        : "(CASE WHEN (" + branchStateSql + ") <> 'C' AND ("
                          + String.join(" OR ", signalTerms) + ") THEN 1 ELSE 0 END)";
                sql.append(",\n    ").append(branchStateSql).append(" AS ").append(colBase).append("_st");
                sql.append(",\n    ").append(branchSignalSql).append(" AS ").append(colBase).append("_sig");
            }
        }
    }

    private void appendGroupColumns(
            StringBuilder sql,
            String prefix,
            List<CompiledSqlPlan.GroupBinding> groupBindings) {
        String gPrefix = "r".equals(prefix) ? "rg_" : "pg_";
        for (CompiledSqlPlan.GroupBinding gb : groupBindings) {
            List<String> branchStateCols = new ArrayList<>();
            List<String> branchSignalCols = new ArrayList<>();
            for (CompiledSqlPlan.BranchBinding bb : gb.branches()) {
                String colBase = "be." + prefix + "b_" + gb.index() + "_" + bb.branchIndex();
                branchStateCols.add(colBase + "_st");
                branchSignalCols.add(colBase + "_sig = 1");
            }
            String groupStateSql = kleeneOrSql(branchStateCols);
            String groupSignalSql = "(CASE WHEN (" + String.join(" OR ", branchSignalCols) + ") THEN 1 ELSE 0 END)";
            sql.append(",\n    ").append(groupStateSql).append(" AS ").append(gPrefix).append(gb.index()).append("_st");
            sql.append(",\n    ").append(groupSignalSql).append(" AS ").append(gPrefix).append(gb.index()).append("_sig");
        }
    }

    private void appendDurationCte(
            StringBuilder sql,
            int durIdx,
            SearchPlanV2.ExperienceDurationCondition dur,
            String pAsOf,
            ParamBuilder params) {
        List<String> scopeClauses = new ArrayList<>();
        if (dur.allowedRelationships() != null && !dur.allowedRelationships().isEmpty()) {
            String pRels = params.addStringList(dur.allowedRelationships());
            scopeClauses.add("(a.activity_kind = 'experience' AND a.relationship IN (" + pRels + "))");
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

    private AtomSqlExpr compileAtomSql(
            SearchPlanV2.Atom atom,
            Integer durationCteIdx,
            ParamBuilder params) {
        SearchPlanV2.AtomCondition cond = atom.condition();
        String relPrefix = "WHEN rf.candidate_id IS NULL THEN ";
        String stalePrefix = "WHEN NOT rf.is_current THEN ";

        if (cond instanceof SearchPlanV2.ResidenceCondition res) {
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

            String st = "(CASE " + relPrefix + "'U' " + stalePrefix + "'U' "
                    + "WHEN rf.has_res_issue THEN 'U' "
                    + "WHEN " + matchExists + " THEN 'S' "
                    + "WHEN " + reliableMismatch + " THEN 'C' ELSE 'U' END)";
            String sig = "(CASE WHEN rf.is_current AND NOT rf.has_res_issue AND " + matchExists + " THEN 1 ELSE 0 END)";
            String rc = "(CASE " + relPrefix + "'MISSING_FACTS' " + stalePrefix + "'STALE_FACTS' "
                    + "WHEN rf.has_res_issue THEN 'CONFLICT' "
                    + "WHEN " + matchExists + " THEN NULL "
                    + "WHEN " + reliableMismatch + " THEN 'RESIDENCE_CONTRADICTED' "
                    + "ELSE 'MISSING_FACTS' END)";
            return new AtomSqlExpr(st, sig, rc);
        }

        if (cond instanceof SearchPlanV2.RoleCondition role) {
            String pTitle = params.addString(role.normalizedText().toLowerCase(Locale.ROOT));
            if ("exact_declared_title".equals(role.matchMode())) {
                String exactExists = "EXISTS (SELECT 1 FROM cv_roles ro WHERE ro.candidate_id = c.id "
                        + "AND ro.origin = 'declared_title' AND ro.assertion_level = 'declared' "
                        + "AND lower(ro.normalized_text) = " + pTitle + ")";
                String st = "(CASE " + relPrefix + "'U' " + stalePrefix + "'U' "
                        + "WHEN " + exactExists + " THEN 'S' ELSE 'U' END)";
                String sig = "(CASE WHEN rf.is_current AND " + exactExists + " THEN 1 ELSE 0 END)";
                String rc = "(CASE " + relPrefix + "'MISSING_FACTS' " + stalePrefix + "'STALE_FACTS' "
                        + "WHEN " + exactExists + " THEN NULL ELSE 'EXACT_TITLE_REQUIRED' END)";
                return new AtomSqlExpr(st, sig, rc);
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
            String sig = "(CASE WHEN rf.is_current AND " + sigExists + " THEN 1 ELSE 0 END)";
            String rc = "(CASE " + relPrefix + "'MISSING_FACTS' " + stalePrefix + "'STALE_FACTS' "
                    + "WHEN " + sigExists + " THEN 'ROLE_SIGNAL_ONLY' ELSE 'MISSING_FACTS' END)";
            return new AtomSqlExpr("'U'", sig, rc);
        }

        if (cond instanceof SearchPlanV2.SkillCondition skill) {
            String pKey = params.addString(skill.canonicalKey());
            String pCtx = params.addStringList(skill.allowedContexts());

            // Negative/exclude polarity: missing facts NEVER prove absence!
            if ("exclude".equals(atom.polarity())) {
                String anyPositiveSkill = "EXISTS (SELECT 1 FROM cv_skill_occurrences so "
                        + "WHERE so.candidate_id = c.id AND so.canonical_key = " + pKey
                        + " AND so.needs_review = FALSE AND so.claim_flag IS NULL)";
                String rc = "(CASE " + relPrefix + "'MISSING_FACTS' " + stalePrefix + "'STALE_FACTS' "
                        + "WHEN " + anyPositiveSkill + " THEN 'CONFLICT' ELSE 'NEGATIVE_ABSENCE_UNPROVEN' END)";
                return new AtomSqlExpr("'U'", "0", rc);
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

            String st = needsExtraVerify
                    ? "'U'"
                    : "(CASE " + relPrefix + "'U' " + stalePrefix + "'U' "
                      + "WHEN " + scopedValidExists + " THEN 'S' ELSE 'U' END)";
            String sig = "(CASE WHEN rf.is_current AND " + scopedValidExists + " THEN 1 ELSE 0 END)";
            String rc = "(CASE " + relPrefix + "'MISSING_FACTS' " + stalePrefix + "'STALE_FACTS' "
                    + "WHEN " + scopedValidExists + " THEN " + (needsExtraVerify ? verifyReason : "NULL") + " "
                    + "WHEN " + wrongScopeExists + " THEN 'WRONG_SCOPE' "
                    + "WHEN " + reviewFlagExists + " THEN 'NEEDS_REVIEW_FLAG' "
                    + "ELSE 'MISSING_FACTS' END)";
            return new AtomSqlExpr(st, sig, rc);
        }

        if (cond instanceof SearchPlanV2.ExperienceDurationCondition dur) {
            int d = durationCteIdx;
            String dAlias = "d_" + d;
            String pMonths = params.addInt(dur.months());
            boolean hasSubject = dur.subjectSkillKey() != null && !dur.subjectSkillKey().isBlank();

            String guarMeets;
            String possPlausible;
            switch (dur.comparison()) {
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
                String sig = "(CASE WHEN rf.is_current AND " + hasQual + " AND " + possPlausible + " THEN 1 ELSE 0 END)";
                String rc = "(CASE " + relPrefix + "'MISSING_FACTS' " + stalePrefix + "'STALE_FACTS' "
                        + "WHEN " + hasQual + " AND " + guarMeets + " THEN 'SKILL_TIME_UNPROVEN' "
                        + "WHEN " + hasQual + " THEN 'DURATION_REVIEW' "
                        + "WHEN " + wrongScopeSubj + " THEN 'WRONG_SCOPE' "
                        + "ELSE 'MISSING_FACTS' END)";
                return new AtomSqlExpr("'U'", sig, rc);
            }

            // General (unscoped-subject) duration: guaranteed coverage meeting bound supports lower bounds!
            String st = "(CASE " + relPrefix + "'U' " + stalePrefix + "'U' "
                    + "WHEN " + hasQual + " AND " + guarMeets + " THEN 'S' ELSE 'U' END)";
            String sig = "(CASE WHEN rf.is_current AND " + hasQual + " AND " + possPlausible + " THEN 1 ELSE 0 END)";
            String rc = "(CASE " + relPrefix + "'MISSING_FACTS' " + stalePrefix + "'STALE_FACTS' "
                    + "WHEN " + hasQual + " AND " + guarMeets + " THEN NULL "
                    + "WHEN " + hasQual + " THEN 'DURATION_REVIEW' "
                    + "ELSE 'MISSING_FACTS' END)";
            return new AtomSqlExpr(st, sig, rc);
        }

        if (cond instanceof SearchPlanV2.LanguageCondition lang) {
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

                String st = "(CASE " + relPrefix + "'U' " + stalePrefix + "'U' "
                        + "WHEN " + conflictExists + " THEN 'U' "
                        + "WHEN " + cefrMatch + " THEN 'S' ELSE 'U' END)";
                String sig = "(CASE WHEN rf.is_current AND NOT " + conflictExists + " AND " + cefrMatch + " THEN 1 ELSE 0 END)";
                String rc = "(CASE " + relPrefix + "'MISSING_FACTS' " + stalePrefix + "'STALE_FACTS' "
                        + "WHEN " + conflictExists + " THEN 'CONFLICT' "
                        + "WHEN " + cefrMatch + " THEN NULL "
                        + "WHEN " + descOnly + " THEN 'DESCRIPTIVE_LANGUAGE_REVIEW' "
                        + "WHEN " + lowerCefr + " THEN 'WRONG_SCOPE' "
                        + "ELSE 'MISSING_FACTS' END)";
                return new AtomSqlExpr(st, sig, rc);
            }

            if (lang.descriptiveLevel() != null && !lang.descriptiveLevel().isBlank()) {
                String langPresent = "EXISTS (SELECT 1 FROM cv_languages l WHERE l.candidate_id = c.id "
                        + "AND l.language_code = " + pCode + " AND l.has_conflict = FALSE)";
                String sig = "(CASE WHEN rf.is_current AND NOT " + conflictExists + " AND " + langPresent + " THEN 1 ELSE 0 END)";
                String rc = "(CASE " + relPrefix + "'MISSING_FACTS' " + stalePrefix + "'STALE_FACTS' "
                        + "WHEN " + conflictExists + " THEN 'CONFLICT' "
                        + "WHEN " + langPresent + " THEN 'DESCRIPTIVE_LANGUAGE_REVIEW' "
                        + "ELSE 'MISSING_FACTS' END)";
                return new AtomSqlExpr("'U'", sig, rc);
            }

            String langMatch = "EXISTS (SELECT 1 FROM cv_languages l WHERE l.candidate_id = c.id "
                    + "AND l.language_code = " + pCode + " AND l.has_conflict = FALSE)";
            String st = "(CASE " + relPrefix + "'U' " + stalePrefix + "'U' "
                    + "WHEN " + conflictExists + " THEN 'U' "
                    + "WHEN " + langMatch + " THEN 'S' ELSE 'U' END)";
            String sig = "(CASE WHEN rf.is_current AND NOT " + conflictExists + " AND " + langMatch + " THEN 1 ELSE 0 END)";
            String rc = "(CASE " + relPrefix + "'MISSING_FACTS' " + stalePrefix + "'STALE_FACTS' "
                    + "WHEN " + conflictExists + " THEN 'CONFLICT' "
                    + "WHEN " + langMatch + " THEN NULL ELSE 'MISSING_FACTS' END)";
            return new AtomSqlExpr(st, sig, rc);
        }

        if (cond instanceof SearchPlanV2.EducationCondition edu) {
            String pQual = params.addString(edu.qualificationLabel().toLowerCase(Locale.ROOT));
            String pQualLike = params.addString("%" + escapeLike(edu.qualificationLabel().toLowerCase(Locale.ROOT)) + "%");
            String qualSameRow = "(ed.qualification_label IS NOT NULL AND (lower(ed.qualification_label) = " + pQual
                    + " OR lower(ed.qualification_label) LIKE " + pQualLike + " ESCAPE '\\'))";
            if (edu.fieldText() != null && !edu.fieldText().isBlank()) {
                String pFieldLike = params.addString("%" + escapeLike(edu.fieldText().toLowerCase(Locale.ROOT)) + "%");
                String bothSameRow = "EXISTS (SELECT 1 FROM cv_education ed WHERE ed.candidate_id = c.id AND "
                        + qualSameRow + " AND lower(ed.qualification_label) LIKE " + pFieldLike + " ESCAPE '\\')";
                String qualOnly = "EXISTS (SELECT 1 FROM cv_education ed WHERE ed.candidate_id = c.id AND " + qualSameRow + ")";
                String st = "(CASE " + relPrefix + "'U' " + stalePrefix + "'U' "
                        + "WHEN " + bothSameRow + " THEN 'S' ELSE 'U' END)";
                String sig = "(CASE WHEN rf.is_current AND (" + bothSameRow + " OR " + qualOnly + ") THEN 1 ELSE 0 END)";
                String rc = "(CASE " + relPrefix + "'MISSING_FACTS' " + stalePrefix + "'STALE_FACTS' "
                        + "WHEN " + bothSameRow + " THEN NULL "
                        + "WHEN " + qualOnly + " THEN 'EDUCATION_REVIEW' "
                        + "ELSE 'MISSING_FACTS' END)";
                return new AtomSqlExpr(st, sig, rc);
            }
            String eduExists = "EXISTS (SELECT 1 FROM cv_education ed WHERE ed.candidate_id = c.id AND " + qualSameRow + ")";
            String st = "(CASE " + relPrefix + "'U' " + stalePrefix + "'U' "
                    + "WHEN " + eduExists + " THEN 'S' ELSE 'U' END)";
            String sig = "(CASE WHEN rf.is_current AND " + eduExists + " THEN 1 ELSE 0 END)";
            String rc = "(CASE " + relPrefix + "'MISSING_FACTS' " + stalePrefix + "'STALE_FACTS' "
                    + "WHEN " + eduExists + " THEN NULL ELSE 'MISSING_FACTS' END)";
            return new AtomSqlExpr(st, sig, rc);
        }

        if (cond instanceof SearchPlanV2.CertificationCondition cert) {
            String pLabel = params.addString(cert.certificationLabel().toLowerCase(Locale.ROOT));
            String pLike = params.addString("%" + escapeLike(cert.certificationLabel().toLowerCase(Locale.ROOT)) + "%");
            String certExists = "EXISTS (SELECT 1 FROM cv_certifications ct WHERE ct.candidate_id = c.id "
                    + "AND (lower(ct.label) = " + pLabel + " OR lower(ct.label) LIKE " + pLike + " ESCAPE '\\'))";
            String st = "(CASE " + relPrefix + "'U' " + stalePrefix + "'U' "
                    + "WHEN " + certExists + " THEN 'S' ELSE 'U' END)";
            String sig = "(CASE WHEN rf.is_current AND " + certExists + " THEN 1 ELSE 0 END)";
            String rc = "(CASE " + relPrefix + "'MISSING_FACTS' " + stalePrefix + "'STALE_FACTS' "
                    + "WHEN " + certExists + " THEN NULL ELSE 'MISSING_FACTS' END)";
            return new AtomSqlExpr(st, sig, rc);
        }

        if (cond instanceof SearchPlanV2.SemanticCapabilityCondition) {
            return new AtomSqlExpr("'U'", "0", "'SEMANTIC_ONLY'");
        }

        throw new IllegalArgumentException("Unsupported atom condition: " + cond.type());
    }

    private SharedActivitySqlExpr compileSharedActivitySql(
            CompiledSqlPlan.SharedActivityBinding saBinding,
            List<CompiledSqlPlan.AtomBinding> allAtoms,
            ParamBuilder params) {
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

        String st = "(CASE WHEN rf.candidate_id IS NULL THEN 'U' WHEN NOT rf.is_current THEN 'U' "
                + "WHEN " + exists + " THEN 'S' ELSE 'U' END)";
        String sig = "(CASE WHEN rf.is_current AND " + exists + " THEN 1 ELSE 0 END)";
        String rc = "(CASE WHEN rf.candidate_id IS NULL THEN 'MISSING_FACTS' WHEN NOT rf.is_current THEN 'STALE_FACTS' "
                + "WHEN " + exists + " THEN NULL ELSE 'NO_SHARED_ACTIVITY' END)";
        return new SharedActivitySqlExpr(st, sig, rc, witnessIdsJson);
    }

    static String kleeneAndSql(List<String> cols) {
        if (cols.size() == 1) return cols.get(0);
        String anyC = cols.stream().map(c -> c + " = 'C'").reduce((a, b) -> a + " OR " + b).orElse("FALSE");
        String allS = cols.stream().map(c -> c + " = 'S'").reduce((a, b) -> a + " AND " + b).orElse("TRUE");
        return "(CASE WHEN (" + anyC + ") THEN 'C' WHEN (" + allS + ") THEN 'S' ELSE 'U' END)";
    }

    static String kleeneOrSql(List<String> cols) {
        if (cols.size() == 1) return cols.get(0);
        String anyS = cols.stream().map(c -> c + " = 'S'").reduce((a, b) -> a + " OR " + b).orElse("FALSE");
        String allC = cols.stream().map(c -> c + " = 'C'").reduce((a, b) -> a + " AND " + b).orElse("TRUE");
        return "(CASE WHEN (" + anyS + ") THEN 'S' WHEN (" + allC + ") THEN 'C' ELSE 'U' END)";
    }

    static String escapeLike(String literal) {
        return literal.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private record AtomSqlExpr(String stateSql, String signalSql, String reasonSql) {}

    private record SharedActivitySqlExpr(
            String stateSql, String signalSql, String reasonSql, String witnessIdsJsonSql) {}

    private static final class ParamBuilder {
        final MapSqlParameterSource source;
        int counter = 0;

        ParamBuilder() {
            this.source = new MapSqlParameterSource();
        }

        ParamBuilder(MapSqlParameterSource target) {
            this.source = target;
        }

        String addString(String value) {
            String name = "p" + (counter++);
            source.addValue(name, value, Types.VARCHAR);
            return ":" + name;
        }

        String addInt(int value) {
            String name = "p" + (counter++);
            source.addValue(name, value, Types.INTEGER);
            return ":" + name;
        }

        String addLong(long value) {
            String name = "p" + (counter++);
            source.addValue(name, value, Types.BIGINT);
            return ":" + name;
        }

        String addDate(Date value) {
            String name = "p" + (counter++);
            source.addValue(name, value, Types.DATE);
            return ":" + name;
        }

        String addStringList(List<String> values) {
            String name = "p" + (counter++);
            source.addValue(name, values);
            return ":" + name;
        }

        String addLongList(List<Long> values) {
            String name = "p" + (counter++);
            source.addValue(name, values);
            return ":" + name;
        }
    }
}
