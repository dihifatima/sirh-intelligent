package ma.sirh.backend.search.v2.retrieval;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.function.Consumer;
import ma.sirh.backend.search.v2.planning.PlanFixtures;
import ma.sirh.backend.search.v2.planning.SearchPlanV2;

final class Plans {
    static SearchPlanV2 of(ObjectNode node) {
        try {
            return PlanFixtures.MAPPER.treeToValue(node, SearchPlanV2.class);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static SearchPlanV2 ready() { return of(PlanFixtures.ready()); }

    static SearchPlanV2 with(Consumer<ObjectNode> change) {
        var node = PlanFixtures.ready();
        change.accept(node);
        return of(node);
    }

    static ObjectNode condition(ObjectNode plan, int atom) {
        return (ObjectNode) plan.at("/atoms/" + atom + "/condition");
    }

    static SearchPlanV2 semanticOnly() {
        return with(p -> {
            var atom = (ObjectNode) p.at("/atoms/7").deepCopy();
            atom.put("id", "r1");
            p.putArray("atoms").add(atom);
            ((ObjectNode) p.at("/required_groups/0/any_of/0")).putArray("all_of").add("r1");
            p.putArray("shared_activity_constraints");
        });
    }

    static SearchPlanV2 clarification() {
        return with(p -> {
            p.put("status", "needs_clarification");
            p.set("clarification", PlanFixtures.json("{'reason_code':'ambiguous_query','question':'?'}"));
            for (String list : new String[] {"required_groups", "preference_groups", "atoms",
                    "shared_activity_constraints", "semantic_hints"}) {
                p.putArray(list);
            }
        });
    }
}
