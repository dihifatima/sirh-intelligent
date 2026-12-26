package ma.sirh.backend.search.v2.verification;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import ma.sirh.backend.search.v2.planning.SearchPlanV2;
import ma.sirh.backend.search.v2.retrieval.HybridRetrievalResult;

/** Converts verified candidates into stable ranked results and explicit coverage metrics. */
final class VerificationResultAssembler {
    private VerificationResultAssembler() {}

    static VerifiedSearchV2Result assemble(
            HybridRetrievalResult shortlist,
            VerificationV2Request request,
            List<HybridRetrievalResult.HybridCandidateEntry> selected,
            List<Long> unprocessedIds,
            VerificationEvidenceLoader.BatchLoadResult loadedBatch,
            VerificationExecutor.Result execution,
            int plannerCalls,
            int embeddingCalls,
            long startedNanos) {
        SearchPlanV2 plan = shortlist.plan();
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
            VerificationV2WireModels.VerifyResponse resp = execution.responses().get(cid);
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
                selected.size() + unprocessedIds.size(),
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

        VerifiedSearchV2Result.Telemetry telemetry = execution.metrics().toTelemetry(
                plannerCalls, embeddingCalls, loadedBatch.executedSqlStatements(), elapsedMs);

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

}
