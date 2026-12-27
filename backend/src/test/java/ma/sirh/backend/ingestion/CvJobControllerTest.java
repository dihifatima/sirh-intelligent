package ma.sirh.backend.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

class CvJobControllerTest {
    CvJobService service = mock(CvJobService.class);
    CvJobController controller = new CvJobController(service);

    static MultipartFile pdf(String content, String type) {
        return new MockMultipartFile("file", "cv.pdf", type, content.getBytes());
    }

    int code(MultipartFile file) throws Exception { return controller.submit(file).getStatusCode().value(); }

    @Test void fichiersRefuses() throws Exception {
        MultipartFile gros = mock(MultipartFile.class);
        when(gros.getSize()).thenReturn(11L * 1024 * 1024);
        assertThat(code(gros)).isEqualTo(413);
        MultipartFile menteur = mock(MultipartFile.class);
        when(menteur.getContentType()).thenReturn("application/pdf");
        when(menteur.getBytes()).thenReturn(new byte[11 * 1024 * 1024]);
        assertThat(code(menteur)).isEqualTo(413);
        assertThat(code(pdf("%PDF-", "text/plain"))).isEqualTo(415);
        for (String bad : new String[] {"", "xPDF-", "%xDF-", "%PxF-", "%PDx-", "%PDFx"}) {
            assertThat(code(pdf(bad, "application/pdf"))).isEqualTo(400);
        }
        assertThat(controller.tooLarge().getStatusCode().value()).isEqualTo(413);
    }

    @Test void soumissions() throws Exception {
        when(service.submit(any())).thenReturn(new CvJobService.Submission(null, 1L, true),
                new CvJobService.Submission(UUID.randomUUID(), null, false))
                .thenThrow(new RejectedExecutionException("plein"));
        for (int expected : new int[] {200, 202, 429}) {
            assertThat(code(pdf("%PDF-1", "application/pdf"))).isEqualTo(expected);
        }
    }

    @Test void lecture() {
        UUID id = UUID.randomUUID();
        assertThat(controller.get(id).getStatusCode().value()).isEqualTo(404);
        when(service.get(id)).thenReturn(new CvJobResponse(id, "PENDING", null, null, null, null, false));
        assertThat(controller.get(id).getStatusCode().value()).isEqualTo(200);
    }
}
