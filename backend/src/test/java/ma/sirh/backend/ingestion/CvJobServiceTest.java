package ma.sirh.backend.ingestion;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.anything;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import ma.sirh.backend.candidate.Candidate;
import ma.sirh.backend.candidate.CandidateRepository;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;

class CvJobServiceTest {
    CandidateImportService importer = mock(CandidateImportService.class);
    CandidateRepository candidates = mock(CandidateRepository.class);

    static CvJobResponse attendre(CvJobService service, UUID id) throws InterruptedException {
        for (int i = 0; i < 500; i++) {
            var job = service.get(id);
            if (job.status().equals("SUCCEEDED") || job.status().equals("FAILED")) return job;
            Thread.sleep(10);
        }
        throw new AssertionError("Job non terminé");
    }

    CvJobResponse traiter(ResponseCreator response) throws Exception {
        var builder = RestClient.builder().baseUrl("http://ai");
        MockRestServiceServer.bindTo(builder).build().expect(anything()).andRespond(response);
        var service = new CvJobService(builder.build(), importer, candidates);
        try {
            return attendre(service, service.submit(new byte[] {1}).jobId());
        } finally {
            service.shutdown();
        }
    }

    static ResponseCreator json(String body) { return withSuccess(body, MediaType.APPLICATION_JSON); }

    @Test void succes() throws Exception {
        when(importer.save(any(), anyString(), any())).thenReturn(4L);
        var job = traiter(json("{\"profile\":{\"extraction_v2\":{\"a\":1}}}"));
        assertThat(job.candidateId()).isEqualTo(4L);
        assertThat(job.result().has("a")).isTrue();
        assertThat(traiter(json("{\"profile\":{\"b\":1}}")).result().has("b")).isTrue();
    }

    @Test void echecs() throws Exception {
        assertThat(traiter(json("[]")).error()).contains("invalide");
        assertThat(traiter(withServerError()).error()).contains("refus").doesNotContain("500");
        assertThat(traiter(withException(new IOException())).error()).contains("indisponible").doesNotContain("FastAPI");
        assertThat(traiter(withException(new SocketTimeoutException())).error()).contains("Délai");
        when(importer.save(any(), anyString(), any())).thenThrow(new RuntimeException());
        assertThat(traiter(json("{}")).error()).contains("enregistrement");
    }

    @Test void candidatExistant() {
        var candidate = new Candidate();
        candidate.id = 2L;
        when(candidates.findByPdfSha256(anyString())).thenReturn(Optional.of(candidate));
        var service = new CvJobService(mock(RestClient.class), importer, candidates);
        assertThat(service.submit(new byte[] {1}).candidateId()).isEqualTo(2L);
        assertThat(service.get(UUID.randomUUID())).isNull();
    }

    @Test void reutilisationEtFilePleine() {
        var release = new CountDownLatch(1);
        RestClient client = mock(RestClient.class);
        when(client.post()).thenAnswer(c -> { release.await(); return null; });
        var service = new CvJobService(client, importer, candidates);
        try {
            var first = service.submit(new byte[] {0});
            assertThat(service.submit(new byte[] {0}).jobId()).isEqualTo(first.jobId());
            for (byte i = 1; i <= 8; i++) service.submit(new byte[] {i});
            assertThatThrownBy(() -> service.submit(new byte[] {9})).isInstanceOf(RejectedExecutionException.class);
        } finally {
            release.countDown();
            service.shutdown();
        }
    }

    @Test void anciensJobsEvinces() throws Exception {
        var service = new CvJobService(mock(RestClient.class), importer, candidates);
        UUID first = null;
        for (int i = 0; i <= 100; i++) {
            UUID id = service.submit(new byte[] {(byte) i}).jobId();
            if (first == null) first = id;
            attendre(service, id);
        }
        assertThat(service.get(first)).isNull();
        service.shutdown();
    }
}
