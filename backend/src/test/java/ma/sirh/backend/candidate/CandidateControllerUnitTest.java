package ma.sirh.backend.candidate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import java.util.List;
import org.mockito.InjectMocks;

@ExtendWith(MockitoExtension.class)
class CandidateControllerUnitTest {
    @Mock CandidateQueryService service;
    @InjectMocks CandidateController controller;

    @Test void listsCandidates() {
        CandidatePage page = new CandidatePage(List.of(), 0, 20, 0, 0);
        when(service.list(0, 20)).thenReturn(page);
        var response = controller.list(0, 20);
        assertEquals(200, response.getStatusCode().value());
        assertSame(page, response.getBody());
    }

    @Test void rejectsInvalidPagination() {
        assertEquals(400, controller.list(-1, 20).getStatusCode().value());
        assertEquals(400, controller.list(0, 0).getStatusCode().value());
        assertEquals(400, controller.list(0, 101).getStatusCode().value());
        verifyNoMoreInteractions(service);
    }

    @Test void returnsExistingProfile() {
        CandidateProfile profile = new CandidateProfile(1L, "A", null, null, null, null, null, null,
                List.of(), List.of(), List.of(), null);
        when(service.get(1L)).thenReturn(profile);
        assertSame(profile, controller.get(1L).getBody());
    }

    @Test void returns404ForUnknownProfile() {
        when(service.get(2L)).thenReturn(null);
        assertEquals(404, controller.get(2L).getStatusCode().value());
    }
}
