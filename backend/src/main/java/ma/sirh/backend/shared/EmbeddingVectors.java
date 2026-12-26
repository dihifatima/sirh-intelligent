package ma.sirh.backend.shared;

/** Validates and normalizes query vectors before similarity retrieval. */
public final class EmbeddingVectors {
    private EmbeddingVectors() {}

    public static double[] normalize(double[] vector) {
        if (vector == null || vector.length != EmbeddingContract.DIMENSIONS) {
            throw new IllegalArgumentException("Embedding vector must have exactly 4096 coordinates");
        }
        double normSq = 0.0;
        for (double v : vector) {
            if (!Double.isFinite(v)) {
                throw new IllegalArgumentException("Embedding vector contains non-finite values");
            }
            normSq += v * v;
        }
        double norm = Math.sqrt(normSq);
        if (!Double.isFinite(norm) || norm <= 0.0) {
            throw new IllegalArgumentException("Embedding vector must have positive L2 norm");
        }
        double[] unit = new double[vector.length];
        for (int i = 0; i < vector.length; i++) {
            unit[i] = vector[i] / norm;
        }
        return unit;
    }
}
