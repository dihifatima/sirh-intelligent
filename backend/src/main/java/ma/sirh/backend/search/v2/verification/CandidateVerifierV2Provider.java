package ma.sirh.backend.search.v2.verification;

/**
 * Seam for invoking single-candidate V2 verification (implemented by
 * {@link CandidateVerifierV2Client} over FastAPI {@code POST /verify-candidate-v2},
 * or deterministic test providers during offline verification and demos).
 */
public interface CandidateVerifierV2Provider {
    VerificationV2WireModels.VerifyResponse verifyCandidate(VerificationV2WireModels.VerifyRequest request);
}
