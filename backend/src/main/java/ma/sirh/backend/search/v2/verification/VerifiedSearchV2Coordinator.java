package ma.sirh.backend.search.v2.verification;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import ma.sirh.backend.search.SearchV2Request;
import ma.sirh.backend.search.v2.planning.SearchPlanV2;
import ma.sirh.backend.search.v2.retrieval.HybridRetrievalCoordinator;
import ma.sirh.backend.search.v2.retrieval.HybridRetrievalRequest;
import ma.sirh.backend.search.v2.retrieval.HybridRetrievalResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** Orchestrates V2 hybrid retrieval and evidence verification for the candidate search API. */
@Service
public class VerifiedSearchV2Coordinator {
    private static final Logger log = LoggerFactory.getLogger(VerifiedSearchV2Coordinator.class);
    private final HybridRetrievalCoordinator hybridCoordinator;
    private final VerificationEvidenceLoader evidenceLoader;
    private final VerificationExecutor executor;

    public VerifiedSearchV2Coordinator(
            HybridRetrievalCoordinator hybridCoordinator,
            VerificationEvidenceLoader evidenceLoader,
            CandidateVerifierV2Provider verifierProvider,
            ObjectMapper mapper) {
        this.hybridCoordinator = hybridCoordinator;
        this.evidenceLoader = evidenceLoader;
        this.executor = new VerificationExecutor(verifierProvider, mapper);
    }

    /** Entry point 1: Natural-language query -> Step 07 hybrid retrieval -> Step 08 verification. */
    public VerifiedSearchV2Result searchAndVerify(
            String query,
            HybridRetrievalRequest retrievalRequest,
            VerificationV2Request verifyRequest) {
        return searchAndVerify(query, List.of(), false, retrievalRequest, verifyRequest);
    }

    /** Entry point 1b: Query with confirmed clarifications / forceReady -> hybrid retrieval -> verification. */
    public VerifiedSearchV2Result searchAndVerify(
            String query,
            List<SearchV2Request.ClarificationAnswer> clarifications,
            boolean forceReady,
            HybridRetrievalRequest retrievalRequest,
            VerificationV2Request verifyRequest) {
        if (verifyRequest == null) {
            throw new IllegalArgumentException("VerificationV2Request is required");
        }
        long totalStart = System.nanoTime();
        HybridRetrievalResult shortlist = (clarifications == null || clarifications.isEmpty()) && !forceReady
                ? hybridCoordinator.planAndRetrieve(query, retrievalRequest)
                : hybridCoordinator.planAndRetrieve(query, clarifications, forceReady, retrievalRequest);
        long retrievalMs = (System.nanoTime() - totalStart) / 1_000_000L;
        VerifiedSearchV2Result result = verifyShortlistInternal(shortlist, verifyRequest, true, retrievalMs);
        long totalMs = (System.nanoTime() - totalStart) / 1_000_000L;
        log.info(
                "search_v2_total status={} retrieval_ms={} verify_total_ms={} total_ms={}",
                result.overallStatus(),
                retrievalMs,
                result.telemetry() != null ? result.telemetry().elapsedMs() : 0L,
                totalMs);
        return result;
    }

    /**
     * Entry point 2: Direct handoff from an existing Step 07 {@link HybridRetrievalResult}.
     * Never replans, recomputes embeddings, reruns SQL retrieval, or refetches rankings (V02).
     */
    public VerifiedSearchV2Result verifyShortlist(
            HybridRetrievalResult shortlist,
            VerificationV2Request verifyRequest) {
        return verifyShortlistInternal(shortlist, verifyRequest, false, 0L);
    }

    /** Entry point 3: Deterministic offline end-to-end run using precomputed 4096-dim vectors. */
    public VerifiedSearchV2Result verifyPlanWithVectors(
            SearchPlanV2 plan,
            HybridRetrievalRequest retrievalRequest,
            Map<String, double[]> precomputedHintVectors,
            VerificationV2Request verifyRequest) {
        if (verifyRequest == null) {
            throw new IllegalArgumentException("VerificationV2Request is required");
        }
        HybridRetrievalResult shortlist = hybridCoordinator.retrieveWithVectors(
                plan, retrievalRequest, precomputedHintVectors);
        return verifyShortlistInternal(shortlist, verifyRequest, false, 0L);
    }

    private VerifiedSearchV2Result verifyShortlistInternal(
            HybridRetrievalResult shortlist,
            VerificationV2Request request,
            boolean includeUpstreamTelemetry,
            long upstreamRetrievalMs) {
        if (shortlist == null) {
            throw new IllegalArgumentException("HybridRetrievalResult shortlist is required");
        }
        if (request == null) {
            throw new IllegalArgumentException("VerificationV2Request is required");
        }
        if (shortlist.plan() == null) {
            throw new IllegalArgumentException("Shortlist must carry its original validated SearchPlanV2");
        }
        if (shortlist.referenceDate() == null) {
            throw new IllegalArgumentException("Shortlist must carry a pinned referenceDate (as_of)");
        }

        long startedNanos = System.nanoTime();
        long deadlineNanos = startedNanos + request.deadlineMs() * 1_000_000L;

        SearchPlanV2 plan = shortlist.plan();
        plan.validate(null);

        int plannerCalls = includeUpstreamTelemetry && shortlist.telemetry() != null
                ? shortlist.telemetry().plannerCallCount() : 0;
        int embeddingCalls = includeUpstreamTelemetry && shortlist.telemetry() != null
                ? shortlist.telemetry().embeddingBatchCallCount() : 0;

        // 1. Clarification returns immediately with 0 DB reads and 0 verification calls (V01).
        if (shortlist.status() == HybridRetrievalResult.Status.CLARIFICATION_REQUIRED
                || "needs_clarification".equals(plan.status())) {
            return new VerifiedSearchV2Result(
                    VerificationV2WireModels.EXPECTED_SCHEMA_VERSION,
                    shortlist.referenceDate(),
                    VerifiedSearchV2Result.OverallStatus.CLARIFICATION_REQUIRED,
                    plan,
                    shortlist.clarification() != null ? shortlist.clarification() : plan.clarification(),
                    shortlist.diagnosticMessage(),
                    shortlist.coverage(),
                    VerifiedSearchV2Result.VerificationCoverage.empty(),
                    VerifiedSearchV2Result.Telemetry.zero(plannerCalls, embeddingCalls),
                    VerifiedSearchV2Result.MatchedPage.empty(request.page(), request.size()),
                    List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        }

        // 2. Upstream retrieval unavailable is distinct from an empty shortlist.
        if (shortlist.status() == HybridRetrievalResult.Status.INCOMPLETE_UNAVAILABLE) {
            return new VerifiedSearchV2Result(
                    VerificationV2WireModels.EXPECTED_SCHEMA_VERSION,
                    shortlist.referenceDate(),
                    VerifiedSearchV2Result.OverallStatus.RETRIEVAL_UNAVAILABLE,
                    plan,
                    null,
                    shortlist.diagnosticMessage(),
                    shortlist.coverage(),
                    VerifiedSearchV2Result.VerificationCoverage.empty(),
                    VerifiedSearchV2Result.Telemetry.zero(plannerCalls, embeddingCalls),
                    VerifiedSearchV2Result.MatchedPage.empty(request.page(), request.size()),
                    List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        }

        if (plan.requiredGroups().isEmpty()) {
            throw new IllegalArgumentException("Ready plan must contain at least one mandatory group");
        }

        // 3. Validate shortlist entries: reject null or duplicate candidate IDs.
        List<HybridRetrievalResult.HybridCandidateEntry> rawShortlist =
                shortlist.allFusedItems() == null ? List.of() : shortlist.allFusedItems();
        Set<Long> seenIds = new HashSet<>();
        for (HybridRetrievalResult.HybridCandidateEntry entry : rawShortlist) {
            if (entry == null || entry.candidateId() <= 0 || !seenIds.add(entry.candidateId())) {
                throw new IllegalArgumentException("Shortlist contains invalid or duplicate candidate IDs");
            }
        }

        if (rawShortlist.isEmpty()) {
            return new VerifiedSearchV2Result(
                    VerificationV2WireModels.EXPECTED_SCHEMA_VERSION,
                    shortlist.referenceDate(),
                    VerifiedSearchV2Result.OverallStatus.EMPTY_SHORTLIST,
                    plan,
                    null,
                    null,
                    shortlist.coverage(),
                    VerifiedSearchV2Result.VerificationCoverage.empty(),
                    VerifiedSearchV2Result.Telemetry.zero(plannerCalls, embeddingCalls),
                    VerifiedSearchV2Result.MatchedPage.empty(request.page(), request.size()),
                    List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        }

        // 4. Cap selected window in exact Step 07 fused order; record unprocessed remainder explicitly.
        int selectCount = Math.min(rawShortlist.size(), request.maxCandidatesToVerify());
        List<HybridRetrievalResult.HybridCandidateEntry> selected = rawShortlist.subList(0, selectCount);
        List<Long> unprocessedIds = rawShortlist.subList(selectCount, rawShortlist.size()).stream()
                .map(HybridRetrievalResult.HybridCandidateEntry::candidateId)
                .toList();

        // 5. Load evidence in ONE bounded read-only DB query strictly BEFORE any network calls.
        long evidenceStart = System.nanoTime();
        List<Long> selectedIds = selected.stream()
                .map(HybridRetrievalResult.HybridCandidateEntry::candidateId)
                .toList();
        VerificationEvidenceLoader.BatchLoadResult loadedBatch = evidenceLoader.loadBatch(
                selectedIds, request.authorizedCandidateIds(), request.expectedFingerprints());
        long dbEvidenceMs = (System.nanoTime() - evidenceStart) / 1_000_000L;

        List<HybridRetrievalResult.HybridCandidateEntry> runnableEntries = new ArrayList<>();

        for (HybridRetrievalResult.HybridCandidateEntry entry : selected) {
            VerificationEvidenceLoader.LoadedCandidateEvidence ev =
                    loadedBatch.byCandidateId().get(entry.candidateId());
            if (ev == null || ev.status() != VerificationEvidenceLoader.LoadStatus.LOADED) {
                continue;
            }
            runnableEntries.add(entry);
        }

        VerificationExecutor.Result execution = executor.execute(
                runnableEntries, loadedBatch.byCandidateId(), plan, shortlist.referenceDate(), request, deadlineNanos);
        VerifiedSearchV2Result assembled = VerificationResultAssembler.assemble(
                shortlist, request, selected, unprocessedIds, loadedBatch, execution,
                plannerCalls, embeddingCalls, startedNanos);
        log.info(
                "search_v2_verify status={} db_evidence_ms={} stage1_ms={} stage2_ms={} candidates={} ai_candidates={} paid_calls={} concurrency={} upstream_retrieval_ms={}",
                assembled.overallStatus(),
                dbEvidenceMs,
                execution.metrics().stage1ElapsedMs(),
                execution.metrics().stage2ElapsedMs(),
                runnableEntries.size(),
                execution.metrics().aiCandidateCount(),
                execution.metrics().paidAttempts(),
                request.maxConcurrency(),
                upstreamRetrievalMs);
        return assembled;
    }
}
