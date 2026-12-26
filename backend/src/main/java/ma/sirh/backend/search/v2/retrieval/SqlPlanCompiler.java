package ma.sirh.backend.search.v2.retrieval;

import java.sql.Date;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import ma.sirh.backend.search.v2.planning.SearchPlanV2;
import ma.sirh.backend.shared.CvFactProjection;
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

        var params = new SqlParameters();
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
        var params = new SqlParameters();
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
        var params = new SqlParameters(targetParams);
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
            SqlParameters params,
            Set<Long> visibleCandidateIds,
            List<Long> restrictToCandidateIds) {
        String pSv = params.addString(CvFactProjection.SUPPORTED_SCHEMA_VERSION);
        String pNv = params.addString(CvFactProjection.SUPPORTED_NORMALIZATION_VERSION);
        String pRv = params.addString(CvFactProjection.SUPPORTED_RULES_VERSION);
        String pPv = params.addString(CvFactProjection.PROJECTION_VERSION);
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
                DurationSqlCompiler.append(sql, durIdx, dur, pAsOf, params);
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
            CriterionSqlCompiler.AtomSqlExpr expr = CriterionSqlCompiler.compile(binding.atom(), durationCteIndices.get(binding.atom().id()), params);
            sql.append(",\n    ").append(expr.stateSql()).append(" AS a_").append(i).append("_st");
            sql.append(",\n    ").append(expr.signalSql()).append(" AS a_").append(i).append("_sig");
            sql.append(",\n    ").append(expr.reasonSql()).append(" AS a_").append(i).append("_rc");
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
            CriterionSqlCompiler.SharedActivitySqlExpr saExpr = CriterionSqlCompiler.compileSharedActivity(saBinding, atomBindings, params);
            sql.append(",\n    ").append(saExpr.stateSql()).append(" AS sa_").append(j).append("_st");
            sql.append(",\n    ").append(saExpr.signalSql()).append(" AS sa_").append(j).append("_sig");
            sql.append(",\n    ").append(saExpr.reasonSql()).append(" AS sa_").append(j).append("_rc");
            sql.append(",\n    ").append(saExpr.witnessIdsJsonSql()).append(" AS sa_").append(j).append("_wids");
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
            SqlParameters params) {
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

}
