package ma.sirh.backend.searchv2;

import java.sql.Types;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import ma.sirh.backend.dto.SearchPlanV2;
import ma.sirh.backend.service.CandidateImportService;
import ma.sirh.backend.service.SemanticSearchException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Set-based PostgreSQL pgvector semantic passage retrieval repository for STEP 07.
 *
 * <p>Reuses {@link SqlPlanCompiler}'s exact eligibility and per-branch viability CTEs,
 * queries only compatible 4096-dim {@code qwen/qwen3-embedding-8b} passages in
 * {@code ('experience', 'project', 'skills')} with positive vector norm, collapses
 * passages and hints deterministically to one entry per candidate via
 * {@code DISTINCT ON}, and applies the semantic candidate window in a single SQL query.</p>
 */
@Repository
public class SemanticRetrievalRepository {
    private static final Logger log = LoggerFactory.getLogger(SemanticRetrievalRepository.class);

    public record SemanticQueryResult(
            List<HybridRetrievalResult.SemanticPassageHit> hits,
            long totalEligibleWithCompatiblePassages,
            long candidatesWithoutCompatiblePassages,
            boolean truncated,
            int executedStatementCount) {}

    public record CompiledSemanticSql(
            String sql,
            MapSqlParameterSource parameters,
            List<SearchPlanV2.SemanticHint> hints) {}

    private final ObjectProvider<NamedParameterJdbcTemplate> jdbcProvider;
    private final NamedParameterJdbcTemplate directJdbc;
    private final SqlPlanCompiler sqlPlanCompiler;

    @Autowired
    public SemanticRetrievalRepository(
            ObjectProvider<NamedParameterJdbcTemplate> jdbcProvider,
            SqlPlanCompiler sqlPlanCompiler) {
        this.jdbcProvider = jdbcProvider;
        this.directJdbc = null;
        this.sqlPlanCompiler = sqlPlanCompiler;
    }

    SemanticRetrievalRepository(NamedParameterJdbcTemplate directJdbc, SqlPlanCompiler sqlPlanCompiler) {
        this.jdbcProvider = null;
        this.directJdbc = directJdbc;
        this.sqlPlanCompiler = sqlPlanCompiler;
    }

    public CompiledSemanticSql compileSemanticQuery(
            SearchPlanV2 plan,
            LocalDate asOf,
            List<SearchPlanV2.SemanticHint> mandatoryHints,
            Map<String, double[]> hintVectors,
            int semanticWindow,
            Set<Long> visibleCandidateIds) {
        if (mandatoryHints == null || mandatoryHints.isEmpty()) {
            throw new IllegalArgumentException("At least one mandatory semantic hint is required");
        }
        MapSqlParameterSource params = new MapSqlParameterSource();
        SqlPlanCompiler.EligibilityCtePrefix prefix = sqlPlanCompiler.buildEligibilityCtesForSemantic(
                plan, asOf, params, visibleCandidateIds);
        int pCounter = prefix.nextParamCounter();

        String pEmbedModel = "p" + (pCounter++);
        params.addValue(pEmbedModel, CandidateImportService.EMBEDDING_MODEL, Types.VARCHAR);
        String pDims = "p" + (pCounter++);
        params.addValue(pDims, CandidateImportService.DIMENSIONS, Types.INTEGER);
        String pSemWin = "p" + (pCounter++);
        params.addValue(pSemWin, semanticWindow, Types.INTEGER);

        StringBuilder valuesRows = new StringBuilder();
        List<String> branchViabilityWhen = new ArrayList<>();

        for (int i = 0; i < mandatoryHints.size(); i++) {
            SearchPlanV2.SemanticHint hint = mandatoryHints.get(i);
            double[] vec = hintVectors.get(hint.id());
            if (vec == null) {
                throw new IllegalArgumentException("Missing vector for semantic hint " + hint.id());
            }
            String pVec = "p" + (pCounter++);
            params.addValue(pVec, formatPgVector(vec), Types.VARCHAR);

            int groupIdx = prefix.hasStructuredBranchStates()
                    ? prefix.requiredGroupIdToIndex().getOrDefault(hint.groupId(), -1)
                    : i;
            if (prefix.hasStructuredBranchStates() && groupIdx < 0) {
                throw new IllegalArgumentException("Hint does not reference a mandatory group: " + hint.groupId());
            }
            int branchIdx = hint.branchIndex();
            if (i > 0) {
                valuesRows.append(",\n    ");
            }
            valuesRows.append("(").append(i).append(", ")
                    .append(groupIdx).append(", ")
                    .append(branchIdx).append(", CAST(:").append(pVec).append(" AS vector))");

            if (prefix.hasStructuredBranchStates()) {
                branchViabilityWhen.add(
                        "WHEN " + i + " THEN ec.rb_" + groupIdx + "_" + branchIdx + "_st <> 'C'");
            }
        }

        String viabilityPredicate = prefix.hasStructuredBranchStates()
                ? "(CASE hv.hint_idx " + String.join(" ", branchViabilityWhen) + " ELSE FALSE END)"
                : "TRUE";

        StringBuilder sql = new StringBuilder(prefix.cteSql());
        sql.append(",\nhint_vectors(hint_idx, group_idx, branch_idx, qvec) AS (\n  VALUES\n    ")
                .append(valuesRows)
                .append("\n),\ncompatible_passages AS MATERIALIZED (\n")
                .append("  SELECT\n")
                .append("    ec.candidate_id,\n")
                .append("    p.id AS passage_id,\n")
                .append("    p.ordinal AS passage_ordinal,\n")
                .append("    p.section,\n")
                .append("    p.page_refs::text AS page_refs_json,\n")
                .append("    p.embedding\n")
                .append("  FROM eligible_cands ec\n")
                .append("  JOIN cv_analyses ca ON ca.candidate_id = ec.candidate_id\n")
                .append("  JOIN cv_passages p ON p.candidate_id = ca.candidate_id\n")
                .append("  WHERE lower(ca.embedding_model) = lower(:").append(pEmbedModel).append(")\n")
                .append("    AND ca.embedding_dimensions = :").append(pDims).append("\n")
                .append("    AND p.section IN ('experience', 'project', 'skills')\n")
                .append("    AND vector_norm(p.embedding) > 0\n")
                .append("),\nbest_per_candidate AS MATERIALIZED (\n")
                .append("  SELECT DISTINCT ON (cp.candidate_id)\n")
                .append("    cp.candidate_id,\n")
                .append("    hv.hint_idx,\n")
                .append("    cp.passage_id,\n")
                .append("    cp.passage_ordinal,\n")
                .append("    cp.section,\n")
                .append("    cp.page_refs_json,\n")
                .append("    (1.0 - (cp.embedding <=> hv.qvec))::double precision AS similarity\n")
                .append("  FROM compatible_passages cp\n")
                .append("  JOIN eligible_cands ec ON ec.candidate_id = cp.candidate_id\n")
                .append("  JOIN hint_vectors hv ON ").append(viabilityPredicate).append("\n")
                .append("  ORDER BY cp.candidate_id ASC,\n")
                .append("           (1.0 - (cp.embedding <=> hv.qvec)) DESC,\n")
                .append("           hv.hint_idx ASC,\n")
                .append("           cp.passage_ordinal ASC,\n")
                .append("           cp.passage_id ASC\n")
                .append("),\nsem_ranked AS (\n")
                .append("  SELECT\n")
                .append("    b.*,\n")
                .append("    ROW_NUMBER() OVER (ORDER BY b.similarity DESC, b.candidate_id ASC) AS sem_rank\n")
                .append("  FROM best_per_candidate b\n")
                .append("),\ncoverage AS (\n")
                .append("  SELECT\n")
                .append("    (SELECT COUNT(*) FROM eligible_cands) AS eligible_total,\n")
                .append("    (SELECT COUNT(*) FROM best_per_candidate) AS sem_total,\n")
                .append("    (SELECT COUNT(DISTINCT cp.candidate_id) FROM compatible_passages cp) AS indexed_eligible_total\n")
                .append(")\n")
                .append("SELECT\n")
                .append("  cov.eligible_total,\n")
                .append("  cov.sem_total,\n")
                .append("  cov.indexed_eligible_total,\n")
                .append("  sr.candidate_id,\n")
                .append("  sr.sem_rank,\n")
                .append("  sr.similarity,\n")
                .append("  sr.hint_idx,\n")
                .append("  sr.passage_id,\n")
                .append("  sr.passage_ordinal,\n")
                .append("  sr.section,\n")
                .append("  sr.page_refs_json\n")
                .append("FROM coverage cov\n")
                .append("LEFT JOIN sem_ranked sr ON sr.sem_rank <= :").append(pSemWin).append("\n")
                .append("ORDER BY sr.sem_rank ASC");

        return new CompiledSemanticSql(sql.toString(), params, mandatoryHints);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 15)
    public SemanticQueryResult execute(CompiledSemanticSql compiled, int semanticWindow) {
        NamedParameterJdbcTemplate jdbc = directJdbc != null ? directJdbc : jdbcProvider.getObject();
        List<HybridRetrievalResult.SemanticPassageHit> hits = new ArrayList<>();
        long[] counts = new long[] {0L, 0L, 0L}; // eligible_total, sem_total, indexed_eligible_total

        try {
            jdbc.query(compiled.sql(), compiled.parameters(), rs -> {
                counts[0] = rs.getLong("eligible_total");
                counts[1] = rs.getLong("sem_total");
                counts[2] = rs.getLong("indexed_eligible_total");
                Object cidObj = rs.getObject("candidate_id");
                if (cidObj == null) {
                    return;
                }
                int hintIdx = rs.getInt("hint_idx");
                SearchPlanV2.SemanticHint winningHint = compiled.hints().get(hintIdx);
                hits.add(new HybridRetrievalResult.SemanticPassageHit(
                        rs.getLong("candidate_id"),
                        rs.getInt("sem_rank"),
                        rs.getDouble("similarity"),
                        winningHint.id(),
                        winningHint.groupId(),
                        winningHint.branchIndex(),
                        winningHint.atomIds(),
                        rs.getLong("passage_id"),
                        rs.getInt("passage_ordinal"),
                        rs.getString("section"),
                        rs.getString("page_refs_json")));
            });
        } catch (DataAccessException error) {
            log.warn("STEP 07 semantic pgvector retrieval failed: {}", error.getClass().getSimpleName());
            throw new SemanticSearchException(500, "Échec de la récupération sémantique pgvector");
        }

        long withoutCompatible = Math.max(0L, counts[0] - counts[2]);
        boolean truncated = counts[1] > semanticWindow;
        return new SemanticQueryResult(List.copyOf(hits), counts[1], withoutCompatible, truncated, 1);
    }

    @Transactional(readOnly = true, timeout = 15)
    public List<String> explainAnalyze(CompiledSemanticSql compiled) {
        NamedParameterJdbcTemplate jdbc = directJdbc != null ? directJdbc : jdbcProvider.getObject();
        String explainSql = "EXPLAIN (ANALYZE, BUFFERS, FORMAT TEXT)\n" + compiled.sql();
        return jdbc.query(explainSql, compiled.parameters(), (rs, rowNum) -> rs.getString(1));
    }

    static String formatPgVector(double[] vector) {
        double[] normalized = validateAndNormalize(vector);
        StringBuilder sb = new StringBuilder(normalized.length * 4 + 2);
        sb.append('[');
        for (int i = 0; i < normalized.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(normalized[i]);
        }
        return sb.append(']').toString();
    }

    static double[] validateAndNormalize(double[] vector) {
        if (vector == null || vector.length != CandidateImportService.DIMENSIONS) {
            throw new IllegalArgumentException("Embedding vector must have exactly 4096 coordinates");
        }
        double normSq = 0.0;
        for (double v : vector) {
            if (!Double.isFinite(v)) {
                throw new IllegalArgumentException("Embedding vector contains non-finite values");
            }
            normSq += v * v;
        }
        double norm = Math.sqrt(normSq);
        if (!Double.isFinite(norm) || norm <= 0.0) {
            throw new IllegalArgumentException("Embedding vector must have positive L2 norm");
        }
        double[] unit = new double[vector.length];
        for (int i = 0; i < vector.length; i++) {
            unit[i] = vector[i] / norm;
        }
        return unit;
    }
}
