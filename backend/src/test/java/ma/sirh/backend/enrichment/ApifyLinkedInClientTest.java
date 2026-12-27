package ma.sirh.backend.enrichment;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.anything;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import java.io.IOException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;

class ApifyLinkedInClientTest {
    MockRestServiceServer server;
    ApifyLinkedInClient client;

    @BeforeEach void setUp() {
        var builder = RestClient.builder().baseUrl("http://apify");
        server = MockRestServiceServer.bindTo(builder).build();
        client = new ApifyLinkedInClient(builder.build(), "actor", " ", 1);
    }

    static ResponseCreator json(String body) { return withSuccess(body, MediaType.APPLICATION_JSON); }

    void repond(ResponseCreator... responses) {
        server.reset();
        for (var r : responses) server.expect(ExpectedCount.once(), anything()).andRespond(r);
    }

    @Test void start() {
        repond(json("{\"data\":{\"id\":\"r\",\"defaultDatasetId\":\"d\"}}"));
        assertThat(client.start("q", "Maroc", "Dev", 10)).isEqualTo(new ApifyLinkedInClient.Start("r", "d"));
    }

    @Test void startErreurs() {
        for (ResponseCreator r : new ResponseCreator[] {json("{}"), withSuccess(),
                json("{\"data\":{\"id\":\"r\"}}"), withException(new IOException())}) {
            repond(r);
            assertThatThrownBy(() -> client.start("q", null, " ", 1)).isInstanceOf(EnrichmentException.class);
        }
        for (int code : new int[] {401, 403, 402, 429, 500}) {
            repond(withStatus(HttpStatus.valueOf(code)));
            assertThatThrownBy(() -> client.start("q", "", null, 1)).isInstanceOf(EnrichmentException.class);
        }
    }

    @Test void datasetReussi() {
        repond(json("{\"data\":{\"defaultDatasetId\":\"d\"}}"),
                json("{\"data\":{\"status\":\"SUCCEEDED\",\"usageTotalUsd\":0.2}}"), json("[{}]"));
        var result = client.fetchRunDataset("abcd");
        assertThat(result.items()).hasSize(1);
        assertThat(result.costUsd()).isEqualTo(0.2);
    }

    @Test void datasetErreurs() {
        assertThatIllegalArgumentException().isThrownBy(() -> client.fetchRunDataset(null));
        assertThatIllegalArgumentException().isThrownBy(() -> client.fetchRunDataset("?"));
        repond(json("{}"));
        assertThatThrownBy(() -> client.fetchRunDataset("abcd")).hasMessageContaining("introuvable");
        repond(json("{\"data\":{\"status\":\"FAILED\"}}"));
        assertThatThrownBy(() -> client.waitForDataset("r", "d")).hasMessageContaining("échec");
        for (ResponseCreator second : new ResponseCreator[] {json("{}"), withSuccess(),
                withServerError(), withException(new IOException())}) {
            repond(json("{\"data\":{\"status\":\"SUCCEEDED\"}}"), second);
            assertThatThrownBy(() -> client.waitForDataset("r", "d")).isInstanceOf(EnrichmentException.class);
        }
        for (ResponseCreator r : new ResponseCreator[] {withSuccess(), withServerError(),
                withException(new IOException())}) {
            repond(r);
            assertThatThrownBy(() -> client.waitForDataset("r", "d")).isInstanceOf(EnrichmentException.class);
        }
    }

    @Test void attenteInterrompue() {
        repond(json("{\"data\":{\"status\":\"RUNNING\"}}"));
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> client.waitForDataset("r", "d")).hasMessageContaining("interrompue");
        } finally {
            Thread.interrupted();
        }
    }

    @Test void coutEtPages() {
        assertThat(ApifyLinkedInClient.pagesFor(0)).isEqualTo(1);
        assertThat(ApifyLinkedInClient.pagesFor(26)).isEqualTo(2);
        assertThat(ApifyLinkedInClient.pagesFor(10_000)).isEqualTo(100);
        assertThat(ApifyLinkedInClient.estimatedCostUsd(25)).isEqualTo(0.35, within(1e-9));
    }

    @Test void credit() {
        repond(json("{\"data\":{\"plan\":{\"monthlyUsageCreditsUsd\":5}}}"),
                json("{\"data\":{\"totalUsageCreditsUsdAfterVolumeDiscount\":1}}"));
        client.ensureCredit(10);
        repond(json("{\"data\":{}}"), json("{\"data\":{\"totalUsageCreditsUsdAfterVolumeDiscount\":5}}"));
        assertThatThrownBy(() -> client.ensureCredit(10)).hasMessageContaining("insuffisant");
        for (ResponseCreator r : new ResponseCreator[] {withServerError(), withException(new IOException())}) {
            repond(r);
            assertThatCode(() -> client.ensureCredit(10)).doesNotThrowAnyException();
        }
    }

    @Test void constructeurSpring() {
        assertThatCode(() -> new ApifyLinkedInClient((String) null, "a", "m", 1000L)).doesNotThrowAnyException();
    }
}
