package ma.sirh.backend.search.v2.verification;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.anything;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import java.io.IOException;
import java.net.SocketTimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;

class CandidateVerifierV2ClientTest {
    CandidateVerifierV2Client client(ResponseCreator response) {
        var builder = RestClient.builder().baseUrl("http://ai");
        MockRestServiceServer.bindTo(builder).build().expect(anything()).andRespond(response);
        return new CandidateVerifierV2Client(builder.build(), Fx.MAPPER);
    }

    static VerificationV2WireModels.VerifyRequest request() {
        var base = Fx.request(1, true);
        var profile = Fx.MAPPER.createObjectNode().put("email", "a@b.ma");
        profile.putObject("extraction_v2").putObject("draft").put("phone", "0");
        return new VerificationV2WireModels.VerifyRequest(1, base.plan(), Fx.DAY, profile, base.blocks(), true,
                false, base.sqlAtomHints(), null, true, 1, 5000, null);
    }

    static String json(Object value) {
        try {
            return Fx.MAPPER.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test void succes() {
        var body = json(Fx.matched(request(), 1, false));
        var response = client(withSuccess(body, MediaType.APPLICATION_JSON)).verifyCandidate(request());
        assertThat(response.finalStatus()).isEqualTo("matched");
    }

    @Test void erreursTechniques() {
        Object[][] cases = {
            {withStatus(HttpStatus.TOO_MANY_REQUESTS), "provider_rate_limit"},
            {withStatus(HttpStatus.GATEWAY_TIMEOUT), "provider_timeout"},
            {withServerError(), "provider_http_error"},
            {withException(new SocketTimeoutException()), "provider_timeout"},
            {withException(new IOException()), "provider_transport_error"},
            {withSuccess("{", MediaType.APPLICATION_JSON), "invalid_model_output"},
            {withSuccess("null", MediaType.APPLICATION_JSON), "invalid_model_output"},
            {withSuccess(), "invalid_model_output"}};
        for (Object[] c : cases) {
            var response = client((ResponseCreator) c[0]).verifyCandidate(request());
            assertThat(response.errorCategory()).isEqualTo(c[1]);
            assertThat(response.operationalStatus()).isEqualTo("technical_error");
        }
    }

    @Test void requeteObligatoire() {
        var client = client(withSuccess());
        assertThatIllegalArgumentException().isThrownBy(() -> client.verifyCandidate(null));
    }
}
