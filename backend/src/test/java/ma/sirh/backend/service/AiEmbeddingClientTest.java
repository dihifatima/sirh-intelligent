package ma.sirh.backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.util.List;
import ma.sirh.backend.config.EnrichmentException;
import org.junit.jupiter.api.Test;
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
