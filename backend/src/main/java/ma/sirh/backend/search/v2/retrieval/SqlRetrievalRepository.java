package ma.sirh.backend.search.v2.retrieval;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import ma.sirh.backend.search.SemanticSearchException;
import ma.sirh.backend.search.v2.planning.SearchPlanV2;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read-only PostgreSQL repository executing compiled STEP 06 plans in a single
 * repeatable-read SQL statement (zero N+1 queries, zero raw CV prose returned).
 */
@Repository
public class SqlRetrievalRepository {
    private static final Logger log = LoggerFactory.getLogger(SqlRetrievalRepository.class);
    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {};

    private final ObjectProvider<NamedParameterJdbcTemplate> jdbcProvider;
    private final NamedParameterJdbcTemplate directJdbc;
    private final ObjectMapper mapper;

    @Autowired
    public SqlRetrievalRepository(
            ObjectProvider<NamedParameterJdbcTemplate> jdbcProvider,
            ObjectMapper mapper) {
        this.jdbcProvider = jdbcProvider;
        this.directJdbc = null;
        this.mapper = mapper;
    }

    SqlRetrievalRepository(NamedParameterJdbcTemplate directJdbc, ObjectMapper mapper) {
        this.jdbcProvider = null;
        this.directJdbc = directJdbc;
        this.mapper = mapper;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 15)
    public SqlRetrievalResult execute(CompiledSqlPlan compiled, SqlRetrievalRequest request) {
        NamedParameterJdbcTemplate jdbc = directJdbc != null ? directJdbc : jdbcProvider.getObject();

        List<SqlRetrievalResult.CandidateRetrievalEntry> hitItems = new ArrayList<>();
        List<SqlRetrievalResult.CandidateRetrievalEntry> unresolvedItems = new ArrayList<>();
        long[] totals = new long[] {0L, 0L};

        try {
            jdbc.query(compiled.mainQuerySql(), compiled.parameters(), rs -> {
                totals[0] = rs.getLong("hit_total");
                totals[1] = rs.getLong("unres_total");
                Object candidateIdObj = rs.getObject("candidate_id");
                if (candidateIdObj == null) {
                    return;
                }
                SqlRetrievalResult.CandidateRetrievalEntry entry = mapRow(rs, compiled);
                String bucket = rs.getString("bucket");
                if ("HIT".equals(bucket)) {
                    hitItems.add(entry);
                } else {
                    unresolvedItems.add(entry);
                }
            });
        } catch (DataAccessException error) {
            // Never log bound parameter values, CV data, or raw recruiter queries.
            log.warn("STEP 06 SQL retrieval failed: {}", error.getClass().getSimpleName());
            throw new SemanticSearchException(500, "Échec de la récupération SQL structurée");
        }

        SqlRetrievalResult.BucketPage hitPage = buildPage(hitItems, request.hitPage(), request.hitSize(), totals[0]);
        SqlRetrievalResult.BucketPage unresPage = buildPage(
                unresolvedItems, request.unresolvedPage(), request.unresolvedSize(), totals[1]);

        return new SqlRetrievalResult(
                compiled.plan().schemaVersion(),
                request.asOf(),
                SqlRetrievalResult.Status.EXECUTED,
                compiled.plan(),
                null,
                hitPage,
                unresPage,
                compiled.plan().semanticHints(),
                1);
    }

    /**
     * Executes PostgreSQL {@code EXPLAIN (ANALYZE, BUFFERS, FORMAT TEXT)} on a compiled
     * plan inside a read-only transaction (for diagnostic/performance verification only).
     */
    @Transactional(readOnly = true, timeout = 15)
    public List<String> explainAnalyze(CompiledSqlPlan compiled) {
        NamedParameterJdbcTemplate jdbc = directJdbc != null ? directJdbc : jdbcProvider.getObject();
        String explainSql = "EXPLAIN (ANALYZE, BUFFERS, FORMAT TEXT)\n" + compiled.mainQuerySql();
        return jdbc.query(explainSql, compiled.parameters(), (rs, rowNum) -> rs.getString(1));
    }

    /**
     * Batched Step 06 evidence lookup for semantic-only hits outside the SQL window (1 query, zero N+1).
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 15)
    Map<Long, SqlRetrievalResult.CandidateRetrievalEntry> fetchEvidenceBatch(CompiledSqlPlan compiled) {
        NamedParameterJdbcTemplate jdbc = directJdbc != null ? directJdbc : jdbcProvider.getObject();
        Map<Long, SqlRetrievalResult.CandidateRetrievalEntry> result = new java.util.LinkedHashMap<>();
        try {
            jdbc.query(compiled.mainQuerySql(), compiled.parameters(), rs -> {
                SqlRetrievalResult.CandidateRetrievalEntry entry = mapRow(rs, compiled);
                result.put(entry.candidateId(), entry);
            });
        } catch (DataAccessException error) {
            log.warn("STEP 07 batched SQL evidence lookup failed: {}", error.getClass().getSimpleName());
            throw new SemanticSearchException(500, "Échec de la récupération des preuves SQL");
        }
        return result;
    }

    private SqlRetrievalResult.CandidateRetrievalEntry mapRow(ResultSet rs, CompiledSqlPlan compiled)
            throws SQLException {
        long candidateId = rs.getLong("candidate_id");
        int sqlRank = rs.getInt("bucket_rank");
        int suppMand = rs.getInt("supp_mand_cnt");
        int sigMand = rs.getInt("sig_mand_cnt");
        int suppPref = rs.getInt("supp_pref_cnt");
        EvidenceState overallReq = EvidenceState.fromCode(rs.getString("overall_req_st"));

        List<SqlRetrievalResult.AtomEvaluation> atomEvals = new ArrayList<>();
        List<String> unresolvedAtomIds = new ArrayList<>();
        Set<SqlReasonCode> reasonCodes = new LinkedHashSet<>();

        for (CompiledSqlPlan.AtomBinding binding : compiled.atomBindings()) {
            int i = binding.index();
            SearchPlanV2.Atom atom = binding.atom();
            EvidenceState st = EvidenceState.fromCode(rs.getString("a_" + i + "_st"));
            boolean sig = rs.getInt("a_" + i + "_sig") == 1;
            String rcStr = rs.getString("a_" + i + "_rc");
            SqlReasonCode rc = rcStr == null ? null : SqlReasonCode.valueOf(rcStr);
            if (rc != null) {
                reasonCodes.add(rc);
            }
            if (st == EvidenceState.UNKNOWN) {
                unresolvedAtomIds.add(atom.id());
            }

            SqlRetrievalResult.DurationMetrics durMetrics = null;
            List<String> evidenceRefs = List.of();
            Integer dIdx = compiled.durationCteIndices().get(atom.id());
            if (dIdx != null) {
                int guar = rs.getInt("d_" + dIdx + "_guar");
                int knownPoss = rs.getInt("d_" + dIdx + "_poss");
                int qualCnt = rs.getInt("d_" + dIdx + "_qcnt");
                int unresCnt = rs.getInt("d_" + dIdx + "_ucnt");
                List<String> qualIds = parseStringList(rs.getString("d_" + dIdx + "_qids"));
                List<String> unresIds = parseStringList(rs.getString("d_" + dIdx + "_uids"));
                boolean complete = unresCnt == 0;
                Integer possible = qualCnt == 0
                        ? Integer.valueOf(0)
                        : (complete ? Integer.valueOf(knownPoss) : null);
                durMetrics = new SqlRetrievalResult.DurationMetrics(
                        guar, knownPoss, possible, complete, qualIds, unresIds);
                evidenceRefs = qualIds;
            }

            atomEvals.add(new SqlRetrievalResult.AtomEvaluation(
                    atom.id(), atom.kind(), st, sig, rc, evidenceRefs, durMetrics));
        }

        List<SqlRetrievalResult.SharedActivityEvaluation> saEvals = new ArrayList<>();
        for (CompiledSqlPlan.SharedActivityBinding saBinding : compiled.sharedActivityBindings()) {
            int j = saBinding.index();
            EvidenceState st = EvidenceState.fromCode(rs.getString("sa_" + j + "_st"));
            boolean sig = rs.getInt("sa_" + j + "_sig") == 1;
            String rcStr = rs.getString("sa_" + j + "_rc");
            SqlReasonCode rc = rcStr == null ? null : SqlReasonCode.valueOf(rcStr);
            if (rc != null) {
                reasonCodes.add(rc);
            }
            List<String> witnessIds = parseStringList(rs.getString("sa_" + j + "_wids"));
            saEvals.add(new SqlRetrievalResult.SharedActivityEvaluation(
                    saBinding.constraint().id(), st, sig, rc, witnessIds));
        }

        List<SqlRetrievalResult.GroupEvaluation> groupEvals = new ArrayList<>();
        readGroupEvals(rs, "r", compiled.requiredGroupBindings(), groupEvals);
        readGroupEvals(rs, "p", compiled.preferenceGroupBindings(), groupEvals);

        return new SqlRetrievalResult.CandidateRetrievalEntry(
                candidateId,
                sqlRank,
                suppMand,
                sigMand,
                suppPref,
                overallReq,
                atomEvals,
                saEvals,
                groupEvals,
                unresolvedAtomIds,
                List.copyOf(reasonCodes));
    }

    private void readGroupEvals(
            ResultSet rs,
            String prefix,
            List<CompiledSqlPlan.GroupBinding> bindings,
            List<SqlRetrievalResult.GroupEvaluation> target) throws SQLException {
        String gPrefix = "r".equals(prefix) ? "rg_" : "pg_";
        for (CompiledSqlPlan.GroupBinding gb : bindings) {
            EvidenceState gState = EvidenceState.fromCode(rs.getString(gPrefix + gb.index() + "_st"));
            boolean gSig = rs.getInt(gPrefix + gb.index() + "_sig") == 1;
            List<EvidenceState> branchStates = new ArrayList<>();
            Integer bestBranch = null;
            for (CompiledSqlPlan.BranchBinding bb : gb.branches()) {
                String colBase = prefix + "b_" + gb.index() + "_" + bb.branchIndex();
                EvidenceState bState = EvidenceState.fromCode(rs.getString(colBase + "_st"));
                boolean bSig = rs.getInt(colBase + "_sig") == 1;
                branchStates.add(bState);
                if (bestBranch == null && bState == EvidenceState.SUPPORTED) {
                    bestBranch = bb.branchIndex();
                } else if (bestBranch == null && bState == EvidenceState.UNKNOWN && bSig) {
                    bestBranch = bb.branchIndex();
                }
            }
            target.add(new SqlRetrievalResult.GroupEvaluation(
                    gb.group().id(), gb.preference(), gState, gSig, bestBranch, branchStates));
        }
    }

    private List<String> parseStringList(String json) {
        if (json == null || json.isBlank() || "[]".equals(json)) {
            return List.of();
        }
        try {
            return mapper.readValue(json, STRING_LIST);
        } catch (JsonProcessingException error) {
            return List.of();
        }
    }

    private static SqlRetrievalResult.BucketPage buildPage(
            List<SqlRetrievalResult.CandidateRetrievalEntry> items,
            int page,
            int size,
            long totalElements) {
        int totalPages = totalElements == 0 ? 0 : (int) ((totalElements + size - 1) / size);
        boolean hasNext = (page + 1) < totalPages;
        return new SqlRetrievalResult.BucketPage(
                List.copyOf(items),
                page,
                size,
                totalElements,
                totalPages,
                hasNext,
                hasNext ? page + 1 : null);
    }
}
