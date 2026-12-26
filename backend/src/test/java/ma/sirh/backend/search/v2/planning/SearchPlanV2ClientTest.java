package ma.sirh.backend.search.v2.planning;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import ma.sirh.backend.search.SearchV2Request;
import ma.sirh.backend.search.SemanticSearchException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class SearchPlanV2ClientTest {
    private final ObjectMapper mapper = new ObjectMapper();

    private String readFixture(String name) throws IOException {
        String resource = "/fixtures/search_v2/" + name;
        try (InputStream stream = getClass().getResourceAsStream(resource)) {
            assertNotNull(stream, "Missing fixture: " + resource);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void deserializesAndValidatesAllFivePythonGoldenFixturesOverMockHttp() throws Exception {
        List<String> fixtures = List.of(
                "plan_q01_opening_ready.json",
                "plan_q05_boolean_branches_ready.json",
                "plan_q38_shared_activity_ready.json",
                "plan_q31_ambiguous_duration_clarify.json",
                "plan_q32_from_marrakech_clarify.json");

        for (String name : fixtures) {
            String json = readFixture(name);
            String query = mapper.readTree(json).path("original_query").asText();

            RestClient.Builder builder = RestClient.builder().baseUrl("http://ai.test");
            MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
            server.expect(requestTo("http://ai.test/prepare-search-v2"))
                    .andExpect(method(HttpMethod.POST))
                    .andExpect(content().json(mapper.writeValueAsString(java.util.Map.of("query", query))))
                    .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));

            var client = new SearchPlanV2Client(builder.build(), mapper);
            SearchPlanV2 plan = client.prepareSearchV2(query);
            assertEquals("search_plan.v2", plan.schemaVersion(), name);
            assertEquals("deepseek/deepseek-v4.1-flash-1214", plan.plannerModel(), name);
            assertEquals(query, plan.originalQuery(), name);
            server.verify();

            if ("plan_q01_opening_ready.json".equals(name)) {
                assertEquals("ready", plan.status());
                assertNull(plan.clarification());
                assertEquals(4, plan.requiredGroups().size());
                assertEquals(2, plan.requiredGroups().get(2).anyOf().size());
                assertEquals(1, plan.preferenceGroups().size());
                assertEquals(6, plan.atoms().size());
                var r2 = (SearchPlanV2.ResidenceCondition) plan.atoms().get(1).condition();
                assertEquals("marrakech", r2.cityKey());
                var r3 = (SearchPlanV2.ExperienceDurationCondition) plan.atoms().get(2).condition();
                var r4 = (SearchPlanV2.ExperienceDurationCondition) plan.atoms().get(3).condition();
                assertEquals("java", r3.subjectSkillKey());
                assertEquals(24, r3.months());
                assertEquals("raw:kotlin", r4.subjectSkillKey());
                assertEquals(24, r4.months());
                var r5 = (SearchPlanV2.LanguageCondition) plan.atoms().get(4).condition();
                assertEquals("fr", r5.languageCode());
                assertEquals(List.of("B2", "C1", "C2"), r5.orderedAllowedCefr());
            } else if ("plan_q38_shared_activity_ready.json".equals(name)) {
                assertEquals(1, plan.sharedActivityConstraints().size());
                assertEquals(List.of("r1", "r2"), plan.sharedActivityConstraints().get(0).atomIds());
                assertEquals(List.of("project"), plan.sharedActivityConstraints().get(0).allowedActivityKinds());
            } else if (name.endsWith("_clarify.json")) {
                assertEquals("needs_clarification", plan.status());
                assertNotNull(plan.clarification());
                assertTrue(plan.requiredGroups().isEmpty());
                assertTrue(plan.atoms().isEmpty());
                assertTrue(plan.semanticHints().isEmpty());
            }
        }
    }

    @Test
    void rejectsUnsupportedVersionDanglingIdsInvalidStatusUnknownOperatorsAndSqlExtras() throws Exception {
        String validJson = readFixture("plan_q01_opening_ready.json");
        String query = mapper.readTree(validJson).path("original_query").asText();
        var client = new SearchPlanV2Client(RestClient.builder().baseUrl("http://ai.test").build(), mapper);

        // 1. Unsupported schema_version
        ObjectNode badVersion = (ObjectNode) mapper.readTree(validJson);
        badVersion.put("schema_version", "search_plan.v99");
        assertThrows(SemanticSearchException.class,
                () -> client.decodeAndValidate(badVersion.toString(), query));

        // 2. Dangling atom ID in branch
        ObjectNode dangling = (ObjectNode) mapper.readTree(validJson);
        ((com.fasterxml.jackson.databind.node.ArrayNode) dangling.path("required_groups").get(0)
                .path("any_of").get(0).path("all_of")).set(0, mapper.getNodeFactory().textNode("r99"));
        assertThrows(SemanticSearchException.class,
                () -> client.decodeAndValidate(dangling.toString(), query));

        // 3. Invalid status shape (needs_clarification with atoms present)
        ObjectNode badStatusShape = (ObjectNode) mapper.readTree(validJson);
        badStatusShape.put("status", "needs_clarification");
        badStatusShape.putObject("clarification")
                .put("reason_code", "ambiguous_query")
                .put("question", "Which one?")
                .putArray("options");
        assertThrows(SemanticSearchException.class,
                () -> client.decodeAndValidate(badStatusShape.toString(), query));

        // 4. Unknown duration operator
        ObjectNode badOp = (ObjectNode) mapper.readTree(validJson);
        ((ObjectNode) badOp.path("atoms").get(2).path("condition")).put("comparison", "approx");
        assertThrows(SemanticSearchException.class,
                () -> client.decodeAndValidate(badOp.toString(), query));

        // 5. Extra SQL property rejected strictly
        ObjectNode extraSql = (ObjectNode) mapper.readTree(validJson);
        extraSql.put("sql", "SELECT * FROM candidates");
        assertThrows(SemanticSearchException.class,
                () -> client.decodeAndValidate(extraSql.toString(), query));

        // 6. Corrupted non-ASCII Unicode code-point span offset rejected
        ObjectNode badOffset = (ObjectNode) mapper.readTree(validJson);
        ((ObjectNode) badOffset.path("atoms").get(0).path("source_spans").get(0)).put("start", 15);
        assertThrows(SemanticSearchException.class,
                () -> client.decodeAndValidate(badOffset.toString(), query));

        // 7. Mismatched original_query rejected
        assertThrows(SemanticSearchException.class,
                () -> client.decodeAndValidate(validJson, "Different query"));
    }

    @Test
    void mapsProvider502AndServiceUnavailableAndRejectsBlankQueries() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://ai.test/prepare-search-v2"))
                .andRespond(withStatus(HttpStatus.BAD_GATEWAY));

        var client = new SearchPlanV2Client(builder.build(), mapper);
        SemanticSearchException err = assertThrows(SemanticSearchException.class,
                () -> client.prepareSearchV2("Java developer"));
        assertEquals(502, err.status());
        server.verify();

        assertThrows(IllegalArgumentException.class, () -> client.prepareSearchV2("   "));
        assertThrows(IllegalArgumentException.class, () -> client.prepareSearchV2("a".repeat(1501)));
    }

    @Test
    void forwardsClarificationsAndForceReadyAndDeserializesStructuredOptions() throws Exception {
        String clarifyJson = readFixture("plan_q31_ambiguous_duration_clarify.json");
        ObjectNode withStructured = (ObjectNode) mapper.readTree(clarifyJson);
        var arr = ((ObjectNode) withStructured.path("clarification")).putArray("structured_options");
        arr.addObject()
                .put("label", "Expérience salariée uniquement")
                .put("value", "activity_scopes=employment");

        String readyJson = readFixture("plan_q01_opening_ready.json");
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://ai.test/prepare-search-v2"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().json("""
                        {
                          "query": "Je cherche 2 ans de Java",
                          "clarifications": [
                            {
                              "reason_code": "ambiguous_experience_scope",
                              "question": "Salariée ou projets ?",
                              "selected_option": "Expérience salariée uniquement",
                              "option_value": "activity_scopes=employment"
                            }
                          ],
                          "force_ready": true
                        }
                        """))
                .andRespond(withSuccess(readyJson, MediaType.APPLICATION_JSON));

        var client = new SearchPlanV2Client(builder.build(), mapper);
        var decodedClarify = client.decodeAndValidate(withStructured.toString(), null);
        assertEquals(1, decodedClarify.clarification().structuredOptions().size());
        assertEquals("activity_scopes=employment", decodedClarify.clarification().structuredOptions().get(0).value());

        SearchPlanV2 resolved = client.prepareSearchV2(
                "Je cherche 2 ans de Java",
                List.of(new SearchV2Request.ClarificationAnswer(
                        "ambiguous_experience_scope",
                        "Salariée ou projets ?",
                        "Expérience salariée uniquement",
                        "activity_scopes=employment")),
                true);
        assertEquals("ready", resolved.status());
        server.verify();
    }
}
