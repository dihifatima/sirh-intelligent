package ma.sirh.backend.search.v2.verification;

import static org.assertj.core.api.Assertions.assertThat;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

class VerificationExecutorTest {
    VerificationExecutor.Result run(CandidateVerifierV2Provider provider, int count, int concurrency, int paid,
            long deadlineOffset, String refs) {
        var entries = LongStream.rangeClosed(1, count).mapToObj(i -> Fx.entry(i, refs)).toList();
        var loaded = LongStream.rangeClosed(1, count).boxed().collect(Collectors.toMap(i -> i,
                i -> Fx.evidence(i, VerificationEvidenceLoader.LoadStatus.LOADED)));
        var request = VerificationV2Request.defaults().withBudget(20, paid, concurrency, true);
        return new VerificationExecutor(provider, Fx.MAPPER).execute(entries, loaded, Fx.plan(), Fx.DAY, request,
                System.nanoTime() + deadlineOffset);
    }

    static final long LONG = 60_000_000_000L;

    @Test void sequentielAvecReferencesDePages() {
        for (String refs : new String[] {"[{\"block_id\":1},{\"block_ids\":[2,\"x\"]}]", "{}", "{", "", null}) {
            var result = run(r -> Fx.matched(r, r.allowAi() ? 1 : 0, false), 2, 1, 2, LONG, refs);
            assertThat(result.responses()).hasSize(2);
        }
    }

    @Test void deuxEtapesAvecCorrection() {
        for (int count : new int[] {1, 3}) {
            var result = run(r -> !r.allowAi() ? Fx.deferred(r)
                    : Fx.matched(r, 1, r.correctionFeedback() == null), count, 4, 10, LONG, null);
            assertThat(result.responses().values()).allMatch(r -> r.paidModelAttempts() == 2);
            assertThat(result.metrics().aiCandidateCount()).isEqualTo(count);
        }
    }

    @Test void sansBudgetOuBudgetEpuise() {
        assertThat(run(Fx::deferred, 2, 4, 0, LONG, null).responses()).hasSize(2);
        var result = run(r -> r.allowAi() ? Fx.matched(r, 1, false) : Fx.deferred(r), 3, 4, 1, LONG, null);
        assertThat(result.metrics().paidAttempts()).isEqualTo(1);
    }

    @Test void echecsDuFournisseur() {
        var stage1 = run(r -> { throw new IllegalStateException(); }, 2, 4, 2, LONG, null);
        assertThat(stage1.responses().values()).allMatch(r -> "technical_error".equals(r.operationalStatus()));
        var stage2 = run(r -> {
            if (r.allowAi()) throw new IllegalStateException();
            return Fx.deferred(r);
        }, 2, 4, 2, LONG, null);
        assertThat(stage2.responses().values()).allMatch(r -> "technical_error".equals(r.operationalStatus()));
    }

    @Test void reponsesNullesOuIncoherentes() {
        assertThat(run(r -> null, 1, 1, 1, LONG, null).responses().get(1L).errorCategory())
                .isEqualTo("invalid_model_output");
        assertThat(run(r -> Fx.matched(Fx.request(99, false), 0, false), 1, 1, 1, LONG, null)
                .responses().get(1L).errorCategory()).isEqualTo("invalid_model_output");
    }

    @Test void delaiDepasse() {
        for (int[] c : new int[][] {{2, 1}, {1, 4}, {3, 4}}) {
            assertThat(run(Fx::deferred, c[0], c[1], 1, -1, null).responses()).isEmpty();
        }
    }

    @Test void budget() {
        var budget = new VerificationExecutor.PaidCallBudget(2);
        assertThat(budget.acquireUpTo(0)).isZero();
        assertThat(budget.acquireUpTo(5)).isEqualTo(2);
        assertThat(budget.acquireUpTo(1)).isZero();
        budget.release(0);
        budget.release(1);
        assertThat(budget.remaining()).isEqualTo(1);
    }
}
