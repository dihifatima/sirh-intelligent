package ma.sirh.backend.ingestion;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

final class V2Fixtures {
    static final ObjectMapper MAPPER = new ObjectMapper();
    static final String R = "{'json_pointer':'/c','block_id':1}";
    static final String RANGE = "{'status':'bounded','start':{'state':'exact','value':'2024','precision':'year',"
            + "'evidence_ref':R},'end':{'state':'ongoing'},'issue_codes':[]}";

    static ObjectNode json(String value) {
        try {
            return (ObjectNode) MAPPER.readTree(value.replace("RANGE", RANGE).replace("R}", R + "}")
                    .replace(":R,", ":" + R + ",").replace("[R]", "[" + R + "]").replace('\'', '"'));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static ObjectNode profile() {
        return json("{'location':'Fès','extraction_v2':{'schema_version':'cv_v2.1','model':'m',"
            + "'draft':{'c':{'block_id':1,'text':'Acme'}},'normalized':{'version':'1','rules_version':'1',"
            + "'issues':[{'code':'x','evidence_ref':R}],"
            + "'residence':{'city_key':'fes','city_display':'Fès','city_ref':R,'country_key':'ma',"
            + "'country_display':'Maroc','country_ref':R},"
            + "'titles':[{'id':'t1','normalized_text':'dev','evidence_ref':R,'derived_signals':[{'signal':'s',"
            + "'rule_id':'r','assertion_level':'retrieval_signal_only','supporting_refs':[R]}]}],"
            + "'experiences':[{'id':'e1','section_index':0,'relationship':'internship','company_ref':R,"
            + "'skill_refs':[R],'date_range':RANGE}],"
            + "'projects':[{'id':'p1','section_index':1,'category':'academic','name_ref':R,'date_range':RANGE}],"
            + "'skills':[{'canonical_key':'java','display_name':'Java','known_alias':true,'declared':true,"
            + "'needs_review':false,'contexts':['project'],'occurrences':[{'context':'project',"
            + "'activity_id':'p1','evidence_ref':R,'needs_review':false}]}],"
            + "'languages':[{'code':'fr','display_name':'Français','known_code':true,'has_conflict':false,"
            + "'occurrences':[{'id':'l1','cefr_level':'B2','name_ref':R,'level_ref':R}]}],"
            + "'education':[{'id':'d1','section_index':0,'institution_ref':R}],"
            + "'certifications':[{'id':'c1','section_index':0,'label':'L','name_ref':R}]}}}");
    }

    /** Remplace (ou duplique si value == "DUP") le noeud désigné, relatif à extraction_v2. */
    static ObjectNode mutate(String pointer, String value) {
        var profile = profile();
        int slash = pointer.lastIndexOf('/');
        var parent = profile.at("/extraction_v2" + pointer.substring(0, slash));
        String key = pointer.substring(slash + 1);
        if ("DUP".equals(value)) {
            var array = (ArrayNode) parent.get(key);
            array.add(array.get(0).deepCopy());
            return profile;
        }
        var node = json("{'v':" + value + "}").get("v");
        if (parent instanceof ArrayNode array) array.set(Integer.parseInt(key), node);
        else ((ObjectNode) parent).set(key, node);
        return profile;
    }
}
