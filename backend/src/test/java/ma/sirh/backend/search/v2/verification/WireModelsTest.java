package ma.sirh.backend.search.v2.verification;

import static org.assertj.core.api.Assertions.*;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class WireModelsTest {
    static ObjectNode valid() { return Fx.MAPPER.valueToTree(Fx.matched(Fx.request(1, false), 0, false)); }

    static void validate(ObjectNode node) throws Exception {
        Fx.MAPPER.treeToValue(node, VerificationV2WireModels.VerifyResponse.class)
                .validateAgainstRequest(1, Fx.DAY, Fx.plan());
    }

    @Test void reponseValide() {
        assertThatCode(() -> validate(valid())).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {
        "/schema_version|'x'", "/candidate_id|2", "/as_of|'2020-01-01'", "/operational_status|'x'",
        "/operational_status|'technical_error'", "/final_status|null", "/final_status|'incomplete'",
        "/paid_model_attempts|3", "/correction_attempts|2", "/atom_results|[]", "/atom_results/0/atom_id|'zz'",
        "/atom_results/0/decision_method|'x'", "/atom_results/0/verdict|'x'", "/atom_results/0/evidence|[]",
        "/atom_results/0/evidence/0/quote|''", "/shared_activity_results|[]",
        "/shared_activity_results/0/constraint_id|'zz'", "/required_group_results|[]",
        "/required_group_results/0/group_id|'zz'", "/required_group_results/0/preference|true",
        "/required_group_results/0/verdict|'x'", "/total_required_groups|5", "/satisfied_required_groups|0"
    })
    void reponseInvalide(String pointer, String value) throws Exception {
        var node = valid();
        int slash = pointer.lastIndexOf('/');
        var parent = node.at(pointer.substring(0, slash));
        var replacement = Fx.MAPPER.readTree(value.replace('\'', '"'));
        if (parent instanceof ArrayNode array) array.set(0, replacement);
        else ((ObjectNode) parent).set(pointer.substring(slash + 1), replacement);
        assertThatIllegalArgumentException().isThrownBy(() -> validate(node));
    }

    @Test void statutsDerivesDesGroupes() {
        var base = Fx.plan();
        var deux = new ma.sirh.backend.search.v2.planning.SearchPlanV2(base.schemaVersion(), "m", "1", "1", "fr",
                "java", "ready", null, List.of(base.requiredGroups().getFirst(),
                new ma.sirh.backend.search.v2.planning.SearchPlanV2.CriterionGroup("g2",
                        base.requiredGroups().getFirst().anyOf())),
                List.of(), base.atoms(), List.of(), List.of());
        Object[][] cases = {
            {"satisfied", true, "satisfied", true, "matched"}, {"satisfied", true, "uncertain", true, "needs_review"},
            {"satisfied", true, "not_established", true, "partial_match"},
            {"not_established", true, "not_established", true, "not_matched"},
            {"satisfied", true, "not_established", false, "partial_match"}, {null, false, null, false, "incomplete"}};
        for (Object[] c : cases) {
            var groups = List.of(
                    new VerificationV2WireModels.GroupResult("g1", false, (String) c[0], (boolean) c[1], true, List.of()),
                    new VerificationV2WireModels.GroupResult("g2", false, (String) c[2], (boolean) c[3], true, List.of()));
            int sat = (int) groups.stream().filter(g -> "satisfied".equals(g.verdict())).count();
            var atoms = base.atoms().stream().map(a -> new VerificationV2WireModels.AtomResult(a.id(), a.kind(), null,
                    "deterministic", "ok", "x", null, null, null)).toList();
            var response = new VerificationV2WireModels.VerifyResponse("verification.v2", "v", null, 1, Fx.DAY,
                    "completed", (String) c[4], true, false, List.of(), sat, 2, 0, 0, 0, atoms, List.of(), groups,
                    List.of(), false, List.of(), 0, 0, false, null, null, null, null, 0);
            assertThatCode(() -> response.validateAgainstRequest(1, Fx.DAY, deux)).doesNotThrowAnyException();
        }
    }

    @Test void parametresDeVerification() {
        var d = VerificationV2Request.defaults();
        assertThat(d.withBudget(1, 1, 1, false).maxConcurrency()).isEqualTo(1);
        assertThat(d.withMaxEvidenceChars(600).maxEvidenceChars()).isEqualTo(600);
        assertThat(d.withPage(1, 5).size()).isEqualTo(5);
        assertThat(d.withAccessAndFreshness(java.util.Set.of(1L), null).expectedFingerprints()).isEmpty();
        long[][] invalid = {{0, 1, 1, 500, 1000, 0, 1}, {101, 1, 1, 500, 1000, 0, 1}, {1, -1, 1, 500, 1000, 0, 1},
            {1, 101, 1, 500, 1000, 0, 1}, {1, 1, 0, 500, 1000, 0, 1}, {1, 1, 9, 500, 1000, 0, 1},
            {1, 1, 1, 1, 1000, 0, 1}, {1, 1, 1, 40001, 1000, 0, 1}, {1, 1, 1, 500, 1, 0, 1},
            {1, 1, 1, 500, 180001, 0, 1}, {1, 1, 1, 500, 1000, -1, 1}, {1, 1, 1, 500, 1000, 0, 0},
            {1, 1, 1, 500, 1000, 0, 101}};
        for (long[] v : invalid) {
            assertThatIllegalArgumentException().isThrownBy(() -> new VerificationV2Request((int) v[0], (int) v[1],
                    (int) v[2], true, (int) v[3], v[4], (int) v[5], (int) v[6], null, null));
        }
    }
}
