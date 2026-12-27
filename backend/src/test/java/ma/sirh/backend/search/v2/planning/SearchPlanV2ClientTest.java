package ma.sirh.backend.search.v2.planning;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.anything;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import ma.sirh.backend.search.SearchV2Request.ClarificationAnswer;
import ma.sirh.backend.search.SemanticSearchException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;

class SearchPlanV2ClientTest {
    SearchPlanV2Client client(ResponseCreator response) {
        var builder = RestClient.builder().baseUrl("http://ai");
        MockRestServiceServer.bindTo(builder).build().expect(anything()).andRespond(response);
        return new SearchPlanV2Client(builder.build(), PlanFixtures.MAPPER);
    }

    static ResponseCreator ok() {
        return withSuccess(PlanFixtures.ready().toString(), MediaType.APPLICATION_JSON);
    }

    @Test void prepare() {
        assertThat(client(ok()).prepareSearchV2("java").status()).isEqualTo("ready");
        var answers = List.of(new ClarificationAnswer("a", "q", "o", "v"), new ClarificationAnswer("a", "q", "o", null));
        assertThat(client(ok()).prepareSearchV2("autre", answers, true)).isNotNull();
        assertThat(client(ok()).prepareSearchV2("java", null, false)).isNotNull();
    }

    @Test void entreesInvalides() {
        var client = client(ok());
        for (String query : new String[] {null, " ", "x".repeat(1501)}) {
            assertThatIllegalArgumentException().isThrownBy(() -> client.prepareSearchV2(query));
        }
        var valid = new ClarificationAnswer("a", "q", "o", null);
        assertThatIllegalArgumentException().isThrownBy(
                () -> client.prepareSearchV2("q", Collections.nCopies(6, valid), false));
        for (var bad : new ClarificationAnswer[] {null, new ClarificationAnswer("", "q", "o", null),
                new ClarificationAnswer("a", "", "o", null), new ClarificationAnswer("a", "q", "", null)}) {
            assertThatIllegalArgumentException().isThrownBy(
                    () -> client.prepareSearchV2("q", Collections.singletonList(bad), false));
        }
    }

    @Test void erreursHttp() {
        ResponseCreator[] responses = {withStatus(HttpStatus.BAD_GATEWAY), withServerError(),
                withException(new IOException())};
        int[] codes = {502, 503, 503};
        for (int i = 0; i < 3; i++) {
            var client = client(responses[i]);
            int expected = codes[i];
            assertThatThrownBy(() -> client.prepareSearchV2("java"))
                    .isInstanceOfSatisfying(SemanticSearchException.class,
                            e -> assertThat(e.status()).isEqualTo(expected));
        }
    }
}
