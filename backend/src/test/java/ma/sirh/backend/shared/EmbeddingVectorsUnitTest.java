package ma.sirh.backend.shared;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

class EmbeddingVectorsUnitTest {
    @Test void normalizesToUnitLength() {
        double[] v = new double[EmbeddingContract.DIMENSIONS];
        v[0] = 3; v[1] = 4;
        double[] unit = EmbeddingVectors.normalize(v);
        assertEquals(0.6, unit[0], 1e-12);
        assertEquals(0.8, unit[1], 1e-12);
        assertEquals(3, v[0]);
    }

    @Test void rejectsNullAndWrongSize() {
        assertThrows(IllegalArgumentException.class, () -> EmbeddingVectors.normalize(null));
        assertThrows(IllegalArgumentException.class, () -> EmbeddingVectors.normalize(new double[3]));
    }

    @Test void rejectsZeroAndNonFiniteVectors() {
        double[] v = new double[EmbeddingContract.DIMENSIONS];
        assertThrows(IllegalArgumentException.class, () -> EmbeddingVectors.normalize(v));
        v[5] = Double.NaN;
        assertThrows(IllegalArgumentException.class, () -> EmbeddingVectors.normalize(v));
    }
}
