package ma.sirh.backend.search;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import ma.sirh.backend.search.v2.verification.VerifiedSearchV2Coordinator;
import org.mockito.InjectMocks;

@ExtendWith(MockitoExtension.class)
class SearchControllerUnitTest {
    @Mock CandidateSearchService structured;
    @Mock VerifiedSearchV2Coordinator verified;
    @InjectMocks SearchController controller;

    @Test void rejectsMissingQuestion() {
        assertEquals(400, controller.searchV2(null).getStatusCode().value());
        verifyNoMoreInteractions(verified);
    }

    @Test void deprecatedEndpointsReturn410() {
        assertEquals(410, controller.deprecatedSearch().getStatusCode().value());
    }

    @Test void structuredSearchMapsInvalidInput() {
        var request = new CandidateSearchRequest("java", null, null, 0, 20);
        when(structured.search(request)).thenThrow(new IllegalArgumentException("bad"));
        assertEquals(400, controller.search(request).getStatusCode().value());
    }
}
