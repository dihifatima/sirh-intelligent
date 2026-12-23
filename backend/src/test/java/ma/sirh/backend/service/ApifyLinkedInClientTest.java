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
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"takePages\":1")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString(
                        "\"profileScraperMode\":\"Full + email search\"")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"Casablanca\"")))
                .andRespond(withSuccess("{\"data\":{\"id\":\"run-1\",\"defaultDatasetId\":\"set-1\"}}",
                        MediaType.APPLICATION_JSON));

        var start = client(builder).start("Java", "Casablanca", null, 10);

        assertEquals("run-1", start.runId());
        assertEquals("set-1", start.datasetId());
        server.verify();
    }

    @Test
    void requestsEnoughSearchPagesForALargeExtraction() {
        RestClient.Builder builder = builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.apify.com/v2/acts/harvestapi~linkedin-profile-search/runs"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"takePages\":12")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"maxItems\":300")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString(
                        "\"profileScraperMode\":\"Full + email search\"")))
                .andRespond(withSuccess("{\"data\":{\"id\":\"run-2\",\"defaultDatasetId\":\"set-2\"}}",
                        MediaType.APPLICATION_JSON));

        client(builder).start("Data engineer", "Rabat, Morocco", null, 300);

        server.verify();
    }

    @Test
    void computesPagesAndCostFromTheProfileTarget() {
        assertEquals(1, ApifyLinkedInClient.pagesFor(1));
        assertEquals(12, ApifyLinkedInClient.pagesFor(300));
        assertEquals(14, ApifyLinkedInClient.pagesFor(350));
        assertEquals(4.2, ApifyLinkedInClient.estimatedCostUsd(300), 0.0001);
        assertEquals(4.9, ApifyLinkedInClient.estimatedCostUsd(350), 0.0001);
    }

    @Test
    void refusesWhenTheAccountCannotPayForTheRun() {
        RestClient.Builder builder = builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.apify.com/v2/users/me"))
                .andRespond(withSuccess("{\"data\":{\"plan\":{\"monthlyUsageCreditsUsd\":5}}}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api.apify.com/v2/users/me/usage/monthly"))
                .andRespond(withSuccess("{\"data\":{\"totalUsageCreditsUsdAfterVolumeDiscount\":4.95}}",
                        MediaType.APPLICATION_JSON));
        var client = client(builder);

        EnrichmentException error = assertThrows(EnrichmentException.class, () -> client.ensureCredit(300));

        assertTrue(error.getMessage().contains("Crédit insuffisant"));
        assertTrue(error.getMessage().contains("APIFY_TOKEN"));
        server.verify();
    }

    @Test
    void acceptsWhenTheAccountCanPayForTheRun() {
        RestClient.Builder builder = builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.apify.com/v2/users/me"))
                .andRespond(withSuccess("{\"data\":{\"plan\":{\"monthlyUsageCreditsUsd\":5}}}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api.apify.com/v2/users/me/usage/monthly"))
                .andRespond(withSuccess("{\"data\":{\"totalUsageCreditsUsdAfterVolumeDiscount\":0.6}}",
                        MediaType.APPLICATION_JSON));

        client(builder).ensureCredit(300);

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

    @Test
    void fetchesExistingRunDatasetWithoutStartingANewScrape() {
        RestClient.Builder builder = builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.apify.com/v2/actor-runs/run_saved_42"))
                .andRespond(withSuccess("{\"data\":{\"status\":\"SUCCEEDED\",\"defaultDatasetId\":\"set-42\"}}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api.apify.com/v2/actor-runs/run_saved_42"))
                .andRespond(withSuccess("{\"data\":{\"status\":\"SUCCEEDED\",\"usageTotalUsd\":0.42}}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api.apify.com/v2/datasets/set-42/items?format=json&clean=true"))
                .andRespond(withSuccess("[{\"id\":\"urn:li:fsd_profile:42\"}]", MediaType.APPLICATION_JSON));

        var result = client(builder).fetchRunDataset("run_saved_42");

        assertEquals(1, result.items().size());
        assertEquals(0.42, result.costUsd(), 0.0001);
        server.verify();
    }

    @Test
    void rejectsInvalidApifyRunIdForReplay() {
        var client = client(builder());
        assertThrows(IllegalArgumentException.class, () -> client.fetchRunDataset("../etc/passwd"));
        assertThrows(IllegalArgumentException.class, () -> client.fetchRunDataset(" "));
    }
}
