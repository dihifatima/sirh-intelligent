package ma.sirh.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
    private static final Pattern ISO_DATE = Pattern.compile("^\\d{4}(-\\d{2}(-\\d{2})?)?$");
    private static final Pattern YM_PATTERN = Pattern.compile("^((?:19|20)\\d{2})[-/](0?[1-9]|1[0-2])$");
    private static final Pattern MY_PATTERN = Pattern.compile("^(0?[1-9]|1[0-2])[-/]((?:19|20)\\d{2})$");
    private static final Pattern YEAR_PATTERN = Pattern.compile("^((?:19|20)\\d{2})$");
    private static final Pattern NAMED_MONTH_YEAR = Pattern.compile("^([a-z]+)\\.?\\s+((?:19|20)\\d{2})$");
    private static final Pattern PERIOD_YEARS = Pattern.compile("((?:19|20)\\d{2})");
    private static final Pattern INTERNSHIP_ROLE = Pattern.compile("(?i)\\b(stagiaire|stage|intern|internship)\\b");
    private static final Map<String, Integer> MONTHS = Map.ofEntries(
            Map.entry("jan", 1), Map.entry("janv", 1), Map.entry("january", 1), Map.entry("janvier", 1),
            Map.entry("feb", 2), Map.entry("fev", 2), Map.entry("fevr", 2), Map.entry("february", 2), Map.entry("fevrier", 2),
            Map.entry("mar", 3), Map.entry("mars", 3), Map.entry("march", 3),
            Map.entry("apr", 4), Map.entry("avr", 4), Map.entry("april", 4), Map.entry("avril", 4),
            Map.entry("may", 5), Map.entry("mai", 5),
            Map.entry("jun", 6), Map.entry("juin", 6), Map.entry("june", 6),
            Map.entry("jul", 7), Map.entry("juil", 7), Map.entry("juill", 7), Map.entry("july", 7), Map.entry("juillet", 7),
            Map.entry("aug", 8), Map.entry("aou", 8), Map.entry("aout", 8), Map.entry("august", 8),
            Map.entry("sep", 9), Map.entry("sept", 9), Map.entry("september", 9), Map.entry("septembre", 9),
            Map.entry("oct", 10), Map.entry("october", 10), Map.entry("octobre", 10),
            Map.entry("nov", 11), Map.entry("november", 11), Map.entry("novembre", 11),
            Map.entry("dec", 12), Map.entry("december", 12), Map.entry("decembre", 12));
    private static final Set<String> PRESENT_MARKERS = Set.of(
            "present", "aujourd'hui", "aujourdhui", "actuel", "actuellement",
            "en cours", "a ce jour", "current", "currently", "now", "ongoing");

    private final ObjectMapper mapper;
    private final int retentionMonths;

    public ApifyProfileMapper(ObjectMapper mapper,
                              @Value("${enrichment.retention-months:12}") int retentionMonths) {
        this.mapper = mapper;
        this.retentionMonths = Math.max(1, retentionMonths);
    }

    public record MappedSkill(String name, String evidence, int sourcePage, int sourceBlock) {}

    public record MappedEvent(String type, String title, String organization, String startDate,
                              String endDate, String description, String evidence,
                              int sourcePage, int sourceBlock) {}

    public record Mapped(UUID jobId, String pdfSha256, ObjectNode document, String sourceUrl,
                         String providerProfileId, String contactStatus, int retentionMonths,
                         List<MappedSkill> skills, List<MappedEvent> events) {
        public Mapped(UUID jobId, String pdfSha256, ObjectNode document, String sourceUrl,
                      String providerProfileId, String contactStatus, int retentionMonths) {
            this(jobId, pdfSha256, document, sourceUrl, providerProfileId, contactStatus,
                    retentionMonths, List.of(), List.of());
        }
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
        String url = linkedinUrl(profile);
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
        if (!email.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) email = "";
        String phone = firstText(profile.path("phones"));
        if (phone.isBlank()) phone = text(profile, "phone");
        String about = text(profile, "about");

        List<String> blocks = new ArrayList<>();
        List<String> kinds = new ArrayList<>();
        List<MappedEvent> events = new ArrayList<>();
        List<MappedSkill> mappedSkills = new ArrayList<>();
        Set<String> seenSkills = new LinkedHashSet<>();

        int identity = addBlock(blocks, identityText(name, headline, city), kinds, "summary");
        List<Integer> identityIds = List.of(identity);
        if (!about.isBlank()) addBlock(blocks, about, kinds, "summary");

        for (JsonNode job : array(profile, "experience")) {
            String content = experienceText(job);
            if (!content.isBlank()) {
                int blockId = addBlock(blocks, content, kinds, "experience");
                String position = text(job, "position");
                String company = text(job, "companyName");
                String eventTitle = position.isBlank() ? company : position;
                if (!eventTitle.isBlank()) {
                    String type = INTERNSHIP_ROLE.matcher(position).find() ? "INTERNSHIP" : "EXPERIENCE";
                    events.add(new MappedEvent(
                            type, eventTitle, blankToNull(company),
                            isoDate(job.path("startDate")), isoDate(job.path("endDate")),
                            blankToNull(text(job, "description")), content, 1, blockId));
                }
                for (JsonNode skillNode : array(job, "skills")) {
                    if (skillNode.isTextual()) {
                        addSkill(mappedSkills, seenSkills, skillNode.asText("").strip(), content, blockId);
                    }
                }
            }
        }
        for (JsonNode project : array(profile, "projects")) {
            String content = projectText(project);
            if (!content.isBlank()) {
                int blockId = addBlock(blocks, content, kinds, "project");
                String title = text(project, "title");
                if (!title.isBlank()) {
                    events.add(new MappedEvent(
                            "PROJECT", title, null,
                            isoDate(project.path("startDate")), isoDate(project.path("endDate")),
                            blankToNull(text(project, "description")), content, 1, blockId));
                }
            }
        }
        for (JsonNode education : array(profile, "education")) {
            String content = educationText(education);
            if (!content.isBlank()) {
                int blockId = addBlock(blocks, content, kinds, "education");
                String degree = text(education, "degree");
                String field = text(education, "fieldOfStudy");
                String school = text(education, "schoolName");
                String eduTitle = !degree.isBlank() && !field.isBlank() ? degree + " — " + field
                        : !degree.isBlank() ? degree : !field.isBlank() ? field : school;
                String startDate = isoDate(education.path("startDate"));
                String endDate = isoDate(education.path("endDate"));
                if (startDate == null && endDate == null) {
                    String[] years = extractPeriodYears(text(education, "period"));
                    startDate = years[0];
                    endDate = years[1];
                }
                if (!eduTitle.isBlank()) {
                    events.add(new MappedEvent(
                            "EDUCATION", eduTitle, blankToNull(school),
                            startDate, endDate, null, content, 1, blockId));
                }
            }
        }
        for (JsonNode certification : array(profile, "certifications")) {
            String content = certificationText(certification);
            if (!content.isBlank()) {
                int blockId = addBlock(blocks, content, kinds, "other");
                String title = text(certification, "title");
                if (!title.isBlank()) {
                    events.add(new MappedEvent(
                            "CERTIFICATION", title, blankToNull(text(certification, "issuedBy")),
                            isoDate(certification.path("issuedAt")), null, null, content, 1, blockId));
                }
            }
        }
        String skills = skillsText(profile.path("skills"));
        if (!skills.isBlank()) {
            int blockId = addBlock(blocks, skills, kinds, "skills");
            for (JsonNode skill : array(profile, "skills")) {
                String skillName = skill.isObject() ? text(skill, "name")
                        : skill.isTextual() ? skill.asText("").strip() : "";
                addSkill(mappedSkills, seenSkills, skillName, skills, blockId);
            }
        }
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
                retentionMonths,
                List.copyOf(mappedSkills),
                List.copyOf(events));
    }

    /** Real LinkedIn profile URL from the provider, or empty when none is returned. */
    static String linkedinUrl(JsonNode profile) {
        for (String field : List.of("linkedinUrl", "profileUrl", "url")) {
            String value = text(profile, field);
            if (value.matches("(?i)https?://([a-z]{2,3}\\.)?(www\\.)?linkedin\\.com/.+")) return value;
        }
        String handle = text(profile, "publicIdentifier");
        if (handle.matches("[A-Za-z0-9\\-_%]{3,100}")) return "https://www.linkedin.com/in/" + handle;
        return "";
    }

    private static void addSkill(List<MappedSkill> target, Set<String> seen, String name,
                                 String evidence, int blockId) {
        if (name == null || name.isBlank()) return;
        String key = name.replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        if (seen.add(key)) {
            target.add(new MappedSkill(name, evidence, 1, blockId));
        }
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
        String dates = period(education.path("startDate"), education.path("endDate"));
        if (dates.isBlank()) dates = text(education, "period");
        join(value, dates, " (", ")");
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

    static String period(JsonNode start, JsonNode end) {
        String from = formatDate(start);
        String to = formatDate(end);
        if (from.isBlank() && to.isBlank()) return "";
        if (to.isBlank()) return from;
        return (from.isBlank() ? "" : from + " – ") + to;
    }

    static String formatDate(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) return "";
        String raw = node.isTextual() ? node.asText("").strip() : text(node, "text");
        if (isPresentMarker(raw)) return "Present";

        Integer year = parseYear(node.path("year"));
        Integer month = parseMonth(node.path("month"));
        if (year != null) {
            return month != null
                    ? String.format(Locale.ROOT, "%04d-%02d", year, month)
                    : String.format(Locale.ROOT, "%04d", year);
        }
        return parseDateText(raw);
    }

    static String isoDate(JsonNode node) {
        String formatted = formatDate(node);
        return ISO_DATE.matcher(formatted).matches() ? formatted : null;
    }

    private static String parseDateText(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String normalized = normalizeToken(raw);
        if (PRESENT_MARKERS.contains(normalized)) return "Present";

        Matcher ym = YM_PATTERN.matcher(normalized);
        if (ym.matches()) {
            return String.format(Locale.ROOT, "%s-%02d", ym.group(1), Integer.parseInt(ym.group(2)));
        }
        Matcher my = MY_PATTERN.matcher(normalized);
        if (my.matches()) {
            return String.format(Locale.ROOT, "%s-%02d", my.group(2), Integer.parseInt(my.group(1)));
        }
        Matcher named = NAMED_MONTH_YEAR.matcher(normalized);
        if (named.matches()) {
            Integer month = MONTHS.get(named.group(1));
            if (month != null) {
                return String.format(Locale.ROOT, "%s-%02d", named.group(2), month);
            }
        }
        Matcher yearOnly = YEAR_PATTERN.matcher(normalized);
        if (yearOnly.matches()) return yearOnly.group(1);
        return raw;
    }

    private static Integer parseYear(JsonNode node) {
        if (node == null || node.isNull() || !node.isValueNode()) return null;
        int year;
        if (node.isIntegralNumber()) {
            year = node.asInt();
        } else {
            String raw = node.asText("").strip();
            if (!YEAR_PATTERN.matcher(raw).matches()) return null;
            year = Integer.parseInt(raw);
        }
        return year >= 1900 && year <= 2100 ? year : null;
    }

    private static Integer parseMonth(JsonNode node) {
        if (node == null || node.isNull() || !node.isValueNode()) return null;
        if (node.isIntegralNumber()) {
            int m = node.asInt();
            return m >= 1 && m <= 12 ? m : null;
        }
        String normalized = normalizeToken(node.asText("").replace(".", ""));
        if (normalized.matches("\\d{1,2}")) {
            int m = Integer.parseInt(normalized);
            return m >= 1 && m <= 12 ? m : null;
        }
        return MONTHS.get(normalized);
    }

    private static boolean isPresentMarker(String raw) {
        return raw != null && !raw.isBlank() && PRESENT_MARKERS.contains(normalizeToken(raw));
    }

    private static String normalizeToken(String raw) {
        String decomposed = Normalizer.normalize(raw.strip(), Normalizer.Form.NFKD)
                .replaceAll("\\p{M}+", "")
                .replace('’', '\'');
        return decomposed.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    private static String[] extractPeriodYears(String period) {
        if (period == null || period.isBlank()) return new String[]{null, null};
        Matcher matcher = PERIOD_YEARS.matcher(period);
        String first = matcher.find() ? matcher.group(1) : null;
        String second = matcher.find() ? matcher.group(1) : null;
        return new String[]{first, second};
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

    static List<String> split(String text) {
        List<String> pieces = new ArrayList<>();
        if (text == null || text.isBlank()) return pieces;
        StringBuilder current = new StringBuilder();
        for (String rawLine : text.split("\\R")) {
            String line = rawLine.strip();
            if (line.isEmpty()) continue;
            for (String segment : wrapLine(line)) {
                if (current.length() + segment.length() + 1 > PASSAGE_LIMIT && current.length() > 0) {
                    addIfNonBlank(pieces, current.toString());
                    current.setLength(0);
                }
                if (current.length() > 0) current.append('\n');
                current.append(segment);
            }
        }
        if (current.length() > 0) addIfNonBlank(pieces, current.toString());
        return pieces;
    }

    private static List<String> wrapLine(String line) {
        List<String> segments = new ArrayList<>();
        String remaining = line;
        while (remaining.length() > PASSAGE_LIMIT) {
            int cut = remaining.lastIndexOf(' ', PASSAGE_LIMIT);
            if (cut < PASSAGE_LIMIT / 2) cut = PASSAGE_LIMIT;
            addIfNonBlank(segments, remaining.substring(0, cut));
            remaining = remaining.substring(cut).strip();
        }
        addIfNonBlank(segments, remaining);
        return segments;
    }

    private static void addIfNonBlank(List<String> target, String value) {
        String trimmed = value.strip();
        if (!trimmed.isEmpty()) target.add(trimmed);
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
