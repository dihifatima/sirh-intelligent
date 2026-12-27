package ma.sirh.backend.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.time.LocalDate;
import java.util.List;
import ma.sirh.backend.search.v2.verification.VerifiedSearchV2Coordinator;
import org.junit.jupiter.api.Test;

class SearchControllerTest {
    CandidateSearchService structured = mock(CandidateSearchService.class);
    VerifiedSearchV2Coordinator verified = mock(VerifiedSearchV2Coordinator.class);
    SearchController controller = new SearchController(structured, verified);

    static SearchV2Request request(String query, List<SearchV2Request.ClarificationAnswer> answers, Boolean force) {
        return new SearchV2Request(query, null, null, null, null, null, null, null, null, null, null, null,
                answers, force);
    }

    int code(SearchV2Request request) { return controller.searchV2(request).getStatusCode().value(); }

    @Test void questionInvalide() {
        for (var r : new SearchV2Request[] {null, request(null, null, null), request(" ", null, null),
                request("x".repeat(1501), null, null)}) {
            assertThat(code(r)).isEqualTo(400);
        }
    }

    @Test void rechercheVerifiee() {
        assertThat(code(request(" java ", null, null))).isEqualTo(200);
        verify(verified).searchAndVerify(eq("java"), any(), any());
        assertThat(code(request("java", null, true))).isEqualTo(200);
        verify(verified).searchAndVerify(eq("java"), eq(List.of()), eq(true), any(), any());
        assertThat(code(request("java", List.of(new SearchV2Request.ClarificationAnswer("a", "b", "c", "d")),
                null))).isEqualTo(200);
    }

    @Test void erreurIa() {
        when(verified.searchAndVerify(anyString(), any(), any()))
                .thenThrow(new SemanticSearchException(503, "ko"));
        assertThat(code(request("java", null, false))).isEqualTo(503);
    }

    @Test void valeursExplicites() {
        var r = new SearchV2Request("q", LocalDate.of(2026, 1, 1), 0, 10, 50, 50, 60, 5, 5, 1, false, 5000);
        assertThat(r.clarificationAnswers()).isEmpty();
        assertThat(r.retrievalRequest()).isNotNull();
        assertThat(r.verificationRequest()).isNotNull();
    }

    @Test void rechercheStructureeEtRoutesObsoletes() {
        var request = new CandidateSearchRequest("q", null, null, null, null);
        assertThat(controller.search(request).getStatusCode().value()).isEqualTo(200);
        when(structured.search(request)).thenThrow(new IllegalArgumentException("x"));
        assertThat(controller.search(request).getStatusCode().value()).isEqualTo(400);
        assertThat(controller.deprecatedSearch().getStatusCode().value()).isEqualTo(410);
    }
}
