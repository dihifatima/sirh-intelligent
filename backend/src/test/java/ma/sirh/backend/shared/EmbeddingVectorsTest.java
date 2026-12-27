package ma.sirh.backend.shared;

import static org.assertj.core.api.Assertions.*;
import org.junit.jupiter.api.Test;

class EmbeddingVectorsTest {
    static double[] vector(double first) {
        double[] v = new double[EmbeddingContract.DIMENSIONS];
        v[0] = first;
        return v;
    }

    @Test void normalise() {
        assertThat(EmbeddingVectors.normalize(vector(5))[0]).isEqualTo(1.0);
    }

    @Test void refuseLesVecteursInvalides() {
        for (double[] v : new double[][] {null, new double[3], vector(0), vector(Double.NaN), vector(1e200)}) {
            assertThatIllegalArgumentException().isThrownBy(() -> EmbeddingVectors.normalize(v));
        }
    }
}
