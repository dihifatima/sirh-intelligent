package ma.sirh.backend.searchv2;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import ma.sirh.backend.dto.SearchPlanV2;
import ma.sirh.backend.dto.SearchV2Request;
import org.springframework.stereotype.Service;

/**
 * Isolated STEP 08 V2 verification orchestrator combining Step 07 hybrid retrieval
 * with deterministic-first, selective DeepSeek evidence verification.
 *
 * <p>Intentionally disconnected from public controllers, {@code VerifiedSearchService},
 * and {@code CandidateSearchService}. Never activates by default and never falls back
 * to legacy exhaustive {@code /verify-candidate}.</p>
 */
@Service
public class VerifiedSearchV2Coordinator {
    private final HybridRetrievalCoordinator hybridCoordinator;
    private final VerificationEvidenceLoader evidenceLoader;
    private final CandidateVerifierV2Provider verifierProvider;
    private final ObjectMapper mapper;

    public VerifiedSearchV2Coordinator(
            HybridRetrievalCoordinator hybridCoordinator,
            VerificationEvidenceLoader evidenceLoader,
            CandidateVerifierV2Provider verifierProvider,
            ObjectMapper mapper) {
        this.hybridCoordinator = hybridCoordinator;
        this.evidenceLoader = evidenceLoader;
        this.verifierProvider = verifierProvider;
        this.mapper = mapper;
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
        HybridRetrievalResult shortlist = (clarifications == null || clarifications.isEmpty()) && !forceReady
                ? hybridCoordinator.planAndRetrieve(query, retrievalRequest)
                : hybridCoordinator.planAndRetrieve(query, clarifications, forceReady, retrievalRequest);
        return verifyShortlistInternal(shortlist, verifyRequest, true);
    }

    /**
     * Entry point 2: Direct handoff from an existing Step 07 {@link HybridRetrievalResult}.
     * Never replans, recomputes embeddings, reruns SQL retrieval, or refetches rankings (V02).
     */
    public VerifiedSearchV2Result verifyShortlist(
            HybridRetrievalResult shortlist,
            VerificationV2Request verifyRequest) {
        return verifyShortlistInternal(shortlist, verifyRequest, false);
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
        return verifyShortlistInternal(shortlist, verifyRequest, false);
    }

    private VerifiedSearchV2Result verifyShortlistInternal(
            HybridRetrievalResult shortlist,
            VerificationV2Request request,
            boolean includeUpstreamTelemetry) {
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
        List<Long> selectedIds = selected.stream()
                .map(HybridRetrievalResult.HybridCandidateEntry::candidateId)
                .toList();
        VerificationEvidenceLoader.BatchLoadResult loadedBatch = evidenceLoader.loadBatch(
                selectedIds, request.authorizedCandidateIds(), request.expectedFingerprints());

        // 6. Execute selective verification with atomic paid-call budget & bounded concurrency.
        PaidCallBudget budget = new PaidCallBudget(request.maxPaidModelCalls());
        AtomicInteger pythonRequests = new AtomicInteger(0);
        AtomicInteger paidAttempts = new AtomicInteger(0);
        AtomicInteger correctionAttempts = new AtomicInteger(0);
        AtomicInteger timeoutCount = new AtomicInteger(0);
        AtomicInteger promptTokens = new AtomicInteger(0);
        AtomicInteger completionTokens = new AtomicInteger(0);
        AtomicInteger totalTokens = new AtomicInteger(0);

        Map<Long, VerificationV2WireModels.VerifyResponse> responsesById = new LinkedHashMap<>();
        List<HybridRetrievalResult.HybridCandidateEntry> runnableEntries = new ArrayList<>();

        for (HybridRetrievalResult.HybridCandidateEntry entry : selected) {
            VerificationEvidenceLoader.LoadedCandidateEvidence ev =
                    loadedBatch.byCandidateId().get(entry.candidateId());
            if (ev == null || ev.status() != VerificationEvidenceLoader.LoadStatus.LOADED) {
                continue;
            }
            runnableEntries.add(entry);
        }

        if (request.maxConcurrency() == 1) {
            runSequential(
                    runnableEntries, loadedBatch.byCandidateId(), plan, shortlist.referenceDate(),
                    request, budget, deadlineNanos, responsesById,
                    pythonRequests, paidAttempts, correctionAttempts, timeoutCount,
                    promptTokens, completionTokens, totalTokens);
        } else {
            runBoundedConcurrent(
                    runnableEntries, loadedBatch.byCandidateId(), plan, shortlist.referenceDate(),
                    request, budget, deadlineNanos, responsesById,
                    pythonRequests, paidAttempts, correctionAttempts, timeoutCount,
                    promptTokens, completionTokens, totalTokens);
        }

        // 7. Materialize categorized candidate views & coverage metrics.
        List<VerifiedSearchV2Result.VerifiedCandidateEntry> matched = new ArrayList<>();
        List<VerifiedSearchV2Result.VerifiedCandidateEntry> needsReview = new ArrayList<>();
        List<VerifiedSearchV2Result.VerifiedCandidateEntry> partialMatches = new ArrayList<>();
        List<VerifiedSearchV2Result.VerifiedCandidateEntry> notMatched = new ArrayList<>();
        List<VerifiedSearchV2Result.VerifiedCandidateEntry> incomplete = new ArrayList<>();
        List<VerifiedSearchV2Result.VerifiedCandidateEntry> operationalIssues = new ArrayList<>();

        int inspectedCount = 0;
        int fullyEvaluatedCount = 0;
        int deterministicOnlyCount = 0;
        int modelAssistedCount = 0;
        int failedCount = 0;
        int deferredBudgetCount = 0;
        int staleOrMissingCount = 0;
        int unauthorizedCount = 0;
        Set<Integer> matchedPrefCoverageCounts = new HashSet<>();

        for (HybridRetrievalResult.HybridCandidateEntry entry : selected) {
            long cid = entry.candidateId();
            VerificationEvidenceLoader.LoadedCandidateEvidence ev = loadedBatch.byCandidateId().get(cid);
            if (ev == null || ev.status() == VerificationEvidenceLoader.LoadStatus.NOT_FOUND) {
                staleOrMissingCount++;
                operationalIssues.add(issueEntry(entry, null, null, "not_found", "invalid_candidate_data",
                        "Candidate record is no longer present", plan));
                continue;
            }
            if (ev.status() == VerificationEvidenceLoader.LoadStatus.UNAUTHORIZED) {
                unauthorizedCount++;
                // Never expose candidate name, city, or private metadata for unauthorized candidates (V37)!
                operationalIssues.add(issueEntry(entry, null, null, "unauthorized", "invalid_candidate_data",
                        "Candidate is not authorized for this request", plan));
                continue;
            }
            if (ev.status() == VerificationEvidenceLoader.LoadStatus.STALE_REVISION) {
                staleOrMissingCount++;
                operationalIssues.add(issueEntry(entry, null, null, "stale_revision", "invalid_candidate_data",
                        "Candidate CV revision changed since retrieval shortlist", plan));
                continue;
            }
            if (ev.status() == VerificationEvidenceLoader.LoadStatus.NO_ANALYSIS) {
                staleOrMissingCount++;
                operationalIssues.add(issueEntry(entry, ev.candidateName(), ev.candidateCity(),
                        "not_found", "invalid_candidate_data", "Candidate has no stored CV analysis", plan));
                continue;
            }

            inspectedCount++;
            VerificationV2WireModels.VerifyResponse resp = responsesById.get(cid);
            if (resp == null) {
                deferredBudgetCount++;
                operationalIssues.add(issueEntry(entry, ev.candidateName(), ev.candidateCity(),
                        "deferred_budget", "provider_timeout", "Verification deadline exceeded before inspection", plan));
                continue;
            }

            VerifiedSearchV2Result.VerifiedCandidateEntry candidateEntry = toCandidateEntry(entry, ev, resp);
            if ("completed".equals(resp.operationalStatus())) {
                if (resp.assessmentComplete()) {
                    fullyEvaluatedCount++;
                }
                if (resp.paidModelAttempts() == 0) {
                    deterministicOnlyCount++;
                } else {
                    modelAssistedCount++;
                }
                switch (resp.finalStatus()) {
                    case "matched" -> {
                        matched.add(candidateEntry);
                        matchedPrefCoverageCounts.add(resp.assessedPreferenceGroups());
                    }
                    case "needs_review" -> needsReview.add(candidateEntry);
                    case "partial_match" -> partialMatches.add(candidateEntry);
                    case "not_matched" -> notMatched.add(candidateEntry);
                    default -> incomplete.add(candidateEntry);
                }
            } else if ("deferred_budget".equals(resp.operationalStatus())) {
                deferredBudgetCount++;
                operationalIssues.add(candidateEntry);
            } else {
                failedCount++;
                operationalIssues.add(candidateEntry);
            }
        }

        // 8. Stable deterministic ranking of matched candidates (V39):
        //    satisfiedPreferenceGroups DESC, fusedPosition ASC, candidateId ASC
        matched.sort(Comparator
                .comparingInt(VerifiedSearchV2Result.VerifiedCandidateEntry::satisfiedPreferenceGroups).reversed()
                .thenComparingInt(VerifiedSearchV2Result.VerifiedCandidateEntry::fusedPosition)
                .thenComparingLong(VerifiedSearchV2Result.VerifiedCandidateEntry::candidateId));

        boolean verificationComplete = unprocessedIds.isEmpty()
                && failedCount == 0
                && deferredBudgetCount == 0
                && staleOrMissingCount == 0
                && incomplete.isEmpty();

        boolean prefCoverageUniform = matchedPrefCoverageCounts.size() <= 1;

        VerifiedSearchV2Result.OverallStatus overallStatus = matched.isEmpty()
                ? VerifiedSearchV2Result.OverallStatus.NO_VERIFIED_MATCH_IN_WINDOW
                : VerifiedSearchV2Result.OverallStatus.MATCHES_FOUND;

        long elapsedMs = Math.max(0L, (System.nanoTime() - startedNanos) / 1_000_000L);

        VerifiedSearchV2Result.VerificationCoverage verCoverage = new VerifiedSearchV2Result.VerificationCoverage(
                rawShortlist.size(),
                selected.size(),
                inspectedCount,
                fullyEvaluatedCount,
                deterministicOnlyCount,
                modelAssistedCount,
                matched.size(),
                needsReview.size(),
                partialMatches.size(),
                notMatched.size(),
                incomplete.size(),
                failedCount,
                deferredBudgetCount,
                staleOrMissingCount,
                unauthorizedCount,
                unprocessedIds.size(),
                verificationComplete,
                prefCoverageUniform);

        VerifiedSearchV2Result.Telemetry telemetry = new VerifiedSearchV2Result.Telemetry(
                plannerCalls,
                embeddingCalls,
                loadedBatch.executedSqlStatements(),
                pythonRequests.get(),
                paidAttempts.get(),
                correctionAttempts.get(),
                timeoutCount.get(),
                promptTokens.get(),
                completionTokens.get(),
                totalTokens.get(),
                elapsedMs);

        List<VerifiedSearchV2Result.VerifiedCandidateEntry> immutableMatched = List.copyOf(matched);
        return new VerifiedSearchV2Result(
                VerificationV2WireModels.EXPECTED_SCHEMA_VERSION,
                shortlist.referenceDate(),
                overallStatus,
                plan,
                null,
                null,
                shortlist.coverage(),
                verCoverage,
                telemetry,
                VerifiedSearchV2Result.MatchedPage.fromAll(immutableMatched, request.page(), request.size()),
                immutableMatched,
                List.copyOf(needsReview),
                List.copyOf(partialMatches),
                List.copyOf(notMatched),
                List.copyOf(incomplete),
                List.copyOf(operationalIssues),
                List.copyOf(unprocessedIds));
    }

    /**
     * Sequential single-pass execution (when maxConcurrency == 1):
     * 1 Python call per candidate, atomic permit reservation with immediate refund of
     * unused permits, and deterministic-only evaluation continuing even after budget exhaustion.
     */
    private void runSequential(
            List<HybridRetrievalResult.HybridCandidateEntry> entries,
            Map<Long, VerificationEvidenceLoader.LoadedCandidateEvidence> loadedById,
            SearchPlanV2 plan,
            LocalDate asOf,
            VerificationV2Request request,
            PaidCallBudget budget,
            long deadlineNanos,
            Map<Long, VerificationV2WireModels.VerifyResponse> responsesById,
            AtomicInteger pythonRequests,
            AtomicInteger paidAttempts,
            AtomicInteger correctionAttempts,
            AtomicInteger timeoutCount,
            AtomicInteger promptTokens,
            AtomicInteger completionTokens,
            AtomicInteger totalTokens) {
        int perCandidateCap = request.allowCorrectionRetry() ? 2 : 1;
        for (HybridRetrievalResult.HybridCandidateEntry entry : entries) {
            if (System.nanoTime() >= deadlineNanos) {
                break;
            }
            VerificationEvidenceLoader.LoadedCandidateEvidence ev = loadedById.get(entry.candidateId());
            int reserved = budget.acquireUpTo(perCandidateCap);
            int used = 0;
            try {
                VerificationV2WireModels.VerifyRequest wireReq = buildWireRequest(
                        entry, ev, plan, asOf, reserved > 0, reserved, request.maxEvidenceChars(), null);
                pythonRequests.incrementAndGet();
                VerificationV2WireModels.VerifyResponse resp = invokeAndValidate(wireReq);
                used = Math.min(reserved, resp.paidModelAttempts());
                recordTelemetry(resp, paidAttempts, correctionAttempts, timeoutCount,
                        promptTokens, completionTokens, totalTokens);
                responsesById.put(entry.candidateId(), resp);
            } finally {
                if (reserved > used) {
                    budget.release(reserved - used);
                }
            }
        }
    }

    /**
     * Two-stage bounded concurrent execution (when maxConcurrency > 1):
     * Stage 1 runs deterministic-only checks across all selected candidates (0 paid calls),
     * so deterministic candidates NEVER compete for or get starved by the paid-call budget.
     * Stage 2 dispatches ONLY candidates requiring AI in exact Step 07 fused order with
     * bounded thread pool concurrency and race-free atomic paid-call permits.
     */
    private void runBoundedConcurrent(
            List<HybridRetrievalResult.HybridCandidateEntry> entries,
            Map<Long, VerificationEvidenceLoader.LoadedCandidateEvidence> loadedById,
            SearchPlanV2 plan,
            LocalDate asOf,
            VerificationV2Request request,
            PaidCallBudget budget,
            long deadlineNanos,
            Map<Long, VerificationV2WireModels.VerifyResponse> responsesById,
            AtomicInteger pythonRequests,
            AtomicInteger paidAttempts,
            AtomicInteger correctionAttempts,
            AtomicInteger timeoutCount,
            AtomicInteger promptTokens,
            AtomicInteger completionTokens,
            AtomicInteger totalTokens) {
        List<HybridRetrievalResult.HybridCandidateEntry> needsAiQueue = new ArrayList<>();

        // Stage 1: Fast deterministic pass (0 paid calls) in fused order
        for (HybridRetrievalResult.HybridCandidateEntry entry : entries) {
            if (System.nanoTime() >= deadlineNanos) {
                break;
            }
            VerificationEvidenceLoader.LoadedCandidateEvidence ev = loadedById.get(entry.candidateId());
            VerificationV2WireModels.VerifyRequest detReq = buildWireRequest(
                    entry, ev, plan, asOf, false, 0, request.maxEvidenceChars(), null);
            pythonRequests.incrementAndGet();
            VerificationV2WireModels.VerifyResponse detResp = invokeAndValidate(detReq);
            responsesById.put(entry.candidateId(), detResp);
            if ("deferred_budget".equals(detResp.operationalStatus()) && detResp.needsAiReview()) {
                needsAiQueue.add(entry);
            }
        }

        if (needsAiQueue.isEmpty() || request.maxPaidModelCalls() == 0) {
            return;
        }

        // Stage 2: Bounded concurrent AI pass in exact Step 07 fused order with atomic permits
        ExecutorService pool = Executors.newFixedThreadPool(
                Math.min(request.maxConcurrency(), needsAiQueue.size()));
        try {
            List<Map.Entry<Long, Future<VerificationV2WireModels.VerifyResponse>>> futures = new ArrayList<>();
            for (HybridRetrievalResult.HybridCandidateEntry entry : needsAiQueue) {
                if (System.nanoTime() >= deadlineNanos) {
                    break;
                }
                int reserved = budget.acquireUpTo(1);
                if (reserved == 0) {
                    // Keep Stage 1 deferred_budget response with 0 paid calls!
                    continue;
                }
                VerificationEvidenceLoader.LoadedCandidateEvidence ev = loadedById.get(entry.candidateId());
                Callable<VerificationV2WireModels.VerifyResponse> task = () -> {
                    int used = 0;
                    try {
                        VerificationV2WireModels.VerifyRequest aiReq = buildWireRequest(
                                entry, ev, plan, asOf, true, 1, request.maxEvidenceChars(), null);
                        pythonRequests.incrementAndGet();
                        VerificationV2WireModels.VerifyResponse resp = invokeAndValidate(aiReq);
                        used = Math.min(reserved, resp.paidModelAttempts());
                        recordTelemetry(resp, paidAttempts, correctionAttempts, timeoutCount,
                                promptTokens, completionTokens, totalTokens);

                        // Single bounded correction attempt ONLY if budget permits and failure is retryable (V29, V35)
                        if (request.allowCorrectionRetry()
                                && resp.retryableValidationFailure()
                                && resp.sanitizedRetryFeedback() != null
                                && System.nanoTime() < deadlineNanos
                                && budget.acquireUpTo(1) == 1) {
                            int retryUsed = 0;
                            try {
                                VerificationV2WireModels.VerifyRequest retryReq = buildWireRequest(
                                        entry, ev, plan, asOf, true, 1, request.maxEvidenceChars(),
                                        resp.sanitizedRetryFeedback());
                                pythonRequests.incrementAndGet();
                                VerificationV2WireModels.VerifyResponse retryResp = invokeAndValidate(retryReq);
                                retryUsed = Math.min(1, retryResp.paidModelAttempts());
                                recordTelemetry(retryResp, paidAttempts, correctionAttempts, timeoutCount,
                                        promptTokens, completionTokens, totalTokens);
                                correctionAttempts.incrementAndGet();
                                // Combine attempt counts into final candidate response
                                resp = withCombinedAttempts(retryResp, resp.paidModelAttempts() + retryResp.paidModelAttempts(), 1);
                            } finally {
                                if (retryUsed == 0) {
                                    budget.release(1);
                                }
                            }
                        }
                        return resp;
                    } finally {
                        if (reserved > used) {
                            budget.release(reserved - used);
                        }
                    }
                };
                futures.add(Map.entry(entry.candidateId(), pool.submit(task)));
            }

            for (Map.Entry<Long, Future<VerificationV2WireModels.VerifyResponse>> item : futures) {
                try {
                    responsesById.put(item.getKey(), item.getValue().get());
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException ee) {
                    HybridRetrievalResult.HybridCandidateEntry failedEntry = needsAiQueue.stream()
                            .filter(e -> e.candidateId() == item.getKey())
                            .findFirst()
                            .orElseThrow();
                    VerificationEvidenceLoader.LoadedCandidateEvidence ev = loadedById.get(item.getKey());
                    VerificationV2WireModels.VerifyRequest dummy = buildWireRequest(
                            failedEntry, ev, plan, asOf, true, 1, request.maxEvidenceChars(), null);
                    responsesById.put(item.getKey(), CandidateVerifierV2Client.syntheticTechnicalError(
                            dummy, "provider_transport_error", "Concurrent verification task failed", 1, 0));
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private VerificationV2WireModels.VerifyResponse invokeAndValidate(VerificationV2WireModels.VerifyRequest req) {
        VerificationV2WireModels.VerifyResponse resp = verifierProvider.verifyCandidate(req);
        if (resp == null) {
            return CandidateVerifierV2Client.syntheticTechnicalError(
                    req, "invalid_model_output", "Null verification response",
                    req.allowAi() && req.maxPaidAttempts() > 0 ? 1 : 0, 0);
        }
        try {
            resp.validateAgainstRequest(req.candidateId(), req.asOf(), req.plan());
            return resp;
        } catch (IllegalArgumentException error) {
            return CandidateVerifierV2Client.syntheticTechnicalError(
                    req, "invalid_model_output", "Verification response failed strict validation",
                    resp.paidModelAttempts(), resp.elapsedMs());
        }
    }

    private VerificationV2WireModels.VerifyRequest buildWireRequest(
            HybridRetrievalResult.HybridCandidateEntry entry,
            VerificationEvidenceLoader.LoadedCandidateEvidence ev,
            SearchPlanV2 plan,
            LocalDate asOf,
            boolean allowAi,
            int maxPaidAttempts,
            int maxEvidenceChars,
            String correctionFeedback) {
        Map<String, VerificationV2WireModels.SqlAtomHint> sqlHints = new LinkedHashMap<>();
        if (entry.sqlEvidence() != null && entry.sqlEvidence().atomEvaluations() != null) {
            for (SqlRetrievalResult.AtomEvaluation ae : entry.sqlEvidence().atomEvaluations()) {
                sqlHints.put(ae.atomId(), new VerificationV2WireModels.SqlAtomHint(
                        ae.state().name(),
                        ae.reasonCode() != null ? ae.reasonCode().name() : null,
                        ae.evidenceRefs() != null ? ae.evidenceRefs() : List.of()));
            }
        }
        VerificationV2WireModels.SemanticPassageHint semHint = null;
        if (entry.semanticEvidence() != null) {
            HybridRetrievalResult.SemanticPassageHit hit = entry.semanticEvidence();
            semHint = new VerificationV2WireModels.SemanticPassageHint(
                    hit.section(),
                    hit.winningHintId(),
                    hit.winningAtomIds() != null ? hit.winningAtomIds() : List.of(),
                    extractBlockIds(hit.pageRefsJson()));
        }
        return new VerificationV2WireModels.VerifyRequest(
                entry.candidateId(),
                plan,
                asOf,
                ev.profile(),
                ev.blocks(),
                ev.factsReliable(),
                ev.factsMissing(),
                sqlHints,
                semHint,
                allowAi,
                maxPaidAttempts,
                maxEvidenceChars,
                correctionFeedback);
    }

    private List<Integer> extractBlockIds(String pageRefsJson) {
        if (pageRefsJson == null || pageRefsJson.isBlank()) {
            return List.of();
        }
        try {
            JsonNode root = mapper.readTree(pageRefsJson);
            if (!root.isArray()) {
                return List.of();
            }
            List<Integer> ids = new ArrayList<>();
            for (JsonNode ref : root) {
                if (ref.has("block_id") && ref.get("block_id").isInt()) {
                    ids.add(ref.get("block_id").asInt());
                } else if (ref.has("block_ids") && ref.get("block_ids").isArray()) {
                    for (JsonNode bid : ref.get("block_ids")) {
                        if (bid.isInt()) {
                            ids.add(bid.asInt());
                        }
                    }
                }
            }
            return ids;
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private static void recordTelemetry(
            VerificationV2WireModels.VerifyResponse resp,
            AtomicInteger paidAttempts,
            AtomicInteger correctionAttempts,
            AtomicInteger timeoutCount,
            AtomicInteger promptTokens,
            AtomicInteger completionTokens,
            AtomicInteger totalTokens) {
        paidAttempts.addAndGet(resp.paidModelAttempts());
        correctionAttempts.addAndGet(resp.correctionAttempts());
        if ("provider_timeout".equals(resp.errorCategory())) {
            timeoutCount.incrementAndGet();
        }
        if (resp.usage() != null) {
            promptTokens.addAndGet(resp.usage().getOrDefault("prompt_tokens", 0));
            completionTokens.addAndGet(resp.usage().getOrDefault("completion_tokens", 0));
            totalTokens.addAndGet(resp.usage().getOrDefault("total_tokens", 0));
        }
    }

    private static VerificationV2WireModels.VerifyResponse withCombinedAttempts(
            VerificationV2WireModels.VerifyResponse r, int totalPaid, int totalCorr) {
        return new VerificationV2WireModels.VerifyResponse(
                r.schemaVersion(), r.promptVersion(), r.verificationModel(),
                r.candidateId(), r.asOf(), r.operationalStatus(), r.finalStatus(),
                r.assessmentComplete(), r.needsAiReview(), r.pendingAiAtomIds(),
                r.satisfiedRequiredGroups(), r.totalRequiredGroups(),
                r.satisfiedPreferenceGroups(), r.assessedPreferenceGroups(), r.totalPreferenceGroups(),
                r.atomResults(), r.sharedActivityResults(), r.requiredGroupResults(), r.preferenceGroupResults(),
                r.evidenceTruncated(), r.omittedEvidenceIds(),
                Math.min(2, totalPaid), Math.min(1, totalCorr),
                false, null, r.errorCategory(), r.errorMessage(), r.usage(), r.elapsedMs());
    }

    private static VerifiedSearchV2Result.VerifiedCandidateEntry toCandidateEntry(
            HybridRetrievalResult.HybridCandidateEntry entry,
            VerificationEvidenceLoader.LoadedCandidateEvidence ev,
            VerificationV2WireModels.VerifyResponse resp) {
        return new VerifiedSearchV2Result.VerifiedCandidateEntry(
                entry.candidateId(),
                ev.candidateName(),
                ev.candidateCity(),
                entry.position(),
                entry.rrfScore(),
                entry.sqlRank(),
                entry.semanticRank(),
                entry.retrievedBySql(),
                entry.retrievedBySemantic(),
                resp.operationalStatus(),
                resp.finalStatus(),
                resp.assessmentComplete(),
                resp.satisfiedRequiredGroups(),
                resp.totalRequiredGroups(),
                resp.satisfiedPreferenceGroups(),
                resp.assessedPreferenceGroups(),
                resp.totalPreferenceGroups(),
                resp.evidenceTruncated(),
                resp.omittedEvidenceIds() == null ? List.of() : resp.omittedEvidenceIds(),
                resp.paidModelAttempts(),
                resp.correctionAttempts(),
                resp.errorCategory(),
                resp.errorMessage(),
                resp.atomResults(),
                resp.sharedActivityResults(),
                resp.requiredGroupResults(),
                resp.preferenceGroupResults());
    }

    private static VerifiedSearchV2Result.VerifiedCandidateEntry issueEntry(
            HybridRetrievalResult.HybridCandidateEntry entry,
            String candidateName,
            String candidateCity,
            String operationalStatus,
            String errorCategory,
            String errorMessage,
            SearchPlanV2 plan) {
        return new VerifiedSearchV2Result.VerifiedCandidateEntry(
                entry.candidateId(),
                candidateName,
                candidateCity,
                entry.position(),
                entry.rrfScore(),
                entry.sqlRank(),
                entry.semanticRank(),
                entry.retrievedBySql(),
                entry.retrievedBySemantic(),
                operationalStatus,
                null,
                false,
                0,
                plan.requiredGroups().size(),
                0,
                0,
                plan.preferenceGroups().size(),
                false,
                List.of(),
                0,
                0,
                errorCategory,
                errorMessage,
                List.of(),
                List.of(),
                List.of(),
                List.of());
    }

    /** Thread-safe atomic budget enforcing hard cap on paid LLM attempts across workers. */
    static final class PaidCallBudget {
        private final AtomicInteger remaining;

        PaidCallBudget(int initial) {
            this.remaining = new AtomicInteger(Math.max(0, initial));
        }

        int acquireUpTo(int desired) {
            if (desired <= 0) {
                return 0;
            }
            while (true) {
                int current = remaining.get();
                if (current <= 0) {
                    return 0;
                }
                int take = Math.min(current, desired);
                if (remaining.compareAndSet(current, current - take)) {
                    return take;
                }
            }
        }

        void release(int count) {
            if (count > 0) {
                remaining.addAndGet(count);
            }
        }

        int remaining() {
            return remaining.get();
        }
    }
}
