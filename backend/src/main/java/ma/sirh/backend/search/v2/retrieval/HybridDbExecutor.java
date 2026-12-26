package ma.sirh.backend.search.v2.retrieval;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import ma.sirh.backend.search.v2.planning.SearchPlanV2;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Executes STEP 07 read-only PostgreSQL retrieval (SQL window + independent
 * pgvector semantic window + batched evidence lookup for semantic-only hits)
 * inside one coherent {@code REPEATABLE_READ} snapshot, strictly AFTER all
 * OpenRouter/FastAPI provider calls have finished.
 */
@Component
public class HybridDbExecutor {
    private final SqlPlanCompiler sqlPlanCompiler;
    private final SqlRetrievalRepository sqlRepository;
    private final SemanticRetrievalRepository semanticRepository;

    public HybridDbExecutor(
            SqlPlanCompiler sqlPlanCompiler,
            SqlRetrievalRepository sqlRepository,
            SemanticRetrievalRepository semanticRepository) {
        this.sqlPlanCompiler = sqlPlanCompiler;
        this.sqlRepository = sqlRepository;
        this.semanticRepository = semanticRepository;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 20)
    public HybridRetrievalResult executeSnapshot(
            SearchPlanV2 plan,
            HybridRetrievalRequest request,
            List<SearchPlanV2.SemanticHint> mandatoryHints,
            Map<String, double[]> hintVectors,
            int plannerCallCount,
            int embeddingBatchCallCount) {
        boolean hasStructured = sqlPlanCompiler.hasStructuredMandatoryAtom(plan);
        boolean runSemantic = !mandatoryHints.isEmpty() && hintVectors != null && !hintVectors.isEmpty();

        int sqlStmtCount = 0;
        long sqlElapsedMs = 0L;
        long semElapsedMs = 0L;

        // 1. Step 06 SQL retrieval window (ranks 1..sqlWindow) + unresolvedOnly bucket
        SqlRetrievalResult sqlResult = null;
        List<Long> sqlOrderedIds = List.of();
        Map<Long, SqlRetrievalResult.CandidateRetrievalEntry> sqlEvidenceById = new LinkedHashMap<>();
        long sqlSourceTotal = 0L;
        SqlRetrievalResult.BucketPage unresolvedPage = SqlRetrievalResult.BucketPage.empty(
                request.unresolvedPage(), request.unresolvedSize());

        if (hasStructured) {
            long t0 = System.nanoTime();
            SqlRetrievalRequest sqlReq = new SqlRetrievalRequest(
                    request.asOf(),
                    0,
                    Math.min(request.sqlWindow(), SqlRetrievalRequest.MAX_PAGE_SIZE),
                    request.unresolvedPage(),
                    request.unresolvedSize());
            // Support sqlWindow > 100 by compiling directly against requested sqlWindow depth
            CompiledSqlPlan compiledSql = compileSqlWindow(plan, request);
            sqlResult = sqlRepository.execute(compiledSql, sqlReq);
            sqlElapsedMs = (System.nanoTime() - t0) / 1_000_000L;
            sqlStmtCount += sqlResult.executedStatementCount();
            sqlSourceTotal = sqlResult.sqlHits().totalElements();
            unresolvedPage = sqlResult.unresolvedOnly();
            List<Long> ids = new ArrayList<>(sqlResult.sqlHits().items().size());
            for (SqlRetrievalResult.CandidateRetrievalEntry entry : sqlResult.sqlHits().items()) {
                ids.add(entry.candidateId());
                sqlEvidenceById.put(entry.candidateId(), entry);
            }
            sqlOrderedIds = ids;
        }

        // 2. Independent pgvector semantic retrieval window across all eligible indexed CVs
        SemanticRetrievalRepository.SemanticQueryResult semResult = null;
        List<Long> semOrderedIds = List.of();
        Map<Long, HybridRetrievalResult.SemanticPassageHit> semHitById = new LinkedHashMap<>();
        long semSourceTotal = 0L;
        long withoutCompatiblePassages = 0L;

        if (runSemantic) {
            long t0 = System.nanoTime();
            SemanticRetrievalRepository.CompiledSemanticSql compiledSem = semanticRepository.compileSemanticQuery(
                    plan,
                    request.asOf(),
                    mandatoryHints,
                    hintVectors,
                    request.semanticWindow(),
                    request.visibleCandidateIds());
            semResult = semanticRepository.execute(compiledSem, request.semanticWindow());
            semElapsedMs = (System.nanoTime() - t0) / 1_000_000L;
            sqlStmtCount += semResult.executedStatementCount();
            semSourceTotal = semResult.totalEligibleWithCompatiblePassages();
            withoutCompatiblePassages = semResult.candidatesWithoutCompatiblePassages();
            List<Long> ids = new ArrayList<>(semResult.hits().size());
            for (HybridRetrievalResult.SemanticPassageHit hit : semResult.hits()) {
                ids.add(hit.candidateId());
                semHitById.put(hit.candidateId(), hit);
            }
            semOrderedIds = ids;
        }

        // 3. Deterministic candidate-level UNION + RRF fusion over full source windows
        long f0 = System.nanoTime();
        ReciprocalRankFusion.FusionOutput fused = ReciprocalRankFusion.fuse(
                sqlOrderedIds,
                semOrderedIds,
                request.rrfK(),
                request.sqlWindow(),
                request.semanticWindow());

        // 4. Batched Step 06 evidence lookup ONLY for semantic-only hits outside the SQL window (H17, H29)
        if (hasStructured && !semOrderedIds.isEmpty()) {
            List<Long> missingSqlEvidenceIds = new ArrayList<>();
            for (ReciprocalRankFusion.FusedRank rank : fused.items()) {
                if (!sqlEvidenceById.containsKey(rank.candidateId())) {
                    missingSqlEvidenceIds.add(rank.candidateId());
                }
            }
            if (!missingSqlEvidenceIds.isEmpty()) {
                CompiledSqlPlan batchLookup = sqlPlanCompiler.compileEvidenceLookup(
                        plan, request.asOf(), missingSqlEvidenceIds);
                Map<Long, SqlRetrievalResult.CandidateRetrievalEntry> fetched =
                        sqlRepository.fetchEvidenceBatch(batchLookup);
                sqlEvidenceById.putAll(fetched);
                sqlStmtCount += 1;
            }
        }

        // 5. Assemble compact HybridCandidateEntry list preserving true SQL evidence & missing ranks
        List<HybridRetrievalResult.HybridCandidateEntry> allEntries = new ArrayList<>(fused.items().size());
        for (ReciprocalRankFusion.FusedRank rank : fused.items()) {
            long cid = rank.candidateId();
            SqlRetrievalResult.CandidateRetrievalEntry sqlEv = sqlEvidenceById.get(cid);
            HybridRetrievalResult.SemanticPassageHit semEv = semHitById.get(cid);
            List<String> unresolvedAtoms = sqlEv != null
                    ? sqlEv.unresolvedAtomIds()
                    : plan.atoms().stream().map(SearchPlanV2.Atom::id).toList();
            Set<SqlReasonCode> reasons = new LinkedHashSet<>();
            if (sqlEv != null) {
                reasons.addAll(sqlEv.reasonCodes());
            } else if (!hasStructured) {
                reasons.add(SqlReasonCode.SEMANTIC_ONLY);
            }
            allEntries.add(new HybridRetrievalResult.HybridCandidateEntry(
                    cid,
                    rank.position(),
                    rank.rrfScore(),
                    rank.sqlContribution(),
                    rank.semanticContribution(),
                    rank.sqlRank(),
                    rank.semanticRank(),
                    rank.sqlRank() != null,
                    rank.semanticRank() != null,
                    sqlEv,
                    semEv,
                    unresolvedAtoms,
                    List.copyOf(reasons)));
        }
        long fusionElapsedMs = (System.nanoTime() - f0) / 1_000_000L;

        HybridRetrievalResult.SourceMode sourceMode = hasStructured && runSemantic
                ? HybridRetrievalResult.SourceMode.HYBRID
                : hasStructured
                        ? HybridRetrievalResult.SourceMode.SQL_ONLY
                        : HybridRetrievalResult.SourceMode.SEMANTIC_ONLY;

        HybridRetrievalResult.CoverageInfo coverage = new HybridRetrievalResult.CoverageInfo(
                sqlSourceTotal,
                request.sqlWindow(),
                fused.sqlWindowReturned(),
                sqlSourceTotal > request.sqlWindow() || fused.sqlTruncated(),
                semSourceTotal,
                request.semanticWindow(),
                fused.semanticWindowReturned(),
                (semResult != null && semResult.truncated()) || fused.semanticTruncated(),
                withoutCompatiblePassages,
                fused.unionSize(),
                request.rrfK());

        return new HybridRetrievalResult(
                plan.schemaVersion(),
                request.asOf(),
                HybridRetrievalResult.Status.EXECUTED,
                sourceMode,
                plan,
                null,
                null,
                HybridRetrievalResult.FusedPage.fromAll(allEntries, request.page(), request.size()),
                List.copyOf(allEntries),
                unresolvedPage,
                coverage,
                new HybridRetrievalResult.Telemetry(
                        plannerCallCount,
                        embeddingBatchCallCount,
                        sqlStmtCount,
                        sqlElapsedMs,
                        semElapsedMs,
                        fusionElapsedMs));
    }

    private CompiledSqlPlan compileSqlWindow(SearchPlanV2 plan, HybridRetrievalRequest request) {
        return sqlPlanCompiler.compileForWindow(
                plan,
                request.asOf(),
                request.sqlWindow(),
                request.unresolvedPage(),
                request.unresolvedSize(),
                request.visibleCandidateIds());
    }
}
