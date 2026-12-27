package ma.sirh.backend.search.v2.retrieval;

import static org.assertj.core.api.Assertions.*;
import static ma.sirh.backend.search.v2.retrieval.EvidenceState.*;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RetrievalModelsTest {
    LocalDate day = LocalDate.of(2026, 1, 1);

    @Test void logiqueDeKleene() {
        assertThat(EvidenceState.and(SUPPORTED, SUPPORTED)).isEqualTo(SUPPORTED);
        assertThat(EvidenceState.and(UNKNOWN, CONTRADICTED)).isEqualTo(CONTRADICTED);
        assertThat(EvidenceState.and(SUPPORTED, UNKNOWN)).isEqualTo(UNKNOWN);
        assertThat(EvidenceState.or(UNKNOWN, SUPPORTED)).isEqualTo(SUPPORTED);
        assertThat(EvidenceState.or(CONTRADICTED, CONTRADICTED)).isEqualTo(CONTRADICTED);
        assertThat(EvidenceState.or(CONTRADICTED, UNKNOWN)).isEqualTo(UNKNOWN);
        assertThat(andAll(List.of(SUPPORTED, UNKNOWN))).isEqualTo(UNKNOWN);
        assertThat(orAll(List.of(UNKNOWN, SUPPORTED))).isEqualTo(SUPPORTED);
        for (EvidenceState state : values()) assertThat(fromCode(state.code())).isEqualTo(state);
        assertThatIllegalArgumentException().isThrownBy(() -> fromCode("x"));
        assertThatIllegalArgumentException().isThrownBy(() -> andAll(List.of()));
        assertThatIllegalArgumentException().isThrownBy(() -> andAll(null));
        assertThatIllegalArgumentException().isThrownBy(() -> orAll(List.of()));
        assertThatIllegalArgumentException().isThrownBy(() -> orAll(null));
    }

    @Test void requetesSql() {
        var r = SqlRetrievalRequest.defaults(day);
        assertThat(r.nextHitPage().hitPage()).isEqualTo(1);
        assertThat(r.nextUnresolvedPage().unresolvedPage()).isEqualTo(1);
        int[][] invalid = {{-1, 1, 0, 1}, {0, 1, -1, 1}, {0, 0, 0, 1}, {0, 101, 0, 1}, {0, 1, 0, 0}, {0, 1, 0, 101}};
        for (int[] v : invalid) {
            assertThatIllegalArgumentException().isThrownBy(() -> new SqlRetrievalRequest(day, v[0], v[1], v[2], v[3]));
        }
        assertThatIllegalArgumentException().isThrownBy(() -> SqlRetrievalRequest.defaults(null));
    }

    @Test void requetesHybrides() {
        var r = HybridRetrievalRequest.defaults(day);
        assertThat(r.withWindows(5, 6).semanticWindow()).isEqualTo(6);
        assertThat(r.withRrfK(2).rrfK()).isEqualTo(2);
        assertThat(r.withVisibleCandidateIds(Set.of(1L)).visibleCandidateIds()).containsExactly(1L);
        int[][] invalid = {
            {0, 1, 1, 0, 1, 0, 1}, {10001, 1, 1, 0, 1, 0, 1}, {1, 0, 1, 0, 1, 0, 1}, {1, 1001, 1, 0, 1, 0, 1},
            {1, 1, 0, 0, 1, 0, 1}, {1, 1, 1001, 0, 1, 0, 1}, {1, 1, 1, -1, 1, 0, 1}, {1, 1, 1, 0, 1, -1, 1},
            {1, 1, 1, 0, 0, 0, 1}, {1, 1, 1, 0, 101, 0, 1}, {1, 1, 1, 0, 1, 0, 0}, {1, 1, 1, 0, 1, 0, 101}};
        for (int[] v : invalid) {
            assertThatIllegalArgumentException().isThrownBy(
                    () -> new HybridRetrievalRequest(day, v[0], v[1], v[2], v[3], v[4], v[5], v[6], null));
        }
        assertThatIllegalArgumentException().isThrownBy(() -> HybridRetrievalRequest.defaults(null));
    }

    @Test void fusionRrf() {
        var out = ReciprocalRankFusion.fuse(java.util.Arrays.asList(1L, null, 1L, 2L, 3L), List.of(2L, 4L, 5L), 60, 2, 2);
        assertThat(out.items().getFirst().candidateId()).isEqualTo(2);
        assertThat(out.sqlTruncated()).isTrue();
        assertThat(out.semanticTruncated()).isTrue();
        assertThat(out.unionSize()).isEqualTo(3);
        assertThat(ReciprocalRankFusion.fuse(null, List.of(), 1, 1, 1).items()).isEmpty();
        assertThatIllegalArgumentException().isThrownBy(() -> ReciprocalRankFusion.fuse(null, null, 0, 1, 1));
        assertThatIllegalArgumentException().isThrownBy(() -> ReciprocalRankFusion.fuse(null, null, 1, 0, 1));
        assertThatIllegalArgumentException().isThrownBy(() -> ReciprocalRankFusion.fuse(null, null, 1, 1, 0));
        assertThat(ReciprocalRankFusion.slicePage(List.of(1, 2, 3), 1, 2)).containsExactly(3);
        assertThat(ReciprocalRankFusion.slicePage(List.of(1), 5, 2)).isEmpty();
        assertThatIllegalArgumentException().isThrownBy(() -> ReciprocalRankFusion.slicePage(List.of(), -1, 1));
        assertThatIllegalArgumentException().isThrownBy(() -> ReciprocalRankFusion.slicePage(List.of(), 0, 0));
    }

    @Test void resultatHybridePagine() {
        var result = new HybridRetrievalResult("v", day, HybridRetrievalResult.Status.EXECUTED,
                HybridRetrievalResult.SourceMode.NONE, null, null, null, HybridRetrievalResult.FusedPage.empty(0, 1),
                List.of(), null, HybridRetrievalResult.CoverageInfo.empty(1, 1, 1), null);
        assertThat(result.withPage(1, 10).page().totalPages()).isZero();
        assertThatIllegalArgumentException().isThrownBy(() -> result.withPage(-1, 10));
        assertThatIllegalArgumentException().isThrownBy(() -> result.withPage(0, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> result.withPage(0, 101));
    }
}
