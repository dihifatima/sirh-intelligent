package ma.sirh.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Converts one provider profile into the analysis document consumed by
 * {@link CandidateImportService}: identity, sections, blocks and searchable
 * passages.
 *
 * <p>The provider already returns structured data, so no language model is
 * involved. Passages keep the provider text verbatim so the evidence-based
 * verification keeps working unchanged.</p>
 */
@Component
public class ApifyProfileMapper {
    private static final int PASSAGE_LIMIT = 1500;

    private final ObjectMapper mapper;
    private final int retentionMonths;

    public ApifyProfileMapper(ObjectMapper mapper,
                              @Value("${enrichment.retention-months:12}") int retentionMonths) {
        this.mapper = mapper;
        this.retentionMonths = Math.max(1, retentionMonths);
    }

    public record Mapped(UUID jobId, String pdfSha256, ObjectNode document, String sourceUrl,
                         String providerProfileId, String contactStatus, int retentionMonths) {
        public List<String> passageTexts() {
            List<String> texts = new ArrayList<>();
            for (JsonNode passage : document.path("passages")) texts.add(passage.path("text").asText());
            return texts;
        }

        /** True only when the provider really returned a contact email. */
        public boolean hasEmail() {
            JsonNode email = document.path("profile").path("email");
            return email.isTextual() && !email.asText().isBlank();
        }

        public void attachEmbeddings(List<List<Double>> vectors) {
            ArrayNode passages = (ArrayNode) document.path("passages");
            if (vectors.size() != passages.size())
                throw new IllegalArgumentException("Nombre de vecteurs incohérent");
            for (int i = 0; i < passages.size(); i++) {
                ArrayNode vector = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.arrayNode();
                for (Double value : vectors.get(i)) vector.add(value);
                ((ObjectNode) passages.get(i)).set("embedding", vector);
            }
        }
    }

    public Mapped map(JsonNode profile) {
        String urn = text(profile, "id");
        String url = text(profile, "linkedinUrl");
        if (urn.isBlank()) urn = url;
        if (urn.isBlank()) throw new IllegalArgumentException("Profil fournisseur sans identifiant");

        String name = (text(profile, "firstName") + " " + text(profile, "lastName")).trim();
        if (name.isBlank()) name = text(profile, "fullName");
        String headline = text(profile, "headline");
        String city = text(profile.path("location").path("parsed"), "city");
        if (city.isBlank()) city = text(profile.path("location"), "linkedinText");
        // Provider email search returns:
        //   "emails": [ { "email": "...", "status": "valid|risky", "qualityScore": 80, ... } ]
        // Older payloads used a plain string array, so accept both shapes.
        String email = firstEmail(profile.path("emails"));
        if (email.isBlank()) email = text(profile, "email");
        if (email.isBlank()) email = text(profile, "contactEmail");
        String phone = firstText(profile.path("phones"));
        if (phone.isBlank()) phone = text(profile, "phone");
        String about = text(profile, "about");

        List<String> blocks = new ArrayList<>();
        List<String> kinds = new ArrayList<>();
        int identity = addBlock(blocks, identityText(name, headline, city), kinds, "summary");
        List<Integer> identityIds = List.of(identity);
        if (!about.isBlank()) addBlock(blocks, about, kinds, "summary");

        for (JsonNode job : array(profile, "experience")) {
            String content = experienceText(job);
            if (!content.isBlank()) addBlock(blocks, content, kinds, "experience");
        }
        for (JsonNode project : array(profile, "projects")) {
            String content = projectText(project);
            if (!content.isBlank()) addBlock(blocks, content, kinds, "project");
        }
        for (JsonNode education : array(profile, "education")) {
            addBlock(blocks, educationText(education), kinds, "education");
        }
        for (JsonNode certification : array(profile, "certifications")) {
            addBlock(blocks, certificationText(certification), kinds, "other");
        }
        String skills = skillsText(profile.path("skills"));
        if (!skills.isBlank()) addBlock(blocks, skills, kinds, "skills");
        String languages = languagesText(profile.path("languages"));
        if (!languages.isBlank()) addBlock(blocks, languages, kinds, "languages");

        ObjectNode document = mapper.createObjectNode();
        document.put("embedding_model", CandidateImportService.EMBEDDING_MODEL);
        document.put("embedding_dimensions", CandidateImportService.DIMENSIONS);
        ObjectNode profileNode = document.putObject("profile");
        profileNode.put("name", blankToNull(name));
        profileNode.put("email", blankToNull(email));
        profileNode.put("phone", blankToNull(phone));
        profileNode.put("location", blankToNull(city));
        ArrayNode ids = profileNode.putArray("identity_block_ids");
        identityIds.forEach(ids::add);

        ArrayNode sections = profileNode.putArray("sections");
        ArrayNode blocksNode = document.putArray("blocks");
        ArrayNode passageNode = document.putArray("passages");
        for (int i = 0; i < blocks.size(); i++) {
            int id = i + 1;
            ObjectNode block = blocksNode.addObject();
            block.put("id", id);
            block.put("text", blocks.get(i));
            block.putArray("pages").add(1);
            block.put("docling_ref", "provider:" + id);

            String kind = kinds.get(i);
            ObjectNode section = sections.addObject();
            section.put("kind", kind);
            section.put("text", blocks.get(i));
            section.putArray("block_ids").add(id);
            section.putArray("pages").add(1);

            if (List.of("experience", "project", "skills").contains(kind)) {
                for (String piece : split(blocks.get(i))) {
                    ObjectNode passage = passageNode.addObject();
                    passage.put("section", kind);
                    passage.put("text", piece);
                    ObjectNode ref = passage.putArray("page_refs").addObject();
                    ref.put("block_id", id);
                    ref.putArray("pages").add(1);
                    ref.put("docling_ref", "provider:" + id);
                }
            }
        }
        if (passageNode.isEmpty())
            throw new IllegalArgumentException("Profil sans expérience ni compétence exploitable");

        return new Mapped(
                UUID.nameUUIDFromBytes(("apify:" + urn).getBytes(StandardCharsets.UTF_8)),
                sha256("apify:" + urn),
                document,
                blankToNull(url),
                urn,
                email.isBlank() ? "MISSING" : "DISCOVERED",
                retentionMonths);
    }

    private int addBlock(List<String> blocks, String text, List<String> kinds, String kind) {
        blocks.add(text);
        kinds.add(kind);
        return blocks.size();
    }

    private static String identityText(String name, String headline, String city) {
        StringBuilder value = new StringBuilder(name.isBlank() ? "Profil professionnel" : name);
        if (!headline.isBlank()) value.append(" — ").append(headline);
        if (!city.isBlank()) value.append(" (").append(city).append(')');
        return value.toString();
    }

    private static void join(StringBuilder value, String text, String separator, String suffix) {
        if (text == null || text.isBlank()) return;
        if (value.length() > 0) value.append(separator);
        value.append(text);
        if (!suffix.isEmpty()) value.append(suffix);
    }

    private static void joinLine(StringBuilder value, String text, String prefix) {
        if (text == null || text.isBlank()) return;
        if (value.length() > 0) value.append('\n');
        value.append(prefix).append(text);
    }

    private static String experienceText(JsonNode job) {
        StringBuilder value = new StringBuilder();
        join(value, text(job, "position"), "", "");
        join(value, text(job, "companyName"), " — ", "");
        join(value, period(job.path("startDate"), job.path("endDate")), " (", ")");
        joinLine(value, text(job, "description"), "");
        joinLine(value, joinStrings(job.path("skills")), "Compétences : ");
        return value.toString().trim();
    }

    private static String projectText(JsonNode project) {
        StringBuilder value = new StringBuilder();
        join(value, text(project, "title"), "", "");
        join(value, text(project, "duration"), " (", ")");
        joinLine(value, text(project, "description"), "");
        return value.toString().trim();
    }

    private static String educationText(JsonNode education) {
        StringBuilder value = new StringBuilder();
        join(value, text(education, "degree"), "", "");
        join(value, text(education, "fieldOfStudy"), " en ", "");
        join(value, text(education, "schoolName"), " — ", "");
        join(value, text(education, "period"), " (", ")");
        return value.toString().trim();
    }

    private static String certificationText(JsonNode certification) {
        StringBuilder value = new StringBuilder();
        join(value, text(certification, "title"), "", "");
        join(value, text(certification, "issuedBy"), " — ", "");
        join(value, text(certification, "issuedAt"), " (", ")");
        return value.toString().trim();
    }

    private static String skillsText(JsonNode skills) {
        List<String> names = new ArrayList<>();
        for (JsonNode skill : skills) {
            String name = text(skill, "name");
            if (!name.isBlank()) names.add(name);
        }
        return names.isEmpty() ? "" : "Compétences : " + String.join(", ", names);
    }

    private static String languagesText(JsonNode languages) {
        List<String> values = new ArrayList<>();
        for (JsonNode language : languages) {
            String name = text(language, "name");
            String level = text(language, "proficiency");
            if (name.isBlank()) continue;
            values.add(level.isBlank() ? name : name + " (" + level + ")");
        }
        return values.isEmpty() ? "" : "Langues : " + String.join(", ", values);
    }

    private static String period(JsonNode start, JsonNode end) {
        String from = text(start, "text");
        String to = text(end, "text");
        if (from.isBlank() && to.isBlank()) return "";
        if (to.isBlank()) return from;
        return (from.isBlank() ? "" : from + " – ") + to;
    }

    private static String joinStrings(JsonNode values) {
        List<String> items = new ArrayList<>();
        for (JsonNode value : values) if (value.isTextual() && !value.asText().isBlank()) items.add(value.asText());
        return String.join(", ", items);
    }

    private static String firstEmail(JsonNode emails) {
        if (emails.isArray()) {
            for (JsonNode entry : emails) {
                String value = entry.isObject() ? text(entry, "email")
                        : entry.isTextual() ? entry.asText("").strip() : "";
                if (!value.isBlank()) return value;
            }
            return "";
        }
        if (emails.isObject()) return text(emails, "email");
        return emails.isTextual() ? emails.asText("").strip() : "";
    }

    private static String firstText(JsonNode values) {
        for (JsonNode value : values) if (value.isTextual() && !value.asText().isBlank()) return value.asText();
        return "";
    }

    private static List<String> split(String text) {
        List<String> pieces = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String line : text.split("\n")) {
            if (current.length() + line.length() + 1 > PASSAGE_LIMIT && current.length() > 0) {
                pieces.add(current.toString());
                current.setLength(0);
            }
            if (current.length() > 0) current.append('\n');
            current.append(line);
        }
        if (current.length() > 0) pieces.add(current.toString());
        return pieces;
    }

    private JsonNode array(JsonNode parent, String field) {
        JsonNode value = parent.path(field);
        return value.isArray() ? value : mapper.createArrayNode();
    }

    private static String text(JsonNode parent, String field) {
        JsonNode value = parent == null ? null : parent.path(field);
        return value == null || value.isNull() || !value.isValueNode() ? "" : value.asText("").strip();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 indisponible", error);
        }
    }
}
