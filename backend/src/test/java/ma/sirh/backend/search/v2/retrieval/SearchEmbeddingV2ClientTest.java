package ma.sirh.backend.search.v2.retrieval;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.anything;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import ma.sirh.backend.search.SemanticSearchException;
import ma.sirh.backend.shared.EmbeddingContract;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;

class SearchEmbeddingV2ClientTest {
    ObjectMapper mapper = new ObjectMapper();
    List<QueryEmbeddingProvider.HintInput> hints = List.of(new QueryEmbeddingProvider.HintInput("h1", "t"));

    SearchEmbeddingV2Client client(ResponseCreator response) {
        var builder = RestClient.builder().baseUrl("http://ai");
        MockRestServiceServer.bindTo(builder).build().expect(anything()).andRespond(response);
        return new SearchEmbeddingV2Client(builder.build(), mapper);
    }

    ObjectNode body() {
        var body = mapper.createObjectNode();
        body.put("embedding_model", EmbeddingContract.MODEL).put("embedding_dimensions", 4096);
        var item = body.putArray("embeddings").addObject().put("id", "h1");
        var vector = item.putArray("embedding");
        for (int i = 0; i < 4096; i++) vector.add(1);
        return body;
    }

    @Test void succes() {
        var result = client(withSuccess(body().toString(), MediaType.APPLICATION_JSON)).embedHints(hints);
        assertThat(result.vectorsByHintId()).containsKey("h1");
        assertThat(result.providerBatchCount()).isEqualTo(1);
    }

    @Test void entreesInvalides() {
        var client = client(withSuccess());
        var hint = hints.getFirst();
        for (var input : java.util.Arrays.asList(null, List.<QueryEmbeddingProvider.HintInput>of(),
                Collections.nCopies(33, hint), Collections.<QueryEmbeddingProvider.HintInput>singletonList(null),
                List.of(new QueryEmbeddingProvider.HintInput("", "t")),
                List.of(new QueryEmbeddingProvider.HintInput("a", "")), List.of(hint, hint))) {
            assertThatIllegalArgumentException().isThrownBy(() -> client.embedHints(input));
        }
    }

    @Test void erreursHttp() {
        for (ResponseCreator response : new ResponseCreator[] {withStatus(HttpStatus.BAD_GATEWAY), withServerError(),
                withException(new IOException())}) {
            var client = client(response);
            assertThatThrownBy(() -> client.embedHints(hints)).isInstanceOf(SemanticSearchException.class);
        }
    }

    void refuse(Consumer<ObjectNode> change) {
        var body = body();
        change.accept(body);
        var client = new SearchEmbeddingV2Client(null, mapper);
        assertThatThrownBy(() -> client.decodeAndValidate(body, Set.of("h1")))
                .isInstanceOf(SemanticSearchException.class);
    }

    @Test void reponsesInvalides() {
        var client = new SearchEmbeddingV2Client(null, mapper);
        assertThatThrownBy(() -> client.decodeAndValidate(null, Set.of())).isInstanceOf(SemanticSearchException.class);
        assertThatThrownBy(() -> client.decodeAndValidate(mapper.createArrayNode(), Set.of()))
                .isInstanceOf(SemanticSearchException.class);
        refuse(b -> b.put("embedding_model", "x"));
        refuse(b -> b.put("embedding_dimensions", 1));
        refuse(b -> b.putArray("embeddings"));
        refuse(b -> b.putArray("embeddings").add(1));
        refuse(b -> ((ObjectNode) b.at("/embeddings/0")).put("id", "zz"));
        refuse(b -> ((ObjectNode) b.at("/embeddings/0")).putArray("embedding"));
        refuse(b -> ((ArrayNode) b.at("/embeddings/0/embedding")).set(0, b.textNode("x")));
        refuse(b -> {
            var v = (ArrayNode) b.at("/embeddings/0/embedding");
            for (int i = 0; i < v.size(); i++) v.set(i, b.numberNode(0));
        });
    }
}
