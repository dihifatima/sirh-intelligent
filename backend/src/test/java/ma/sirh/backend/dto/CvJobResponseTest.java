package ma.sirh.backend.dto;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CvJobResponseTest {

    private final JsonNode json = new ObjectMapper().createObjectNode().put("score", 90);

    @Test
    void accessors_equalsHashCodeToString() {
        UUID jobId = UUID.randomUUID();
        CvJobResponse r = new CvJobResponse(jobId, "DONE", json, null, 7L);

        assertThat(r.jobId()).isEqualTo(jobId);
        assertThat(r.status()).isEqualTo("DONE");
        assertThat(r.result()).isSameAs(json);
        assertThat(r.error()).isNull();
        assertThat(r.candidateId()).isEqualTo(7L);
        assertThat(r).isEqualTo(new CvJobResponse(jobId, "DONE", json, null, 7L))
                .hasSameHashCodeAs(new CvJobResponse(jobId, "DONE", json, null, 7L))
                .isNotEqualTo(new CvJobResponse(jobId, "FAILED", null, "erreur", null));
        assertThat(r.toString()).contains("DONE");
    }
}