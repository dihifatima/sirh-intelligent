package ma.sirh.backend.search.v2.verification;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import ma.sirh.backend.search.v2.planning.SearchPlanV2;
import ma.sirh.backend.search.v2.retrieval.HybridRetrievalResult;
import ma.sirh.backend.search.v2.retrieval.SqlRetrievalResult;

/** Runs candidate verification with bounded concurrency, deadlines and a shared paid-call budget. */
final class VerificationExecutor {
    private final CandidateVerifierV2Provider verifierProvider;
    private final ObjectMapper mapper;

    VerificationExecutor(CandidateVerifierV2Provider verifierProvider, ObjectMapper mapper) {
        this.verifierProvider = verifierProvider;
        this.mapper = mapper;
    }

    record Result(Map<Long, VerificationV2WireModels.VerifyResponse> responses, ExecutionMetrics metrics) {}

    Result execute(
            List<HybridRetrievalResult.HybridCandidateEntry> entries,
            Map<Long, VerificationEvidenceLoader.LoadedCandidateEvidence> loadedById,
            SearchPlanV2 plan,
            LocalDate asOf,
            VerificationV2Request request,
            long deadlineNanos) {
        PaidCallBudget budget = new PaidCallBudget(request.maxPaidModelCalls());
        ExecutionMetrics metrics = new ExecutionMetrics();
        Map<Long, VerificationV2WireModels.VerifyResponse> responses = new LinkedHashMap<>();
        if (request.maxConcurrency() == 1) {
            runSequential(entries, loadedById, plan, asOf, request, budget, deadlineNanos, responses, metrics);
        } else {
            runBoundedConcurrent(entries, loadedById, plan, asOf, request, budget, deadlineNanos, responses, metrics);
        }
        return new Result(responses, metrics);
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
            ExecutionMetrics metrics) {
        int perCandidateCap = request.allowCorrectionRetry() ? 2 : 1;
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            for (HybridRetrievalResult.HybridCandidateEntry entry : entries) {
                if (deadlineReached(deadlineNanos) || Thread.currentThread().isInterrupted()) {
                    break;
                }
                VerificationEvidenceLoader.LoadedCandidateEvidence ev = loadedById.get(entry.candidateId());
                int reserved = budget.acquireUpTo(perCandidateCap);
                int used = 0;
                VerificationV2WireModels.VerifyRequest wireReq = buildWireRequest(
                        entry, ev, plan, asOf, reserved > 0, reserved, request.maxEvidenceChars(), null);
                Future<VerificationV2WireModels.VerifyResponse> future = pool.submit(() ->
                        invokeBeforeDeadline(wireReq, deadlineNanos, metrics));
                try {
                    VerificationV2WireModels.VerifyResponse resp = awaitResponse(future, deadlineNanos);
                    used = Math.min(reserved, resp.paidModelAttempts());
                    metrics.record(resp);
                    responsesById.put(entry.candidateId(), resp);
                } catch (TimeoutException ex) {
                    future.cancel(true);
                    responsesById.put(entry.candidateId(), deadlineError(wireReq, metrics));
                    break;
                } catch (InterruptedException ex) {
                    future.cancel(true);
                    Thread.currentThread().interrupt();
                    break;
                } catch (ExecutionException ex) {
                    responsesById.put(entry.candidateId(), CandidateVerifierV2Client.syntheticTechnicalError(
                            wireReq, "provider_transport_error", "Sequential verification task failed", 0, 0));
                } finally {
                    if (reserved > used) {
                        budget.release(reserved - used);
                    }
                }
            }
        } finally {
            pool.shutdownNow();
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
            ExecutionMetrics metrics) {
        List<HybridRetrievalResult.HybridCandidateEntry> needsAiQueue = new ArrayList<>();

        // Stage 1: Fast deterministic pass (0 paid calls) in parallel while preserving exact fused order
        long stage1Start = System.nanoTime();
        int stage1Threads = Math.max(1, Math.min(Math.max(request.maxConcurrency(), 4), entries.size()));
        ExecutorService stage1Pool = Executors.newFixedThreadPool(stage1Threads);
        try {
            List<Map.Entry<HybridRetrievalResult.HybridCandidateEntry, Future<VerificationV2WireModels.VerifyResponse>>> stage1Futures =
                    new ArrayList<>(entries.size());
            for (HybridRetrievalResult.HybridCandidateEntry entry : entries) {
                if (deadlineReached(deadlineNanos) || Thread.currentThread().isInterrupted()) {
                    break;
                }
                VerificationEvidenceLoader.LoadedCandidateEvidence ev = loadedById.get(entry.candidateId());
                stage1Futures.add(Map.entry(entry, stage1Pool.submit(() -> {
                    VerificationV2WireModels.VerifyRequest detReq = buildWireRequest(
                            entry, ev, plan, asOf, false, 0, request.maxEvidenceChars(), null);
                    return invokeBeforeDeadline(detReq, deadlineNanos, metrics);
                })));
            }
            for (var item : stage1Futures) {
                HybridRetrievalResult.HybridCandidateEntry entry = item.getKey();
                try {
                    VerificationV2WireModels.VerifyResponse detResp = awaitResponse(item.getValue(), deadlineNanos);
                    responsesById.put(entry.candidateId(), detResp);
                    metrics.record(detResp);
                    if ("deferred_budget".equals(detResp.operationalStatus()) && detResp.needsAiReview()) {
                        needsAiQueue.add(entry);
                    }
                } catch (TimeoutException ex) {
                    item.getValue().cancel(true);
                    VerificationV2WireModels.VerifyRequest dummy = buildWireRequest(
                            entry, loadedById.get(entry.candidateId()), plan, asOf, false, 0,
                            request.maxEvidenceChars(), null);
                    responsesById.put(entry.candidateId(), deadlineError(dummy, metrics));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (ExecutionException ee) {
                    VerificationEvidenceLoader.LoadedCandidateEvidence ev = loadedById.get(entry.candidateId());
                    VerificationV2WireModels.VerifyRequest dummy = buildWireRequest(
                            entry, ev, plan, asOf, false, 0, request.maxEvidenceChars(), null);
                    responsesById.put(entry.candidateId(), CandidateVerifierV2Client.syntheticTechnicalError(
                            dummy, "provider_transport_error", "Deterministic verification task failed", 0, 0));
                }
            }
        } finally {
            stage1Pool.shutdownNow();
        }
        metrics.recordStage1ElapsedMs((System.nanoTime() - stage1Start) / 1_000_000L);
        metrics.recordAiCandidateCount(needsAiQueue.size());

        if (needsAiQueue.isEmpty() || request.maxPaidModelCalls() == 0 || Thread.currentThread().isInterrupted()) {
            return;
        }

        // Stage 2: Bounded concurrent AI pass in exact Step 07 fused order with atomic permits
        long stage2Start = System.nanoTime();
        ExecutorService pool = Executors.newFixedThreadPool(
                Math.min(request.maxConcurrency(), needsAiQueue.size()));
        try {
            List<Map.Entry<Long, Future<VerificationV2WireModels.VerifyResponse>>> futures = new ArrayList<>();
            for (HybridRetrievalResult.HybridCandidateEntry entry : needsAiQueue) {
                if (Thread.currentThread().isInterrupted()) {
                    break;
                }
                if (deadlineReached(deadlineNanos)) {
                    VerificationV2WireModels.VerifyRequest dummy = buildWireRequest(
                            entry, loadedById.get(entry.candidateId()), plan, asOf, true, 1,
                            request.maxEvidenceChars(), null);
                    responsesById.put(entry.candidateId(), deadlineError(dummy, metrics));
                    continue;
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
                        VerificationV2WireModels.VerifyResponse resp = invokeBeforeDeadline(aiReq, deadlineNanos, metrics);
                        used = Math.min(reserved, resp.paidModelAttempts());
                        metrics.record(resp);

                        // Single bounded correction attempt ONLY if budget permits and failure is retryable (V29, V35)
                        if (request.allowCorrectionRetry()
                                && resp.retryableValidationFailure()
                                && resp.sanitizedRetryFeedback() != null
                                && !deadlineReached(deadlineNanos)
                                && !Thread.currentThread().isInterrupted()
                                && budget.acquireUpTo(1) == 1) {
                            int retryUsed = 0;
                            try {
                                VerificationV2WireModels.VerifyRequest retryReq = buildWireRequest(
                                        entry, ev, plan, asOf, true, 1, request.maxEvidenceChars(),
                                        resp.sanitizedRetryFeedback());
                                VerificationV2WireModels.VerifyResponse retryResp = invokeBeforeDeadline(retryReq, deadlineNanos, metrics);
                                retryUsed = Math.min(1, retryResp.paidModelAttempts());
                                metrics.record(retryResp);
                                metrics.correctionAttempt();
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
                    responsesById.put(item.getKey(), awaitResponse(item.getValue(), deadlineNanos));
                } catch (TimeoutException ex) {
                    item.getValue().cancel(true);
                    HybridRetrievalResult.HybridCandidateEntry timedOutEntry = needsAiQueue.stream()
                            .filter(e -> e.candidateId() == item.getKey())
                            .findFirst().orElseThrow();
                    VerificationV2WireModels.VerifyRequest dummy = buildWireRequest(
                            timedOutEntry, loadedById.get(item.getKey()), plan, asOf, true, 1,
                            request.maxEvidenceChars(), null);
                    responsesById.put(item.getKey(), deadlineError(dummy, metrics));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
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
            metrics.recordStage2ElapsedMs((System.nanoTime() - stage2Start) / 1_000_000L);
        }
    }

    private static boolean deadlineReached(long deadlineNanos) {
        return deadlineNanos - System.nanoTime() <= 0;
    }

    private static VerificationV2WireModels.VerifyResponse awaitResponse(
            Future<VerificationV2WireModels.VerifyResponse> future, long deadlineNanos)
            throws InterruptedException, ExecutionException, TimeoutException {
        // A completed later-ranked response can still be collected after an earlier timeout.
        return future.get(Math.max(0L, deadlineNanos - System.nanoTime()), TimeUnit.NANOSECONDS);
    }

    private static VerificationV2WireModels.VerifyResponse deadlineError(
            VerificationV2WireModels.VerifyRequest req, ExecutionMetrics metrics) {
        VerificationV2WireModels.VerifyResponse response = timeoutResponse(req);
        metrics.record(response);
        return response;
    }

    private static VerificationV2WireModels.VerifyResponse timeoutResponse(
            VerificationV2WireModels.VerifyRequest req) {
        // No confirmed paid attempts: an interrupted transport may still be processing remotely.
        return CandidateVerifierV2Client.syntheticTechnicalError(
                req, "provider_timeout", "Verification deadline exceeded", 0, 0);
    }

    private VerificationV2WireModels.VerifyResponse invokeBeforeDeadline(
            VerificationV2WireModels.VerifyRequest req, long deadlineNanos, ExecutionMetrics metrics) {
        if (deadlineReached(deadlineNanos) || Thread.currentThread().isInterrupted()) {
            return timeoutResponse(req);
        }
        metrics.pythonRequest();
        return invokeAndValidate(req);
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

    static final class ExecutionMetrics {
        private final AtomicInteger pythonRequests = new AtomicInteger();
        private final AtomicInteger paidAttempts = new AtomicInteger();
        private final AtomicInteger correctionAttempts = new AtomicInteger();
        private final AtomicInteger timeoutCount = new AtomicInteger();
        private final AtomicInteger promptTokens = new AtomicInteger();
        private final AtomicLong stage1ElapsedMs = new AtomicLong();
        private final AtomicLong stage2ElapsedMs = new AtomicLong();
        private final AtomicInteger aiCandidateCount = new AtomicInteger();

        void recordStage1ElapsedMs(long ms) { stage1ElapsedMs.set(Math.max(0L, ms)); }
        void recordStage2ElapsedMs(long ms) { stage2ElapsedMs.set(Math.max(0L, ms)); }
        void recordAiCandidateCount(int count) { aiCandidateCount.set(Math.max(0, count)); }
        long stage1ElapsedMs() { return stage1ElapsedMs.get(); }
        long stage2ElapsedMs() { return stage2ElapsedMs.get(); }
        int aiCandidateCount() { return aiCandidateCount.get(); }
        int paidAttempts() { return paidAttempts.get(); }
        private final AtomicInteger completionTokens = new AtomicInteger();
        private final AtomicInteger totalTokens = new AtomicInteger();

        void pythonRequest() {
            pythonRequests.incrementAndGet();
        }

        void correctionAttempt() {
            correctionAttempts.incrementAndGet();
        }

        void record(VerificationV2WireModels.VerifyResponse resp) {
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

        VerifiedSearchV2Result.Telemetry toTelemetry(
                int plannerCalls, int embeddingCalls, int sqlStatements, long elapsedMs) {
            return new VerifiedSearchV2Result.Telemetry(
                    plannerCalls, embeddingCalls, sqlStatements,
                    pythonRequests.get(), paidAttempts.get(), correctionAttempts.get(),
                    timeoutCount.get(), promptTokens.get(), completionTokens.get(), totalTokens.get(),
                    elapsedMs);
        }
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
