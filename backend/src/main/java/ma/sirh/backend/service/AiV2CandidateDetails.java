package ma.sirh.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.HashMap;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;

/** Makes sourced V2 facts available to the existing candidate detail and keyword APIs. */
final class AiV2CandidateDetails {
    private final JdbcTemplate jdbc;

    AiV2CandidateDetails(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    void addMissingFacts(long id, JsonNode result) {
        JsonNode profile = result.path("structured_profile");
        JsonNode legacy = result.path("profile");
        Map<Integer, JsonNode> blocks = new HashMap<>();
        for (JsonNode block : result.path("blocks")) blocks.put(block.path("id").asInt(), block);

        identity(id, "FULL_NAME", factSource(profile.path("identity").path("name"), blocks));
        identity(id, "CITY", factSource(profile.path("location").path("city"), blocks));
        identity(id, "EMAIL", contactSource(legacy, "email", blocks));
        identity(id, "PHONE", contactSource(legacy, "phone", blocks));

        for (JsonNode item : profile.path("skills")) {
            String name = text(item, "value");
            skill(id, name, source(item, name, blocks));
        }
        for (JsonNode item : profile.path("experiences")) {
            String title = text(item, "title");
            String employment = item.path("normalized_employment_type").asText(text(item, "employment_type"));
            String type = "internship".equals(employment) ? "INTERNSHIP" : "EXPERIENCE";
            event(id, type, title, text(item, "company"), date(item, "start_date"), date(item, "end_date"),
                    text(item, "description"), source(item, title, blocks));
            for (JsonNode value : item.path("skills")) {
                String name = value.asText();
                skill(id, name, source(item, name, blocks));
            }
        }
        for (JsonNode item : profile.path("education")) {
            String title = text(item, "degree");
            String school = text(item, "school");
            if (title == null) title = school;
            event(id, "EDUCATION", title, school, null, null, null, source(item, title, blocks));
        }
        for (String list : new String[]{"projects", "certifications"}) {
            String type = "projects".equals(list) ? "PROJECT" : "CERTIFICATION";
            for (JsonNode fact : profile.path(list)) {
                event(id, type, text(fact, "value"), null, null, null, null, factSource(fact, blocks));
            }
        }
    }

    private void identity(long id, String field, Source source) {
        if (source == null) return;
        jdbc.update("""
            INSERT INTO candidate_identity_sources(candidate_id,field_name,evidence,source_page,source_block)
            VALUES (?,?,?,?,?) ON CONFLICT (candidate_id,field_name) DO NOTHING
            """, id, field, source.quote(), source.page(), source.block());
    }

    private void skill(long id, String name, Source source) {
        if (source == null) return;
        jdbc.update("""
            INSERT INTO candidate_skills(candidate_id,name,evidence,source_page,source_block)
            SELECT ?,?,?,?,? WHERE NOT EXISTS (
                SELECT FROM candidate_skills WHERE candidate_id=? AND lower(name)=lower(?)
            )
            """, id, name, source.quote(), source.page(), source.block(), id, name);
    }

    private void event(long id, String type, String title, String organization, String start, String end,
                       String description, Source source) {
        if (source == null) return;
        jdbc.update("""
            INSERT INTO candidate_events(candidate_id,type,title,organization,start_date,end_date,description,
                                         evidence,source_page,source_block)
            SELECT ?,?,?,?,?,?,?,?,?,? WHERE NOT EXISTS (
                SELECT FROM candidate_events WHERE candidate_id=? AND type=? AND title=? AND source_block=?
            )
            """, id, type, title, organization, start, end, description, source.quote(), source.page(), source.block(),
                id, type, title, source.block());
    }

    private static Source factSource(JsonNode fact, Map<Integer, JsonNode> blocks) {
        return source(fact, text(fact, "value"), blocks);
    }

    private static Source source(JsonNode fact, String value, Map<Integer, JsonNode> blocks) {
        if (value == null || value.isBlank()) return null;
        for (JsonNode evidence : fact.path("evidence")) {
            int blockId = evidence.path("block_id").asInt();
            String quote = text(evidence, "quote");
            if (quote == null || !quote.contains(value)) continue;
            Source source = locate(blocks.get(blockId), blockId, quote);
            if (source != null) return source;
        }
        return null;
    }

    private static Source contactSource(JsonNode legacy, String field, Map<Integer, JsonNode> blocks) {
        String value = text(legacy, field);
        if (value == null) return null;
        for (JsonNode id : legacy.path("identity_block_ids")) {
            Source source = locate(blocks.get(id.asInt()), id.asInt(), value);
            if (source != null) return source;
        }
        return null;
    }

    private static Source locate(JsonNode block, int blockId, String quote) {
        if (block == null || blockId <= 0 || !block.path("text").asText().contains(quote)) return null;
        for (JsonNode page : block.path("pages")) {
            if (page.isInt() && page.asInt() > 0) return new Source(quote, blockId, page.asInt());
        }
        return null;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isTextual() && !value.asText().isBlank() ? value.asText() : null;
    }

    private static String date(JsonNode node, String field) {
        String value = text(node, field);
        return value != null && value.matches("[0-9]{4}(-[0-9]{2}(-[0-9]{2})?)?") ? value : null;
    }

    private record Source(String quote, int block, int page) {}
}
