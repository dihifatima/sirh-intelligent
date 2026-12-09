package ma.sirh.backend.service;

import static ma.sirh.backend.service.CandidateImportService.DIMENSIONS;
import static ma.sirh.backend.service.CandidateImportService.EMBEDDING_MODEL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.io.IOException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import ma.sirh.backend.dto.VerifiedSearchRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

@SuppressWarnings({"unchecked", "rawtypes"})
class VerifiedSearchServiceTest {

    private static final String PROFILE = "{\"identity_block_ids\":[1,\"x\"]}";
    private static final String BLOCKS =
            "[{\"id\":1,\"text\":\"Salma\",\"pages\":[1]},{\"id\":2,\"text\":\"Java\",\"pages\":[1]}]";

    private final ObjectMapper mapper = new ObjectMapper();
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private MockRestServiceServer server;
    private VerifiedSearchService service;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://search");
        server = MockRestServiceServer.bindTo(builder).build();
        service = new VerifiedSearchService(jdbc, builder.build(), mapper);
    }

    // ---------- helpers ----------

    private ArrayNode vector(int size) {
        ArrayNode array = mapper.createArrayNode();
        for (int i = 0; i < size; i++) array.add(0.5);
        return array;
    }

    /** Exigences : m1 et m2 obligatoires, p1 préférence. */
    private ObjectNode prepared() {
        ObjectNode body = mapper.createObjectNode();
        ArrayNode requirements = body.putArray("requirements");
        requirements.addObject().put("id", "m1").put("importance", "mandatory");
        requirements.addObject().put("id", "m2").put("importance", "mandatory");
        requirements.addObject().put("id", "p1").put("importance", "preference");
        body.put("embedding_model", EMBEDDING_MODEL);
        body.put("embedding_dimensions", DIMENSIONS);
        body.set("query_embedding", vector(DIMENSIONS));
        return body;
    }

    private void expectPrepare(ObjectNode body) {
        server.expect(requestTo("http://search/prepare-search")).andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(body.toString(), MediaType.APPLICATION_JSON));
    }

    private void expectVerifyJson(String json) {
        server.expect(requestTo("http://search/verify-candidate"))
                .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
    }

    private void expectVerify(String m1, String m2, String p1) {
        ObjectNode body = mapper.createObjectNode();
        ArrayNode assessments = body.putArray("assessments");
        assessments.addObject().put("requirement_id", "m1").put("status", m1);
        assessments.addObject().put("requirement_id", "m2").put("status", m2);
        assessments.addObject().put("requirement_id", "p1").put("status", p1);
        expectVerifyJson(body.toString());
    }

    private ResultSet row(long id, String name, String city, double similarity, String profile) throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getLong("id")).thenReturn(id);
        when(rs.getString("full_name")).thenReturn(name);
        when(rs.getString("city")).thenReturn(city);
        when(rs.getString("profile")).thenReturn(profile);
        when(rs.getString("blocks")).thenReturn(BLOCKS);
        when(rs.getDouble("similarity")).thenReturn(similarity);
        return rs;
    }

    private void stubRows(ResultSet... rows) {
        when(jdbc.query(anyString(), any(RowMapper.class), any(), any())).thenAnswer(invocation -> {
            RowMapper<?> mapper = invocation.getArgument(1);
            List<Object> result = new ArrayList<>();
            for (int i = 0; i < rows.length; i++) result.add(mapper.mapRow(rows[i], i));
            return result;
        });
    }

    private void stubFiveCandidates() throws SQLException {
        stubRows(row(1, "Salma El Amrani", "Marrakech", 0.9, PROFILE),
                row(2, "Youssef Benjelloun", "Rabat", 0.8, PROFILE),
                row(3, "Omar Tazi", "Fès", 0.7, PROFILE),
                row(4, "Khadija Idrissi", "Tanger", 0.6, PROFILE),
                row(5, "Rachid Alaoui", "Agadir", 0.5, PROFILE));
        expectPrepare(prepared());
        expectVerify("satisfied", "satisfied", "not_established");       // 1 : matched, 0 préférence
        expectVerify("satisfied", "satisfied", "satisfied");             // 2 : matched, 1 préférence
        expectVerify("satisfied", "not_established", "satisfied");       // 3 : partial_match
        expectVerify("uncertain", "uncertain", "uncertain");             // 4 : needs_review
        expectVerify("not_established", "uncertain", "not_established"); // 5 : not_matched
    }

    private void assertPrepareFails(Consumer<ObjectNode> change, int status, String message) {
        server.reset();
        ObjectNode body = prepared();
        change.accept(body);
        expectPrepare(body);
        assertThatThrownBy(() -> service.search(new VerifiedSearchRequest("java", null, null)))
                .isInstanceOfSatisfying(SemanticSearchException.class, e -> {
                    assertThat(e.status()).isEqualTo(status);
                    assertThat(e).hasMessage(message);
                });
    }


    @Test
    void search_rejectsInvalidRequests() {
        assertThatThrownBy(() -> service.search(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.search(new VerifiedSearchRequest(null, null, null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.search(new VerifiedSearchRequest("  ", null, null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.search(new VerifiedSearchRequest("x".repeat(1501), null, null)))
                .hasMessage("Question requise (1 à 1500 caractères)");
        assertThatThrownBy(() -> service.search(new VerifiedSearchRequest("java", -1, 20)))
                .hasMessage("Pagination invalide");
        assertThatThrownBy(() -> service.search(new VerifiedSearchRequest("java", 0, 0)))
                .hasMessage("Pagination invalide");
        assertThatThrownBy(() -> service.search(new VerifiedSearchRequest("java", 0, 101)))
                .hasMessage("Pagination invalide");
    }


    @Test
    void search_needsClarification() {
        ObjectNode body = mapper.createObjectNode();
        body.putArray("requirements");
        body.put("needs_clarification", true);
        body.put("clarification", "Précisez le poste");
        server.expect(requestTo("http://search/prepare-search"))
                .andExpect(jsonPath("$.query").value("java"))
                .andRespond(withSuccess(body.toString(), MediaType.APPLICATION_JSON));

        ObjectNode response = service.search(new VerifiedSearchRequest("  java  ", null, null));

        assertThat(response.get("searchStatus").asText()).isEqualTo("needs_clarification");
        assertThat(response.get("clarification").asText()).isEqualTo("Précisez le poste");
        assertThat(response.get("noMatch").isNull()).isTrue();
        assertThat(response.get("totalElements").asInt()).isZero();
        assertThat(response.get("content")).isEmpty();
        assertThat(response.get("excludedCandidates")).isEmpty();
        verifyNoInteractions(jdbc);
    }

    @Test
    void search_rejectsInvalidPreparation() {
        assertPrepareFails(b -> b.put("requirements", "x"), 502, "Exigences IA invalides");
        assertPrepareFails(b -> b.put("embedding_model", "autre"), 502, "Modèle d'embedding IA incompatible");
        assertPrepareFails(b -> b.put("embedding_dimensions", 3), 502, "Modèle d'embedding IA incompatible");
        assertPrepareFails(b -> b.set("query_embedding", vector(3)), 502, "Vecteur de recherche invalide");
        assertPrepareFails(b -> ((ArrayNode) b.get("query_embedding")).set(0, TextNode.valueOf("x")),
                502, "Vecteur de recherche invalide");
    }

    @Test
    void search_rejectsInvalidRequirements() {
        assertPrepareFails(b -> ((ObjectNode) b.get("requirements").get(0)).put("id", " "),
                502, "Identifiants d'exigences IA invalides");
        assertPrepareFails(b -> ((ObjectNode) b.get("requirements").get(1)).put("id", "m1"),
                502, "Identifiants d'exigences IA invalides");
        assertPrepareFails(b -> ((ObjectNode) b.get("requirements").get(0)).put("importance", "optional"),
                502, "Importance d'exigence IA invalide");
        assertPrepareFails(b -> {
            ArrayNode only = b.putArray("requirements");
            only.addObject().put("id", "p1").put("importance", "preference");
        }, 502, "Aucune exigence obligatoire");
    }

    @Test
    void search_prepareBadGateway_isReported() {
        server.expect(requestTo("http://search/prepare-search")).andRespond(withStatus(HttpStatus.BAD_GATEWAY));

        assertThatThrownBy(() -> service.search(new VerifiedSearchRequest("java", null, null)))
                .isInstanceOfSatisfying(SemanticSearchException.class, e -> {
                    assertThat(e.status()).isEqualTo(502);
                    assertThat(e).hasMessage("La préparation IA de la recherche a échoué");
                });
    }

    @Test
    void search_otherHttpError_isUnavailable() {
        server.expect(requestTo("http://search/prepare-search")).andRespond(withBadRequest());

        assertThatThrownBy(() -> service.search(new VerifiedSearchRequest("java", null, null)))
                .isInstanceOfSatisfying(SemanticSearchException.class, e -> {
                    assertThat(e.status()).isEqualTo(503);
                    assertThat(e).hasMessage("Service d'analyse CV indisponible");
                });
    }

    @Test
    void search_ioError_isUnavailable() {
        server.expect(requestTo("http://search/prepare-search")).andRespond(request -> {
            throw new IOException("down");
        });

        assertThatThrownBy(() -> service.search(new VerifiedSearchRequest("java", null, null)))
                .isInstanceOfSatisfying(SemanticSearchException.class, e -> assertThat(e.status()).isEqualTo(503));
    }

    @Test
    void search_nonObjectResponse_isInvalid() {
        server.expect(requestTo("http://search/prepare-search"))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> service.search(new VerifiedSearchRequest("java", null, null)))
                .isInstanceOfSatisfying(SemanticSearchException.class, e -> {
                    assertThat(e.status()).isEqualTo(502);
                    assertThat(e).hasMessage("Réponse IA invalide");
                });
    }

    @Test
    void search_verifyBadGateway_isReported() throws Exception {
        stubRows(row(1, "Salma El Amrani", "Marrakech", 0.9, PROFILE));
        expectPrepare(prepared());
        server.expect(requestTo("http://search/verify-candidate")).andRespond(withStatus(HttpStatus.BAD_GATEWAY));

        assertThatThrownBy(() -> service.search(new VerifiedSearchRequest("java", null, null)))
                .isInstanceOfSatisfying(SemanticSearchException.class, e -> {
                    assertThat(e.status()).isEqualTo(502);
                    assertThat(e).hasMessage("La vérification IA du candidat a échoué");
                });
    }

    @Test
    void search_invalidStoredProfile_isReported() throws Exception {
        stubRows(row(1, "Salma El Amrani", "Marrakech", 0.9, "not-json"));
        expectPrepare(prepared());

        assertThatThrownBy(() -> service.search(new VerifiedSearchRequest("java", null, null)))
                .isInstanceOfSatisfying(SemanticSearchException.class, e -> {
                    assertThat(e.status()).isEqualTo(502);
                    assertThat(e).hasMessage("Profil CV enregistré invalide");
                });
    }

    @Test
    void search_rejectsInvalidVerdicts() throws Exception {
        String incomplete = "{\"assessments\":[{\"requirement_id\":\"m1\",\"status\":\"satisfied\"}]}";
        String unknownId = "{\"assessments\":[{\"requirement_id\":\"m1\",\"status\":\"satisfied\"},"
                + "{\"requirement_id\":\"m2\",\"status\":\"satisfied\"},{\"requirement_id\":\"zz\",\"status\":\"satisfied\"}]}";
        String badStatus = "{\"assessments\":[{\"requirement_id\":\"m1\",\"status\":\"maybe\"},"
                + "{\"requirement_id\":\"m2\",\"status\":\"satisfied\"},{\"requirement_id\":\"p1\",\"status\":\"satisfied\"}]}";
        String duplicate = "{\"assessments\":[{\"requirement_id\":\"m1\",\"status\":\"satisfied\"},"
                + "{\"requirement_id\":\"m1\",\"status\":\"satisfied\"},{\"requirement_id\":\"p1\",\"status\":\"satisfied\"}]}";

        String[][] cases = {
                {"{\"assessments\":\"x\"}", "Vérification IA incomplète"},
                {incomplete, "Vérification IA incomplète"},
                {unknownId, "Verdict IA invalide"},
                {badStatus, "Verdict IA invalide"},
                {duplicate, "Verdict IA invalide"}};

        for (String[] testCase : cases) {
            setUp();
            stubRows(row(1, "Salma El Amrani", "Marrakech", 0.9, PROFILE));
            expectPrepare(prepared());
            expectVerifyJson(testCase[0]);

            assertThatThrownBy(() -> service.search(new VerifiedSearchRequest("java", null, null)))
                    .isInstanceOfSatisfying(SemanticSearchException.class, e -> {
                        assertThat(e.status()).isEqualTo(502);
                        assertThat(e).hasMessage(testCase[1]);
                    });
        }
    }


    @Test
    void search_ranksMatchedCandidates_andListsExcluded() throws Exception {
        stubFiveCandidates();

        ObjectNode response = service.search(new VerifiedSearchRequest("développeur java", null, null));

        assertThat(response.get("searchStatus").asText()).isEqualTo("matches_found");
        assertThat(response.get("noMatch").asBoolean()).isFalse();
        assertThat(response.get("asOf").asText()).isEqualTo(LocalDate.now().toString());
        assertThat(response.get("query").asText()).isEqualTo("développeur java");
        assertThat(response.get("requirements")).hasSize(3);
        assertThat(response.get("page").asInt()).isZero();
        assertThat(response.get("size").asInt()).isEqualTo(20);
        assertThat(response.get("totalElements").asInt()).isEqualTo(2);
        assertThat(response.get("totalPages").asInt()).isEqualTo(1);

        ArrayNode content = (ArrayNode) response.get("content");
        assertThat(content).hasSize(2);
        assertThat(content.get(0).get("id").asLong()).isEqualTo(2L);       // 1 préférence satisfaite
        assertThat(content.get(0).get("name").asText()).isEqualTo("Youssef Benjelloun");
        assertThat(content.get(0).get("city").asText()).isEqualTo("Rabat");
        assertThat(content.get(0).get("semanticSimilarity").asDouble()).isEqualTo(0.8);
        assertThat(content.get(0).get("finalStatus").asText()).isEqualTo("matched");
        assertThat(content.get(1).get("id").asLong()).isEqualTo(1L);

        ArrayNode excluded = (ArrayNode) response.get("excludedCandidates");
        assertThat(excluded).hasSize(3);
        assertThat(excluded.get(0).get("finalStatus").asText()).isEqualTo("partial_match");
        assertThat(excluded.get(1).get("finalStatus").asText()).isEqualTo("needs_review");
        assertThat(excluded.get(2).get("finalStatus").asText()).isEqualTo("not_matched");
        server.verify();
    }

    @Test
    void search_paginatesMatchedCandidates() throws Exception {
        stubFiveCandidates();

        ObjectNode response = service.search(new VerifiedSearchRequest("java", 1, 1));

        assertThat(response.get("totalElements").asInt()).isEqualTo(2);
        assertThat(response.get("totalPages").asInt()).isEqualTo(2);
        assertThat(response.get("content")).hasSize(1);
        assertThat(response.get("content").get(0).get("id").asLong()).isEqualTo(1L);
    }

    @Test
    void search_pageBeyondResults_isEmpty() throws Exception {
        stubFiveCandidates();

        ObjectNode response = service.search(new VerifiedSearchRequest("java", 5, 10));

        assertThat(response.get("content")).isEmpty();
        assertThat(response.get("searchStatus").asText()).isEqualTo("matches_found");
    }

    @Test
    void search_withoutVerifiedMatch() throws Exception {
        stubRows(row(1, "Salma El Amrani", "Marrakech", 0.9, PROFILE));
        expectPrepare(prepared());
        expectVerify("not_established", "not_established", "not_established");

        ObjectNode response = service.search(new VerifiedSearchRequest("java", null, null));

        assertThat(response.get("searchStatus").asText()).isEqualTo("no_verified_match");
        assertThat(response.get("noMatch").asBoolean()).isTrue();
        assertThat(response.get("totalElements").asInt()).isZero();
        assertThat(response.get("totalPages").asInt()).isZero();
        assertThat(response.get("content")).isEmpty();
        assertThat(response.get("excludedCandidates")).hasSize(1);
        assertThat(response.get("clarification").isNull()).isTrue();
    }
}