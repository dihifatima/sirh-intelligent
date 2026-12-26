package ma.sirh.backend.search.v2.retrieval;

import java.util.List;
import java.util.Map;

/**
 * Embedding provider boundary for STEP 07 mandatory semantic hints.
 * Implemented by {@link SearchEmbeddingV2Client} for FastAPI {@code POST /embed-search-v2}
 * and replaceable by deterministic vector maps in offline tests.
 */
@FunctionalInterface
public interface QueryEmbeddingProvider {
    record HintInput(String id, String text) {}

    record BatchResult(Map<String, double[]> vectorsByHintId, int providerBatchCount) {}

    BatchResult embedHints(List<HintInput> hints);
}
