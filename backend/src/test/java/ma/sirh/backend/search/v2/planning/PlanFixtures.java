package ma.sirh.backend.search.v2.planning;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

public final class PlanFixtures {
    public static final ObjectMapper MAPPER = new ObjectMapper();
    static final String[][] ATOMS = {
        {"residence", "'city_key':'fes'"},
        {"role", "'normalized_text':'dev','match_mode':'exact_declared_title','requires_activity_evidence':false"},
        {"skill", "'canonical_key':'java','display_name':'Java','allowed_contexts':['project']"},
        {"experience_duration", "'comparison':'gte','months':12,'allowed_relationships':['employment'],"
                + "'allowed_project_categories':['academic']"},
        {"language", "'language_code':'fr','display_name':'Français','cefr_level':'B2','cefr_comparison':'gte',"
                + "'ordered_allowed_cefr':['B2','C1','C2']"},
        {"education", "'qualification_label':'Master','no_automatic_equivalence':true"},
        {"certification", "'certification_label':'OCP','requires_explicit_credential':true"},
        {"semantic_capability", "'capability_text':'cloud'"}};

    static final String SPANS = "[{'text':'java','start':0,'end':4}]";

    public static ObjectNode ready() {
        var atoms = new StringBuilder();
        var ids = new StringBuilder();
        for (int i = 0; i < ATOMS.length; i++) {
            String sep = i == 0 ? "" : ",";
            ids.append(sep).append("'r").append(i + 1).append('\'');
            atoms.append(sep).append("{'id':'r").append(i + 1).append("','kind':'").append(ATOMS[i][0])
                    .append("','polarity':'positive','source_spans':").append(SPANS)
                    .append(",'evidence_policy':'declared_skill','retrieval_mode':'structured_only',")
                    .append("'v9_target':'cv_roles','condition':{'type':'").append(ATOMS[i][0]).append("',")
                    .append(ATOMS[i][1]).append("}}");
        }
        return json("{'schema_version':'search_plan.v2','planner_model':'m','prompt_version':'1',"
                + "'normalization_rules_version':'1','query_language':'fr','original_query':'java',"
                + "'status':'ready','required_groups':[{'id':'g1','any_of':[{'all_of':[" + ids + "]}]}],"
                + "'preference_groups':[{'id':'p1','any_of':[{'all_of':['r1']}]}],'atoms':[" + atoms + "],"
                + "'shared_activity_constraints':[{'id':'sa1','atom_ids':['r3','r4'],"
                + "'allowed_activity_kinds':['project'],'source_spans':" + SPANS + "}],"
                + "'semantic_hints':[{'id':'h1','text':'t','atom_ids':['r1'],'group_id':'g1','branch_index':0}]}");
    }

    public static ObjectNode json(String value) {
        try {
            return (ObjectNode) MAPPER.readTree(value.replace('\'', '"'));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static ObjectNode mutate(String pointer, String value) {
        var plan = ready();
        int slash = pointer.lastIndexOf('/');
        var parent = plan.at(pointer.substring(0, slash));
        String key = pointer.substring(slash + 1);
        var node = json("{'v':" + value + "}").get("v");
        if (parent instanceof ArrayNode array) array.set(Integer.parseInt(key), node);
        else ((ObjectNode) parent).set(key, node);
        return plan;
    }
}
