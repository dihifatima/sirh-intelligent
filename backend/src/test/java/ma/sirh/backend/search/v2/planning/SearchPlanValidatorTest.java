package ma.sirh.backend.search.v2.planning;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;
import ma.sirh.backend.search.SemanticSearchException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.web.client.RestClient;

class SearchPlanValidatorTest {
    SearchPlanV2Client client = new SearchPlanV2Client(mock(RestClient.class), PlanFixtures.MAPPER);

    @Test void planPretValide() {
        assertThat(client.decodeAndValidate(PlanFixtures.ready().toString(), "java").atoms()).hasSize(8);
    }

    @Test void planAClarifier() {
        var plan = PlanFixtures.ready();
        plan.put("status", "needs_clarification");
        plan.set("clarification", PlanFixtures.json("{'reason_code':'ambiguous_query','question':'?','options':[]}"));
        for (String list : new String[] {"required_groups", "preference_groups", "atoms",
                "shared_activity_constraints", "semantic_hints"}) {
            plan.putArray(list);
        }
        assertThat(client.decodeAndValidate(plan.toString(), null).status()).isEqualTo("needs_clarification");
        ((com.fasterxml.jackson.databind.node.ObjectNode) plan.get("clarification")).put("reason_code", "x");
        assertThatThrownBy(() -> client.decodeAndValidate(plan.toString(), null))
                .isInstanceOf(SemanticSearchException.class);
        var avecCriteres = PlanFixtures.ready();
        avecCriteres.put("status", "needs_clarification");
        avecCriteres.set("clarification",
                PlanFixtures.json("{'reason_code':'ambiguous_query','question':'?'}"));
        assertThatThrownBy(() -> client.decodeAndValidate(avecCriteres.toString(), null))
                .isInstanceOf(SemanticSearchException.class);
    }

    @Test void requeteDifferente() {
        assertThatThrownBy(() -> client.decodeAndValidate(PlanFixtures.ready().toString(), "php"))
                .isInstanceOf(SemanticSearchException.class);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {
        "/schema_version|'v1'", "/planner_model|''", "/query_language|'ar'", "/original_query|''",
        "/status|'x'", "/atoms|null", "/clarification|{'question':'?'}", "/required_groups|[]",
        "/atoms|[]", "/unknown|1",
        "/atoms/0/id|'x'", "/atoms/1/id|'r1'", "/atoms/0/polarity|'x'", "/atoms/0/evidence_policy|'x'",
        "/atoms/0/retrieval_mode|'x'", "/atoms/0/v9_target|'x'", "/atoms/0/kind|'skill'",
        "/atoms/0/condition|null", "/atoms/0/source_spans|[]",
        "/atoms/0/source_spans/0|{'text':'java'}",
        "/atoms/0/source_spans/0/end|9", "/atoms/0/source_spans/0/text|'php'",
        "/atoms/0/condition/city_key|null",
        "/atoms/1/condition/normalized_text|''", "/atoms/1/condition/match_mode|'x'",
        "/atoms/1/condition/allowed_role_signals|['a']",
        "/atoms/2/condition/allowed_contexts|[]",
        "/atoms/3/condition/comparison|'bogus'", "/atoms/3/condition/months|-1",
        "/atoms/3/condition/allowed_relationships|['x']", "/atoms/3/condition/allowed_project_categories|['x']",
        "/atoms/4/condition/display_name|''", "/atoms/4/condition/cefr_level|'Z'",
        "/atoms/5/condition/no_automatic_equivalence|false",
        "/atoms/6/condition/requires_explicit_credential|false",
        "/atoms/7/condition/capability_text|''",
        "/required_groups/0/id|'z'", "/required_groups/0/any_of|[]", "/required_groups/0/any_of/0/all_of|[]",
        "/required_groups/0/any_of/0/all_of|['r9']", "/required_groups/0/any_of/0/all_of|['r1','r1']",
        "/required_groups/0/any_of/0/all_of|['r1']", "/preference_groups/0/id|'g1'",
        "/shared_activity_constraints/0/id|'x'", "/shared_activity_constraints/0/atom_ids|['r1']",
        "/shared_activity_constraints/0/atom_ids|['r1','r99']",
        "/shared_activity_constraints/0/allowed_activity_kinds|[]",
        "/semantic_hints/0/id|'x'", "/semantic_hints/0/group_id|'g9'", "/semantic_hints/0/branch_index|3",
        "/semantic_hints/0/atom_ids|[]", "/semantic_hints/0/atom_ids|['r99']"
    })
    void planInvalide(String pointer, String value) {
        String raw = PlanFixtures.mutate(pointer, value).toString();
        assertThatThrownBy(() -> client.decodeAndValidate(raw, null)).isInstanceOf(SemanticSearchException.class);
    }

    @Test void reponsesVides() {
        for (String raw : new String[] {null, " ", "null", "{"}) {
            assertThatThrownBy(() -> client.decodeAndValidate(raw, null)).isInstanceOf(SemanticSearchException.class);
        }
    }
}
