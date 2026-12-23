package ma.sirh.backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.util.ArrayList;
import java.util.List;
import ma.sirh.backend.config.EnrichmentException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class AiEmbeddingClientTest {

    @Test
    void returnsOneVectorPerPassage() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://ai.test/embed-passages"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("passage un")))
                .andRespond(withSuccess("{\"embeddings\":[[0.1,0.2],[0.3,0.4]]}", MediaType.APPLICATION_JSON));

        List<List<Double>> vectors = new AiEmbeddingClient(builder.build())
                .embed(List.of("passage un", "passage deux"));

        assertEquals(2, vectors.size());
        assertEquals(0.4, vectors.get(1).get(1), 0.0001);
        server.verify();
    }

    @Test
    void retriesOnHttp429WithBackoffAndRetryAfter() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpHeaders retryHeaders = new HttpHeaders();
        retryHeaders.add(HttpHeaders.RETRY_AFTER, "2");
        server.expect(requestTo("http://ai.test/embed-passages"))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).headers(retryHeaders));
        server.expect(requestTo("http://ai.test/embed-passages"))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        server.expect(requestTo("http://ai.test/embed-passages"))
                .andRespond(withSuccess("{\"embeddings\":[[0.9]]}", MediaType.APPLICATION_JSON));

        List<Long> sleeps = new ArrayList<>();
        var client = new AiEmbeddingClient(builder.build(), 4, 500L, sleeps::add);

        List<List<Double>> vectors = client.embed(List.of("passage"));

        assertEquals(1, vectors.size());
        assertEquals(List.of(2000L, 1000L), sleeps);
        server.verify();
    }

    @Test
    void failsWithQuotaMessageAfterExhausting429Retries() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://ai.test/embed-passages"))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        server.expect(requestTo("http://ai.test/embed-passages"))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        var client = new AiEmbeddingClient(builder.build(), 2, 10L, delay -> {});

        EnrichmentException error = assertThrows(EnrichmentException.class, () -> client.embed(List.of("a")));
        assertTrue(error.getMessage().contains("429"));
        server.verify();
    }

    @Test
    void splitsBatchesExceeding100Passages() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        String batch100 = "{\"embeddings\":[" + "[0.1],".repeat(99) + "[0.1]]}";
        String batch5 = "{\"embeddings\":[[0.2],[0.2],[0.2],[0.2],[0.2]]}";
        server.expect(requestTo("http://ai.test/embed-passages"))
                .andRespond(withSuccess(batch100, MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://ai.test/embed-passages"))
                .andRespond(withSuccess(batch5, MediaType.APPLICATION_JSON));

        List<String> texts = new ArrayList<>();
        for (int i = 0; i < 105; i++) texts.add("passage-" + i);
        var vectors = new AiEmbeddingClient(builder.build()).embed(texts);

        assertEquals(105, vectors.size());
        assertEquals(0.2, vectors.get(104).get(0), 0.0001);
        server.verify();
    }

    @Test
    void rejectsAMismatchedVectorCount() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://ai.test/embed-passages"))
                .andRespond(withSuccess("{\"embeddings\":[[0.1]]}", MediaType.APPLICATION_JSON));
        var client = new AiEmbeddingClient(builder.build());

        assertThrows(EnrichmentException.class, () -> client.embed(List.of("a", "b")));
    }

    @Test
    void reportsAnUnavailableService() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://ai.test/embed-passages")).andRespond(withServerError());
        var client = new AiEmbeddingClient(builder.build());

        assertThrows(EnrichmentException.class, () -> client.embed(List.of("a")));
    }

    @Test
    void ignoresAnEmptyBatch() {
        var client = new AiEmbeddingClient(RestClient.builder().baseUrl("http://ai.test").build());
        assertEquals(0, client.embed(List.of()).size());
    }
}
