package ma.sirh.backend.controller;

import static ma.sirh.backend.controller.ControllerTestSupport.sampleReturnOf;
import static ma.sirh.backend.controller.ControllerTestSupport.serviceUnavailableFor;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.Map;
import ma.sirh.backend.dto.CandidateSearchRequest;
import ma.sirh.backend.dto.VerifiedSearchRequest;
import ma.sirh.backend.service.CandidateQueryService;
import ma.sirh.backend.service.CandidateSearchService;
import ma.sirh.backend.service.SemanticSearchException;
import ma.sirh.backend.service.VerifiedSearchService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.ResponseEntity;

class CandidateControllerTest {

    private CandidateQueryService queryService;
    private CandidateSearchService searchService;
    private VerifiedSearchService verifiedSearchService;
    private CandidateController controller;

    @BeforeEach
    void setUp() {
        queryService = mock(CandidateQueryService.class);
        searchService = mock(CandidateSearchService.class);
        verifiedSearchService = mock(VerifiedSearchService.class);
        controller = new CandidateController(queryService, searchService, verifiedSearchService);
    }


    @Test
    void verifiedSearchReturns200WithResult() {
        VerifiedSearchRequest request = mock(VerifiedSearchRequest.class);
        Object result = sampleReturnOf(VerifiedSearchService.class, "search");
        doReturn(result).when(verifiedSearchService).search(request);

        ResponseEntity<?> response = controller.verifiedSearch(request);

        assertEquals(200, response.getStatusCode().value());
        assertSame(result, response.getBody());
    }

    @Test
    void verifiedSearchReturns400OnIllegalArgument() {
        VerifiedSearchRequest request = mock(VerifiedSearchRequest.class);
        doThrow(new IllegalArgumentException("Requête invalide")).when(verifiedSearchService).search(request);

        ResponseEntity<?> response = controller.verifiedSearch(request);

        assertEquals(400, response.getStatusCode().value());
        assertEquals(Map.of("error", "Requête invalide"), response.getBody());
    }

    @Test
    void verifiedSearchPropagatesSemanticSearchExceptionStatus() {
        VerifiedSearchRequest request = mock(VerifiedSearchRequest.class);
        SemanticSearchException exception = mock(SemanticSearchException.class);
        doReturn(serviceUnavailableFor(SemanticSearchException.class, "status")).when(exception).status();
        doReturn("Service IA indisponible").when(exception).getMessage();
        doThrow(exception).when(verifiedSearchService).search(request);

        ResponseEntity<?> response = controller.verifiedSearch(request);

        assertEquals(503, response.getStatusCode().value());
        assertEquals(Map.of("error", "Service IA indisponible"), response.getBody());
    }


    @Test
    void oldMatchReturns410() {
        ResponseEntity<?> response = controller.oldMatch();

        assertEquals(410, response.getStatusCode().value());
        assertEquals(Map.of("error", "Utilisez /api/candidates/search/verified"), response.getBody());
    }

    @Test
    void oldSemanticSearchReturns410() {
        ResponseEntity<?> response = controller.oldSemanticSearch();

        assertEquals(410, response.getStatusCode().value());
        assertEquals(Map.of("error", "Utilisez /api/candidates/search/verified"), response.getBody());
    }

    // ---------- POST /search ----------

    @Test
    void searchReturns200WithResult() {
        CandidateSearchRequest request = mock(CandidateSearchRequest.class);
        Object result = sampleReturnOf(CandidateSearchService.class, "search");
        doReturn(result).when(searchService).search(request);

        ResponseEntity<?> response = controller.search(request);

        assertEquals(200, response.getStatusCode().value());
        assertSame(result, response.getBody());
    }

    @Test
    void searchReturns400OnIllegalArgument() {
        CandidateSearchRequest request = mock(CandidateSearchRequest.class);
        doThrow(new IllegalArgumentException("Critères invalides")).when(searchService).search(request);

        ResponseEntity<?> response = controller.search(request);

        assertEquals(400, response.getStatusCode().value());
        assertEquals(Map.of("error", "Critères invalides"), response.getBody());
    }


    @ParameterizedTest
    @CsvSource({"-1,20", "0,0", "0,-5", "0,101"})
    void listReturns400OnInvalidPagination(int page, int size) {
        ResponseEntity<?> response = controller.list(page, size);

        assertEquals(400, response.getStatusCode().value());
        assertEquals(Map.of("error", "Pagination invalide"), response.getBody());
        verifyNoInteractions(queryService);
    }

    @ParameterizedTest
    @CsvSource({"0,1", "0,20", "3,50", "0,100"})
    void listReturns200OnValidPagination(int page, int size) {
        Object expected = sampleReturnOf(CandidateQueryService.class, "list");
        doReturn(expected).when(queryService).list(page, size);

        ResponseEntity<?> response = controller.list(page, size);

        assertEquals(200, response.getStatusCode().value());
        assertSame(expected, response.getBody());
    }


    @Test
    void getReturns200WhenCandidateExists() {
        Object profile = sampleReturnOf(CandidateQueryService.class, "get");
        doReturn(profile).when(queryService).get(5L);

        ResponseEntity<?> response = controller.get(5L);

        assertEquals(200, response.getStatusCode().value());
        assertSame(profile, response.getBody());
    }

    @Test
    void getReturns404WhenCandidateDoesNotExist() {
        doReturn(null).when(queryService).get(99L);

        ResponseEntity<?> response = controller.get(99L);

        assertEquals(404, response.getStatusCode().value());
        assertNull(response.getBody());
    }
}