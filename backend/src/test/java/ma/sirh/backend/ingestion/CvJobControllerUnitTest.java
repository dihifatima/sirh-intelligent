package ma.sirh.backend.ingestion;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import org.mockito.InjectMocks;
import org.springframework.mock.web.MockMultipartFile;

@ExtendWith(MockitoExtension.class)
class CvJobControllerUnitTest {
    @Mock CvJobService service;
    @InjectMocks CvJobController controller;

    private static MockMultipartFile file(String type, String content) {
        return new MockMultipartFile("file", "cv.pdf", type, content.getBytes());
    }

    private int status(MockMultipartFile file) throws IOException {
        return controller.submit(file).getStatusCode().value();
    }

    @Test void rejectsBadUploads() throws IOException {
        assertEquals(415, status(file("text/plain", "%PDF-1.4")));
        assertEquals(400, status(file("application/pdf", "hello world")));
        assertEquals(413, status(new MockMultipartFile("file", "cv.pdf", "application/pdf",
                new byte[10 * 1024 * 1024 + 1])));
        verifyNoMoreInteractions(service);
    }

    @Test void acceptsNewPdf() throws IOException {
        when(service.submit(any(byte[].class)))
                .thenReturn(new CvJobService.Submission(UUID.randomUUID(), null, false));
        assertEquals(202, status(file("application/pdf", "%PDF-1.4")));
    }

    @Test void returnsExistingCandidate() throws IOException {
        when(service.submit(any(byte[].class))).thenReturn(new CvJobService.Submission(null, 3L, true));
        assertEquals(200, status(file("application/pdf", "%PDF-1.4")));
    }

    @Test void fullQueueReturns429() throws IOException {
        when(service.submit(any(byte[].class))).thenThrow(new RejectedExecutionException("full"));
        assertEquals(429, status(file("application/pdf", "%PDF-1.4")));
    }

    @Test void unknownJobReturns404() {
        UUID id = UUID.randomUUID();
        when(service.get(id)).thenReturn(null);
        assertEquals(404, controller.get(id).getStatusCode().value());
        assertEquals(413, controller.tooLarge().getStatusCode().value());
    }
}
