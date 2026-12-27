package ma.sirh.backend.search.v2.verification;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import ma.sirh.backend.search.v2.planning.PlanFixtures;
import ma.sirh.backend.search.v2.planning.SearchPlanV2;
import ma.sirh.backend.search.v2.retrieval.HybridRetrievalResult;
import ma.sirh.backend.search.v2.verification.VerificationV2WireModels.*;

final class Fx {
    static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules();
    static final LocalDate DAY = LocalDate.of(2026, 1, 1);

    static SearchPlanV2 plan() {
        try {
            return MAPPER.treeToValue(PlanFixtures.ready(), SearchPlanV2.class);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static VerifyRequest request(long id, boolean ai) {
        return new VerifyRequest(id, plan(), DAY, MAPPER.createObjectNode(), MAPPER.createArrayNode(), true, false,
                Map.of(), null, ai, ai ? 1 : 0, 5000, null);
    }

    /** Réponse cohérente avec le plan : verdict commun à tous les groupes. */
    static VerifyResponse response(VerifyRequest req, String status, String finalStatus, String verdict,
            boolean complete, int paid, boolean retryable) {
        var plan = req.plan();
        var proof = new EvidenceReference("e", "skills", null, null, null, List.of(1), List.of(1), "/c", "Java");
        var atoms = plan.atoms().stream().map(a -> new AtomResult(a.id(), a.kind(), verdict, "deterministic", "ok",
                "x", List.of(proof), null, List.of())).toList();
        var shared = plan.sharedActivityConstraints().stream()
                .map(s -> new SharedActivityResult(s.id(), s.atomIds(), verdict, "ok", List.of(), "x")).toList();
        var required = plan.requiredGroups().stream()
                .map(g -> new GroupResult(g.id(), false, verdict, complete, true, List.of())).toList();
        var preferred = plan.preferenceGroups().stream()
                .map(g -> new GroupResult(g.id(), true, verdict, complete, true, List.of())).toList();
        int sat = "satisfied".equals(verdict) ? 1 : 0;
        return new VerifyResponse("verification.v2", "v", null, req.candidateId(), req.asOf(), status, finalStatus,
                complete, "deferred_budget".equals(status), List.of(), sat, 1, sat, 1, 1, atoms, shared, required,
                preferred, false, List.of(), paid, 0, retryable, retryable ? "corrige" : null, null, null,
                Map.of("prompt_tokens", 1, "completion_tokens", 1, "total_tokens", 2), 1);
    }

    static VerifyResponse matched(VerifyRequest req, int paid, boolean retryable) {
        return response(req, "completed", "matched", "satisfied", true, paid, retryable);
    }

    static VerifyResponse deferred(VerifyRequest req) {
        return response(req, "deferred_budget", null, null, false, 0, false);
    }

    static HybridRetrievalResult.HybridCandidateEntry entry(long id, String pageRefs) {
        var hit = pageRefs == null ? null : new HybridRetrievalResult.SemanticPassageHit(id, 1, 1, "h1", "g1", 0,
                List.of("r1"), 1, 0, "skills", pageRefs);
        return new HybridRetrievalResult.HybridCandidateEntry(id, (int) id, 0.1, 0.1, 0, 1, null, true, false, null,
                hit, List.of(), List.of());
    }

    static VerificationEvidenceLoader.LoadedCandidateEvidence evidence(long id,
            VerificationEvidenceLoader.LoadStatus status) {
        return new VerificationEvidenceLoader.LoadedCandidateEvidence(id, status, "N", "Fès",
                MAPPER.createObjectNode(), MAPPER.createArrayNode(), true, false, "fp");
    }
}
