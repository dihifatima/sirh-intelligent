package ma.sirh.backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.net.SocketTimeoutException;
import java.util.Optional;
import java.util.UUID;
import ma.sirh.backend.entity.Candidate;
import ma.sirh.backend.repository.CandidateRepository;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

class CvJobServiceTest {
    private final CandidateRepository candidates = mock(CandidateRepository.class);
    private final CandidateImportService importer = mock(CandidateImportService.class);

    private CvJobService service(RestClient client) {
        return new CvJobService(client, importer, candidates);
    }

    @Test
    void storesTheGroundedProfileAndTheCandidateId() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://ai.test/analyze-pdf"))
                .andRespond(withSuccess("{\"profile\":{\"name\":\"Test\"},\"passages\":[]}",
                        MediaType.APPLICATION_JSON));
        when(importer.save(any(), any(), any())).thenReturn(12L);

        CvJobService.Job job = new CvJobService.Job(UUID.randomUUID(), "a".repeat(64));
        service(builder.build()).process(job, "%PDF-1.4".getBytes());

        assertEquals("SUCCEEDED", job.status);
        assertEquals(12L, job.candidateId);
        assertEquals("Test", job.result.path("name").asText());
        assertNull(job.error);
        server.verify();
    }

    @Test
    void reportsAnInvalidAnalysisResponse() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://ai.test/analyze-pdf"))
                .andRespond(withSuccess("[\"not\",\"an\",\"object\"]", MediaType.APPLICATION_JSON));

        CvJobService.Job job = new CvJobService.Job(UUID.randomUUID(), "b".repeat(64));
        service(builder.build()).process(job, "%PDF-1.4".getBytes());

        assertEquals("FAILED", job.status);
        assertTrue(job.error.contains("invalide"));
    }

    @Test
    void reportsAProviderTimeout() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://ai.test/analyze-pdf"))
                .andRespond(withSuccess("{\"profile\":{\"name\":\"Test\"}}", MediaType.APPLICATION_JSON));
        when(importer.save(any(), any(), any()))
                .thenThrow(new ResourceAccessException("read timed out", new SocketTimeoutException()));

        CvJobService.Job job = new CvJobService.Job(UUID.randomUUID(), "c".repeat(64));
        service(builder.build()).process(job, "%PDF-1.4".getBytes());

        assertEquals("FAILED", job.status);
        assertTrue(job.error.contains("Délai"));
        server.verify();
    }

    @Test
    void returnsAnAlreadyImportedCandidateWithoutQueueingAJob() {
        Candidate existing = new Candidate();
        existing.id = 33L;
        when(candidates.findByPdfSha256(any())).thenReturn(Optional.of(existing));

        var submission = service(mock(RestClient.class)).submit("%PDF-1.4 same".getBytes());

        assertEquals(33L, submission.candidateId());
        assertTrue(submission.reused());
        assertNull(submission.jobId());
    }

    @Test
    void exposesAQueuedJobByItsIdentifier() {
        CvJobService service = service(mock(RestClient.class));
        var submission = service.submit(("%PDF-1.4 " + UUID.randomUUID()).getBytes());

        assertTrue(service.get(submission.jobId()) != null);
        assertNull(service.get(UUID.randomUUID()));
    }

    @Test
    void reportsAnUnknownJobAsMissing() {
        assertNull(service(mock(RestClient.class)).get(UUID.randomUUID()));
    }

}
