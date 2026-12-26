package ma.sirh.backend.search.v2.retrieval;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import ma.sirh.backend.search.SearchV2Request;
import ma.sirh.backend.search.v2.planning.SearchPlanV2;
import ma.sirh.backend.search.v2.planning.SearchPlanV2Client;
import ma.sirh.backend.shared.EmbeddingVectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** Plans and retrieves structured and semantic candidates, then fuses their ranks. */
@Service
public class HybridRetrievalCoordinator {
    private static final Logger log = LoggerFactory.getLogger(HybridRetrievalCoordinator.class);
    private final SearchPlanV2Client plannerClient;
    private final QueryEmbeddingProvider embeddingProvider;
    private final SqlPlanCompiler sqlPlanCompiler;
    private final HybridDbExecutor dbExecutor;

    public HybridRetrievalCoordinator(
            SearchPlanV2Client plannerClient,
            QueryEmbeddingProvider embeddingProvider,
            SqlPlanCompiler sqlPlanCompiler,
            HybridDbExecutor dbExecutor) {
        this.plannerClient = plannerClient;
        this.embeddingProvider = embeddingProvider;
        this.sqlPlanCompiler = sqlPlanCompiler;
        this.dbExecutor = dbExecutor;
    }

    /** Entry point 1: Natural-language query -> 1 STEP 05 planner call -> hybrid retrieval. */
    public HybridRetrievalResult planAndRetrieve(String query, HybridRetrievalRequest request) {
        return planAndRetrieve(query, List.of(), false, request);
    }

    /** Entry point 1b: Query with confirmed recruiter clarifications / forceReady -> hybrid retrieval. */
    public HybridRetrievalResult planAndRetrieve(
            String query,
            List<SearchV2Request.ClarificationAnswer> clarifications,
            boolean forceReady,
            HybridRetrievalRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("HybridRetrievalRequest is required");
        }
        long planStart = System.nanoTime();
        SearchPlanV2 plan = (clarifications == null || clarifications.isEmpty()) && !forceReady
                ? plannerClient.prepareSearchV2(query)
                : plannerClient.prepareSearchV2(query, clarifications, forceReady);
        long plannerMs = (System.nanoTime() - planStart) / 1_000_000L;
        return executePlan(plan, request, null, 1, plannerMs);
    }

    /** Entry point 2: Pre-validated SearchPlanV2 -> 0 planner calls -> Qwen hint embedding -> hybrid retrieval. */
    public HybridRetrievalResult retrieve(SearchPlanV2 plan, HybridRetrievalRequest request) {
        return executePlan(plan, request, null, 0, 0L);
    }

    /** Entry point 3: Deterministic offline test entry -> 0 planner calls, 0 embedding network calls. */
    public HybridRetrievalResult retrieveWithVectors(
            SearchPlanV2 plan,
            HybridRetrievalRequest request,
            Map<String, double[]> precomputedHintVectors) {
        if (precomputedHintVectors == null) {
            throw new IllegalArgumentException("precomputedHintVectors map must not be null");
        }
        return executePlan(plan, request, precomputedHintVectors, 0, 0L);
    }

    private HybridRetrievalResult executePlan(
            SearchPlanV2 plan,
            HybridRetrievalRequest request,
            Map<String, double[]> precomputedVectors,
            int plannerCallCount,
            long plannerMs) {
        if (plan == null) {
            throw new IllegalArgumentException("SearchPlanV2 is required");
        }
        if (request == null) {
            throw new IllegalArgumentException("HybridRetrievalRequest is required");
        }
        plan.validate(null);

        // 1. Clarification bypasses all embeddings and candidate SQL (H01).
        if ("needs_clarification".equals(plan.status())) {
            return new HybridRetrievalResult(
                    plan.schemaVersion(),
                    request.asOf(),
                    HybridRetrievalResult.Status.CLARIFICATION_REQUIRED,
                    HybridRetrievalResult.SourceMode.NONE,
                    plan,
                    plan.clarification(),
                    null,
                    HybridRetrievalResult.FusedPage.empty(request.page(), request.size()),
                    List.of(),
                    SqlRetrievalResult.BucketPage.empty(request.unresolvedPage(), request.unresolvedSize()),
                    HybridRetrievalResult.CoverageInfo.empty(request.sqlWindow(), request.semanticWindow(), request.rrfK()),
                    new HybridRetrievalResult.Telemetry(plannerCallCount, 0, 0, 0L, 0L, 0L));
        }

        // 2. Select ONLY positive mandatory semantic hints (exclude preference-only p* hints — H15).
        Set<String> requiredGroupIds = new HashSet<>();
        for (SearchPlanV2.CriterionGroup rg : plan.requiredGroups()) {
            requiredGroupIds.add(rg.id());
        }
        List<SearchPlanV2.SemanticHint> mandatoryHints = plan.semanticHints().stream()
                .filter(h -> requiredGroupIds.contains(h.groupId()))
                .toList();

        boolean hasStructured = sqlPlanCompiler.hasStructuredMandatoryAtom(plan);

        // 3. Semantic-only plan lacking any usable mandatory hint -> controlled unavailable status (H07).
        if (!hasStructured && mandatoryHints.isEmpty()) {
            return new HybridRetrievalResult(
                    plan.schemaVersion(),
                    request.asOf(),
                    HybridRetrievalResult.Status.INCOMPLETE_UNAVAILABLE,
                    HybridRetrievalResult.SourceMode.NONE,
                    plan,
                    null,
                    "Plan purement sémantique sans indices sémantiques obligatoires exploitables",
                    HybridRetrievalResult.FusedPage.empty(request.page(), request.size()),
                    List.of(),
                    SqlRetrievalResult.BucketPage.empty(request.unresolvedPage(), request.unresolvedSize()),
                    HybridRetrievalResult.CoverageInfo.empty(request.sqlWindow(), request.semanticWindow(), request.rrfK()),
                    new HybridRetrievalResult.Telemetry(plannerCallCount, 0, 0, 0L, 0L, 0L));
        }

        // 4. Obtain validated 4096-dim unit vectors strictly OUTSIDE any DB transaction!
        Map<String, double[]> validatedVectors = Map.of();
        int embeddingBatches = 0;
        long embedStart = System.nanoTime();
        if (!mandatoryHints.isEmpty()) {
            if (precomputedVectors != null) {
                Map<String, double[]> checked = new LinkedHashMap<>();
                for (SearchPlanV2.SemanticHint hint : mandatoryHints) {
                    double[] raw = precomputedVectors.get(hint.id());
                    if (raw == null) {
                        throw new IllegalArgumentException("Missing precomputed vector for hint: " + hint.id());
                    }
                    checked.put(hint.id(), EmbeddingVectors.normalize(raw));
                }
                validatedVectors = Map.copyOf(checked);
            } else {
                List<QueryEmbeddingProvider.HintInput> inputs = mandatoryHints.stream()
                        .map(h -> new QueryEmbeddingProvider.HintInput(h.id(), h.text()))
                        .toList();
                QueryEmbeddingProvider.BatchResult batchResult = embeddingProvider.embedHints(inputs);
                validatedVectors = batchResult.vectorsByHintId();
                embeddingBatches = batchResult.providerBatchCount();
            }
        }
        long embedMs = (System.nanoTime() - embedStart) / 1_000_000L;

        // 5. Execute read-only DB retrieval + RRF fusion inside one REPEATABLE_READ snapshot.
        long dbStart = System.nanoTime();
        HybridRetrievalResult result = dbExecutor.executeSnapshot(
                plan,
                request,
                mandatoryHints,
                validatedVectors,
                plannerCallCount,
                embeddingBatches);
        long dbMs = (System.nanoTime() - dbStart) / 1_000_000L;
        HybridRetrievalResult.Telemetry t = result.telemetry();
        log.info(
                "search_v2_retrieval status={} planner_ms={} embed_ms={} db_ms={} (sql_ms={} semantic_ms={} fusion_ms={}) union_size={}",
                result.status(),
                plannerMs,
                embedMs,
                dbMs,
                t != null ? t.sqlElapsedMs() : 0L,
                t != null ? t.semanticElapsedMs() : 0L,
                t != null ? t.fusionElapsedMs() : 0L,
                result.coverage() != null ? result.coverage().unionSize() : 0);
        return result;
    }
}
