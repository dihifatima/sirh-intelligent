package ma.sirh.backend.candidate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CandidateControllerTest {
    CandidateQueryService service = mock(CandidateQueryService.class);
    CandidateController controller = new CandidateController(service);

    @ParameterizedTest @CsvSource({"-1,20", "0,0", "0,101"})
    void paginationInvalide(int page, int size) {
        assertThat(controller.list(page, size).getStatusCode().value()).isEqualTo(400);
        verifyNoInteractions(service);
    }

    @Test void liste() {
        var page = new CandidatePage(List.of(), 0, 20, 0, 0);
        when(service.list(0, 20)).thenReturn(page);
        assertThat(controller.list(0, 20).getBody()).isEqualTo(page);
    }

    @Test void detail() {
        assertThat(controller.get(1).getStatusCode().value()).isEqualTo(404);
        var profile = mock(CandidateProfile.class);
        when(service.get(2)).thenReturn(profile);
        assertThat(controller.get(2).getBody()).isSameAs(profile);
    }
}
