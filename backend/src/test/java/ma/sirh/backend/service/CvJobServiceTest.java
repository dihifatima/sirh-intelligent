package ma.sirh.backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.matches;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import ma.sirh.backend.dto.CvJobResponse;
import ma.sirh.backend.entity.Candidate;
import ma.sirh.backend.repository.CandidateRepository;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;

class CvJobServiceTest {

    private static final String OK_JSON = "{\"profile\":{\"name\":\"Salma El Amrani\"},\"vectors\":[1,2,3]}";

    private final CandidateImportService importer = mock(CandidateImportService.class);
    private final CandidateRepository candidates = mock(CandidateRepository.class);
    private final CountDownLatch release = new CountDownLatch(1);
    private MockRestServiceServer server;
    private CvJobService service;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://cv");
        server = MockRestServiceServer.bindTo(builder).build();
        service = new CvJobService(builder.build(), importer, candidates);
    }

    @AfterEach
    void tearDown() {
        release.countDown();
        service.shutdown();
    }

    private void respondWith(ResponseCreator creator) {
        server.expect(ExpectedCount.manyTimes(), requestTo("http://cv/analyze-pdf"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(creator);
    }

    private ResponseCreator blocked() {
        return request -> {
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return withSuccess(OK_JSON, MediaType.APPLICATION_JSON).createResponse(request);
        };
    }

    private CvJobResponse waitFor(UUID id, String status) {
        Awaitility.await().pollDelay(Duration.ZERO).pollInterval(Duration.ofMillis(5))
                .atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(service.get(id).status()).isEqualTo(status));
        return service.get(id);
    }

    private static byte[] pdf(String content) { return content.getBytes(); }

    @Test
    void submit_reusesAlreadyImportedCandidate() {
        Candidate existing = new Candidate();
        existing.id = 5L;
        when(candidates.findByPdfSha256(anyString())).thenReturn(Optional.of(existing));

        CvJobService.Submission submission = service.submit(pdf("cv"));

        assertThat(submission).isEqualTo(new CvJobService.Submission(null, 5L, true));
    }

    @Test
    void submit_processesPdfAndStoresProfile() {
        respondWith(withSuccess(OK_JSON, MediaType.APPLICATION_JSON));
        when(importer.save(any(), any(), any())).thenReturn(9L);

        CvJobService.Submission submission = service.submit(pdf("cv-1"));

        assertThat(submission.jobId()).isNotNull();
        assertThat(submission.candidateId()).isNull();
        assertThat(submission.reused()).isFalse();

        CvJobResponse response = waitFor(submission.jobId(), "SUCCEEDED");
        assertThat(response.candidateId()).isEqualTo(9L);
        assertThat(response.error()).isNull();
        assertThat(response.result().path("name").asText()).isEqualTo("Salma El Amrani");
        verify(importer).save(eq(submission.jobId()), matches("[0-9a-f]{64}"), any(JsonNode.class));
    }

    @Test
    void submit_samePdfWhileActive_returnsSameJob() {
        respondWith(blocked());
        when(importer.save(any(), any(), any())).thenReturn(1L);

        CvJobService.Submission first = service.submit(pdf("cv-actif"));
        CvJobService.Submission second = service.submit(pdf("cv-actif"));

        assertThat(second).isEqualTo(new CvJobService.Submission(first.jobId(), null, true));
        release.countDown();
        waitFor(first.jobId(), "SUCCEEDED");
    }

    @Test
    void submit_samePdfAfterCompletion_createsNewJob() {
        respondWith(withSuccess(OK_JSON, MediaType.APPLICATION_JSON));
        when(importer.save(any(), any(), any())).thenReturn(1L);

        CvJobService.Submission first = service.submit(pdf("cv-repete"));
        waitFor(first.jobId(), "SUCCEEDED");
        CvJobService.Submission second = service.submit(pdf("cv-repete"));

        assertThat(second.jobId()).isNotEqualTo(first.jobId());
        assertThat(second.reused()).isFalse();
        waitFor(second.jobId(), "SUCCEEDED");
    }

    @Test
    void submit_evictsOldestFinishedJob_whenStoreIsFull() {
        respondWith(withSuccess(OK_JSON, MediaType.APPLICATION_JSON));
        when(importer.save(any(), any(), any())).thenReturn(1L);

        UUID firstId = null;
        for (int i = 0; i < 100; i++) {
            UUID id = service.submit(pdf("cv-" + i)).jobId();
            if (i == 0) firstId = id;
            waitFor(id, "SUCCEEDED");
        }
        assertThat(service.get(firstId)).isNotNull();

        UUID last = service.submit(pdf("cv-101")).jobId();

        assertThat(service.get(firstId)).isNull();
        waitFor(last, "SUCCEEDED");
    }

    @Test
    void submit_afterShutdown_isRejected() {
        service.shutdown();

        assertThatThrownBy(() -> service.submit(pdf("cv")))
                .isInstanceOf(RejectedExecutionException.class)
                .hasMessage("File d'attente IA pleine");
    }

    @Test
    void get_unknownJob_returnsNull() {
        assertThat(service.get(UUID.randomUUID())).isNull();
    }

    @Test
    void process_httpError_isReported() {
        respondWith(withServerError());

        CvJobResponse response = waitFor(service.submit(pdf("cv-500")).jobId(), "FAILED");

        assertThat(response.error()).isEqualTo("FastAPI a refusé l'extraction (HTTP 500)");
    }

    @Test
    void process_timeout_isReported() {
        respondWith(request -> {
            throw new SocketTimeoutException("timeout");
        });

        CvJobResponse response = waitFor(service.submit(pdf("cv-timeout")).jobId(), "FAILED");

        assertThat(response.error()).isEqualTo("Délai d'extraction FastAPI dépassé");
    }

    @Test
    void process_ioError_isReportedAsUnavailable() {
        respondWith(request -> {
            throw new IOException("refused");
        });

        CvJobResponse response = waitFor(service.submit(pdf("cv-io")).jobId(), "FAILED");

        assertThat(response.error()).isEqualTo("FastAPI indisponible");
    }

    @Test
    void process_nonObjectJson_isReported() {
        respondWith(withSuccess("[]", MediaType.APPLICATION_JSON));

        CvJobResponse response = waitFor(service.submit(pdf("cv-array")).jobId(), "FAILED");

        assertThat(response.error()).isEqualTo("Réponse JSON FastAPI invalide");
    }

    @Test
    void process_importerIllegalState_keepsItsMessage() {
        respondWith(withSuccess(OK_JSON, MediaType.APPLICATION_JSON));
        when(importer.save(any(), any(), any())).thenThrow(new IllegalStateException("Erreur interne"));

        CvJobResponse response = waitFor(service.submit(pdf("cv-state")).jobId(), "FAILED");

        assertThat(response.error()).isEqualTo("Erreur interne");
    }

    @Test
    void process_importerFailure_isReportedAsPersistenceError() {
        respondWith(withSuccess(OK_JSON, MediaType.APPLICATION_JSON));
        when(importer.save(any(), any(), any())).thenThrow(new IllegalArgumentException("invalide"));

        CvJobResponse response = waitFor(service.submit(pdf("cv-persist")).jobId(), "FAILED");

        assertThat(response.error()).isEqualTo("Échec de la persistance du profil extrait");
    }
}