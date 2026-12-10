package ma.sirh.backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import ma.sirh.backend.config.EnrichmentException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class ApifyLinkedInClientTest {
    private RestClient.Builder builder() {
        return RestClient.builder().baseUrl("https://api.apify.com");
    }

    private ApifyLinkedInClient client(RestClient.Builder builder) {
        return new ApifyLinkedInClient(builder.build(), "harvestapi~linkedin-profile-search", 30_000);
    }

    @Test
    void startsARunWithTheSearchFilters() {
        RestClient.Builder builder = builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.apify.com/v2/acts/harvestapi~linkedin-profile-search/runs"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"searchQuery\":\"Java\"")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"maxItems\":10")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"Casablanca\"")))
                .andRespond(withSuccess("{\"data\":{\"id\":\"run-1\",\"defaultDatasetId\":\"set-1\"}}",
                        MediaType.APPLICATION_JSON));

        var start = client(builder).start("Java", "Casablanca", null, 10);

        assertEquals("run-1", start.runId());
        assertEquals("set-1", start.datasetId());
        server.verify();
    }

    @Test
    void reportsARefusedToken() {
        RestClient.Builder builder = builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.apify.com/v2/acts/harvestapi~linkedin-profile-search/runs"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        var client = client(builder);

        EnrichmentException error = assertThrows(EnrichmentException.class,
                () -> client.start("Java", null, null, 5));
        assertTrue(error.getMessage().contains("refus"));
    }

    @Test
    void reportsAnExhaustedCredit() {
        RestClient.Builder builder = builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.apify.com/v2/acts/harvestapi~linkedin-profile-search/runs"))
                .andRespond(withStatus(HttpStatus.PAYMENT_REQUIRED));
        var client = client(builder);

        EnrichmentException error = assertThrows(EnrichmentException.class,
                () -> client.start("Java", null, null, 5));
        assertTrue(error.getMessage().contains("Crédit"));
    }

    @Test
    void returnsDatasetItemsAndCostOnceTheRunSucceeded() {
        RestClient.Builder builder = builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.apify.com/v2/actor-runs/run-1"))
                .andRespond(withSuccess("{\"data\":{\"status\":\"RUNNING\"}}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api.apify.com/v2/actor-runs/run-1"))
                .andRespond(withSuccess("{\"data\":{\"status\":\"SUCCEEDED\",\"usageTotalUsd\":0.128}}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api.apify.com/v2/datasets/set-1/items?format=json&clean=true"))
                .andRespond(withSuccess("[{\"id\":\"urn:li:fsd_profile:1\"}]", MediaType.APPLICATION_JSON));

        var result = client(builder).waitForDataset("run-1", "set-1");

        assertEquals(1, result.items().size());
        assertEquals(0.128, result.costUsd(), 0.0001);
        server.verify();
    }

    @Test
    void failsWhenTheRunEndsInError() {
        RestClient.Builder builder = builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.apify.com/v2/actor-runs/run-2"))
                .andRespond(withSuccess("{\"data\":{\"status\":\"FAILED\"}}", MediaType.APPLICATION_JSON));
        var client = client(builder);

        assertThrows(EnrichmentException.class, () -> client.waitForDataset("run-2", "set-2"));
    }

    @Test
    void rejectsAMalformedDataset() {
        RestClient.Builder builder = builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.apify.com/v2/actor-runs/run-3"))
                .andRespond(withSuccess("{\"data\":{\"status\":\"SUCCEEDED\"}}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api.apify.com/v2/datasets/set-3/items?format=json&clean=true"))
                .andRespond(withSuccess("{\"not\":\"an array\"}", MediaType.APPLICATION_JSON));
        var client = client(builder);

        assertThrows(EnrichmentException.class, () -> client.waitForDataset("run-3", "set-3"));
    }
}
