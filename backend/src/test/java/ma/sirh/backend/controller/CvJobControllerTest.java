package ma.sirh.backend.controller;

import static ma.sirh.backend.controller.ControllerTestSupport.sampleReturnOf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import ma.sirh.backend.dto.CvJobResponse;
import ma.sirh.backend.service.CvJobService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

class CvJobControllerTest {

    private static final int MAX_BYTES = 10 * 1024 * 1024;
    private static final String TOO_LARGE = "PDF supérieur à 10 Mo";

    private CvJobService service;
    private CvJobController controller;

    @BeforeEach
    void setUp() {
        service = mock(CvJobService.class);
        controller = new CvJobController(service);
    }

    private static MockMultipartFile pdf(String content) {
        return new MockMultipartFile("file", "cv.pdf", MediaType.APPLICATION_PDF_VALUE,
                content.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static CvJobService.Submission submission(Object candidateId, Object jobId, boolean reused) {
        CvJobService.Submission submission = mock(CvJobService.Submission.class);
        doReturn(candidateId).when(submission).candidateId();
        doReturn(jobId).when(submission).jobId();
        doReturn(reused).when(submission).reused();
        return submission;
    }


    @Test
    void submitReturns413WhenDeclaredSizeExceedsLimit() throws IOException {
        MultipartFile file = mock(MultipartFile.class);
        doReturn((long) MAX_BYTES + 1).when(file).getSize();

        ResponseEntity<?> response = controller.submit(file);

        assertEquals(413, response.getStatusCode().value());
        assertEquals(Map.of("error", TOO_LARGE), response.getBody());
        verifyNoInteractions(service);
    }

    @Test
    void submitReturns415WhenContentTypeIsNotPdf() throws IOException {
        MockMultipartFile file = new MockMultipartFile("file", "cv.txt", "text/plain",
                "hello".getBytes(StandardCharsets.UTF_8));

        ResponseEntity<?> response = controller.submit(file);

        assertEquals(415, response.getStatusCode().value());
        assertEquals(Map.of("error", "Fichier PDF requis"), response.getBody());
        verifyNoInteractions(service);
    }

    @Test
    void submitReturns415WhenContentTypeIsMissing() throws IOException {
        MockMultipartFile file = new MockMultipartFile("file", "cv", null,
                "%PDF-1.4".getBytes(StandardCharsets.ISO_8859_1));

        ResponseEntity<?> response = controller.submit(file);

        assertEquals(415, response.getStatusCode().value());
        verifyNoInteractions(service);
    }

    @Test
    void submitReturns413WhenActualBytesExceedLimit() throws IOException {
        MultipartFile file = mock(MultipartFile.class);
        doReturn(1L).when(file).getSize();
        doReturn(MediaType.APPLICATION_PDF_VALUE).when(file).getContentType();
        doReturn(new byte[MAX_BYTES + 1]).when(file).getBytes();

        ResponseEntity<?> response = controller.submit(file);

        assertEquals(413, response.getStatusCode().value());
        assertEquals(Map.of("error", TOO_LARGE), response.getBody());
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "%PDF", "XPDF-", "%XDF-", "%PXF-", "%PDX-", "%PDFX"})
    void submitReturns400WhenPdfSignatureIsInvalid(String content) throws IOException {
        ResponseEntity<?> response = controller.submit(pdf(content));

        assertEquals(400, response.getStatusCode().value());
        assertEquals(Map.of("error", "Signature PDF invalide"), response.getBody());
        verifyNoInteractions(service);
    }


    @Test
    void submitReturns200WhenCandidateAlreadyImported() throws IOException {
        Object candidateId = sampleReturnOf(CvJobService.Submission.class, "candidateId");
        doReturn(submission(candidateId, null, false)).when(service).submit(any(byte[].class));

        ResponseEntity<?> response = controller.submit(pdf("%PDF-1.4 contenu"));

        assertEquals(200, response.getStatusCode().value());
        assertEquals(Map.of("candidateId", candidateId, "alreadyImported", true), response.getBody());
    }

    @Test
    void submitReturns202WithNewJob() throws IOException {
        Object jobId = sampleReturnOf(CvJobService.Submission.class, "jobId");
        doReturn(submission(null, jobId, false)).when(service).submit(any(byte[].class));

        ResponseEntity<?> response = controller.submit(pdf("%PDF-"));

        assertEquals(202, response.getStatusCode().value());
        assertEquals(Map.of("jobId", jobId, "alreadyProcessing", false), response.getBody());
    }

    @Test
    void submitReturns202WithReusedJob() throws IOException {
        Object jobId = sampleReturnOf(CvJobService.Submission.class, "jobId");
        doReturn(submission(null, jobId, true)).when(service).submit(any(byte[].class));

        ResponseEntity<?> response = controller.submit(pdf("%PDF-1.7 contenu"));

        assertEquals(202, response.getStatusCode().value());
        assertEquals(Map.of("jobId", jobId, "alreadyProcessing", true), response.getBody());
    }

    @Test
    void submitReturns429WhenExecutorRejectsTask() throws IOException {
        doThrow(new RejectedExecutionException("File d'attente pleine")).when(service).submit(any(byte[].class));

        ResponseEntity<?> response = controller.submit(pdf("%PDF-1.4 contenu"));

        assertEquals(429, response.getStatusCode().value());
        assertEquals(Map.of("error", "File d'attente pleine"), response.getBody());
    }

    // ---------- GET /{id} ----------

    @Test
    void getReturns200WhenJobExists() {
        UUID id = UUID.randomUUID();
        CvJobResponse job = mock(CvJobResponse.class);
        doReturn(job).when(service).get(id);

        ResponseEntity<?> response = controller.get(id);

        assertEquals(200, response.getStatusCode().value());
        assertSame(job, response.getBody());
    }

    @Test
    void getReturns404WhenJobDoesNotExist() {
        UUID id = UUID.randomUUID();
        doReturn(null).when(service).get(id);

        ResponseEntity<?> response = controller.get(id);

        assertEquals(404, response.getStatusCode().value());
        assertEquals(Map.of("error", "Job introuvable"), response.getBody());
        verify(service).get(id);
    }


    @Test
    void tooLargeHandlerReturns413() {
        ResponseEntity<?> response = controller.tooLarge();

        assertEquals(413, response.getStatusCode().value());
        assertEquals(Map.of("error", TOO_LARGE), response.getBody());
    }
}