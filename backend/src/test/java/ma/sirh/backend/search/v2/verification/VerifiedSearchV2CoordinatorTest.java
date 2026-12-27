package ma.sirh.backend.search.v2.verification;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static ma.sirh.backend.search.v2.verification.VerificationEvidenceLoader.LoadStatus.*;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import ma.sirh.backend.search.v2.retrieval.HybridRetrievalCoordinator;
import ma.sirh.backend.search.v2.retrieval.HybridRetrievalRequest;
import ma.sirh.backend.search.v2.retrieval.HybridRetrievalResult;
import org.junit.jupiter.api.Test;

class VerifiedSearchV2CoordinatorTest {
    HybridRetrievalCoordinator hybrid = mock(HybridRetrievalCoordinator.class);
    VerificationEvidenceLoader loader = mock(VerificationEvidenceLoader.class);
    CandidateVerifierV2Provider provider = r -> switch ((int) r.candidateId()) {
        case 5 -> Fx.matched(r, 0, false);
        case 6 -> Fx.response(r, "completed", "needs_review", "uncertain", true, 1, false);
        case 7 -> Fx.response(r, "completed", "not_matched", "not_established", true, 0, false);
        case 8 -> Fx.response(r, "completed", "incomplete", null, false, 0, false);
        case 9 -> CandidateVerifierV2Client.syntheticTechnicalError(r, "provider_timeout", "x", 0, 1);
        default -> Fx.deferred(r);
    };
    VerifiedSearchV2Coordinator coordinator =
            new VerifiedSearchV2Coordinator(hybrid, loader, provider, Fx.MAPPER);
    VerificationV2Request request = VerificationV2Request.defaults().withBudget(10, 0, 1, false);

    static HybridRetrievalResult shortlist(HybridRetrievalResult.Status status, int count) {
        var items = java.util.stream.LongStream.rangeClosed(1, count).mapToObj(i -> Fx.entry(i, null)).toList();
        return new HybridRetrievalResult("v", Fx.DAY, status, HybridRetrievalResult.SourceMode.SQL_ONLY, Fx.plan(),
                null, null, HybridRetrievalResult.FusedPage.empty(0, 20), items, null,
                HybridRetrievalResult.CoverageInfo.empty(1, 1, 60),
                new HybridRetrievalResult.Telemetry(1, 1, 1, 0, 0, 0));
    }

    @Test void classeTousLesCandidats() {
        var loaded = new LinkedHashMap<Long, VerificationEvidenceLoader.LoadedCandidateEvidence>();
        var statuses = new VerificationEvidenceLoader.LoadStatus[] {
                NOT_FOUND, UNAUTHORIZED, STALE_REVISION, NO_ANALYSIS, LOADED, LOADED, LOADED, LOADED, LOADED, LOADED};
        for (int i = 0; i < statuses.length; i++) loaded.put(i + 1L, Fx.evidence(i + 1, statuses[i]));
        when(loader.loadBatch(anyList(), any(), any()))
                .thenReturn(new VerificationEvidenceLoader.BatchLoadResult(loaded, 1));
        var result = coordinator.verifyShortlist(shortlist(HybridRetrievalResult.Status.EXECUTED, 11), request);
        assertThat(result.overallStatus()).isEqualTo(VerifiedSearchV2Result.OverallStatus.MATCHES_FOUND);
        assertThat(result.allMatched()).hasSize(1);
        assertThat(result.needsReview()).hasSize(1);
        assertThat(result.notMatched()).hasSize(1);
        assertThat(result.incomplete()).hasSize(1);
        assertThat(result.operationalIssues()).hasSize(6);
        assertThat(result.unprocessedCandidateIds()).containsExactly(11L);
        assertThat(result.verificationCoverage().verificationComplete()).isFalse();
        assertThat(result.withPage(1, 1).matchedPage().items()).isEmpty();
        assertThatIllegalArgumentException().isThrownBy(() -> result.withPage(-1, 1));
        assertThatIllegalArgumentException().isThrownBy(() -> result.withPage(0, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> result.withPage(0, 101));
    }

    @Test void statutsSansVerification() {
        when(hybrid.planAndRetrieve(eq("java"), any()))
                .thenReturn(shortlist(HybridRetrievalResult.Status.CLARIFICATION_REQUIRED, 0));
        var retrieval = HybridRetrievalRequest.defaults(Fx.DAY);
        assertThat(coordinator.searchAndVerify("java", retrieval, request).overallStatus())
                .isEqualTo(VerifiedSearchV2Result.OverallStatus.CLARIFICATION_REQUIRED);
        when(hybrid.planAndRetrieve(eq("java"), anyList(), eq(true), any()))
                .thenReturn(shortlist(HybridRetrievalResult.Status.INCOMPLETE_UNAVAILABLE, 0));
        assertThat(coordinator.searchAndVerify("java", List.of(), true, retrieval, request).overallStatus())
                .isEqualTo(VerifiedSearchV2Result.OverallStatus.RETRIEVAL_UNAVAILABLE);
        when(hybrid.retrieveWithVectors(any(), any(), anyMap()))
                .thenReturn(shortlist(HybridRetrievalResult.Status.EXECUTED, 0));
        assertThat(coordinator.verifyPlanWithVectors(Fx.plan(), retrieval, Map.of(), request).overallStatus())
                .isEqualTo(VerifiedSearchV2Result.OverallStatus.EMPTY_SHORTLIST);
    }

    @Test void entreesInvalides() {
        var ok = shortlist(HybridRetrievalResult.Status.EXECUTED, 0);
        assertThatIllegalArgumentException().isThrownBy(() -> coordinator.verifyShortlist(null, request));
        assertThatIllegalArgumentException().isThrownBy(() -> coordinator.verifyShortlist(ok, null));
        assertThatIllegalArgumentException().isThrownBy(() -> coordinator.searchAndVerify("q", null, null));
        assertThatIllegalArgumentException().isThrownBy(
                () -> coordinator.verifyPlanWithVectors(Fx.plan(), null, Map.of(), null));
        var doublon = mock(HybridRetrievalResult.class);
        when(doublon.plan()).thenReturn(Fx.plan());
        assertThatIllegalArgumentException().isThrownBy(() -> coordinator.verifyShortlist(doublon, request));
        when(doublon.referenceDate()).thenReturn(Fx.DAY);
        when(doublon.allFusedItems()).thenReturn(List.of(Fx.entry(1, null), Fx.entry(1, null)));
        assertThatIllegalArgumentException().isThrownBy(() -> coordinator.verifyShortlist(doublon, request));
        assertThatIllegalArgumentException().isThrownBy(
                () -> coordinator.verifyShortlist(mock(HybridRetrievalResult.class), request));
    }
}
