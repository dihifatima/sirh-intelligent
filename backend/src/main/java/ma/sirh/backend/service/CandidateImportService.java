package ma.sirh.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import java.util.UUID;
import java.time.LocalDate;
import java.time.YearMonth;
import ma.sirh.backend.entity.Candidate;
import ma.sirh.backend.entity.CandidateEvent;
import ma.sirh.backend.entity.CandidateIdentitySource;
import ma.sirh.backend.entity.CandidateSkill;
import ma.sirh.backend.repository.CandidateRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CandidateImportService {
    private static final Map<String, CandidateEvent.Type> TYPES = Map.of(
            "education", CandidateEvent.Type.EDUCATION,
            "internships", CandidateEvent.Type.INTERNSHIP,
            "experience", CandidateEvent.Type.EXPERIENCE,
            "projects", CandidateEvent.Type.PROJECT,
            "certifications", CandidateEvent.Type.CERTIFICATION);
    private final CandidateRepository repository;

    public CandidateImportService(CandidateRepository repository) { this.repository = repository; }

    @Transactional
    public Long save(UUID jobId, JsonNode response) {
        var previous = repository.findByJobId(jobId);
        if (previous.isPresent()) return previous.get().id;
        JsonNode extraction = required(response, "extraction");
        JsonNode identity = required(extraction, "identity");
        JsonNode eventSources = required(response, "event_sources");
        JsonNode identitySources = required(response, "identity_sources");
        JsonNode blocks = required(response, "text_blocks");
        if (!blocks.isArray()) throw new IllegalArgumentException("Blocs PDF invalides");
        Candidate candidate = new Candidate();
        candidate.jobId = jobId;
        candidate.fullName = nullable(identity, "name");
        candidate.email = nullable(identity, "email");
        candidate.phone = nullable(identity, "phone");
        candidate.city = nullable(identity, "location");
        for (var field : Map.of("name", CandidateIdentitySource.FieldName.FULL_NAME,
                "email", CandidateIdentitySource.FieldName.EMAIL, "phone", CandidateIdentitySource.FieldName.PHONE,
                "location", CandidateIdentitySource.FieldName.CITY).entrySet()) {
            if (nullable(identity, field.getKey()) == null) continue;
            JsonNode source = required(identitySources, field.getKey());
            verifySource(source, blocks);
            CandidateIdentitySource item = new CandidateIdentitySource();
            item.candidate = candidate;
            item.fieldName = field.getValue();
            item.evidence = text(source, "evidence");
            item.sourcePage = source.get("page").asInt();
            item.sourceBlock = source.get("block").asInt();
            candidate.identitySources.add(item);
        }
        for (var category : TYPES.entrySet()) {
            JsonNode entries = required(extraction, category.getKey());
            JsonNode sources = required(eventSources, category.getKey());
            if (!entries.isArray() || !sources.isArray() || entries.size() != sources.size())
                throw new IllegalArgumentException("Preuves incomplètes pour " + category.getKey());
            for (int i = 0; i < entries.size(); i++) {
                JsonNode entry = entries.get(i), source = sources.get(i);
                verifySource(source, blocks);
                CandidateEvent event = new CandidateEvent();
                event.candidate = candidate;
                event.type = category.getValue();
                event.title = text(entry, "title");
                event.organization = nullable(entry, "organization");
                event.startDate = isoDate(nullable(entry, "start_date"));
                event.endDate = isoDate(nullable(entry, "end_date"));
                event.description = nullable(entry, "description");
                event.evidence = text(source, "evidence");
                event.sourcePage = source.get("page").asInt();
                event.sourceBlock = source.get("block").asInt();
                candidate.events.add(event);
            }
        }
        JsonNode skills = required(extraction, "skills");
        if (!skills.isArray()) throw new IllegalArgumentException("Compétences invalides");
        for (JsonNode skill : skills) {
            String name = skill.asText();
            JsonNode source = null;
            for (JsonNode block : blocks) {
                if (block.path("text").asText().toLowerCase().contains(name.toLowerCase())) { source = block; break; }
            }
            if (source == null) throw new IllegalArgumentException("Preuve de compétence absente : " + name);
            CandidateSkill item = new CandidateSkill();
            item.candidate = candidate;
            item.name = name;
            item.evidence = text(source, "text");
            item.sourcePage = source.get("page").asInt();
            item.sourceBlock = source.get("block").asInt();
            candidate.skills.add(item);
        }
        return repository.saveAndFlush(candidate).id;
    }

    private static JsonNode required(JsonNode parent, String name) {
        JsonNode value = parent == null ? null : parent.get(name);
        if (value == null || value.isNull()) throw new IllegalArgumentException("Champ FastAPI manquant : " + name);
        return value;
    }
    private static String nullable(JsonNode parent, String name) {
        JsonNode value = parent.get(name);
        return value == null || value.isNull() ? null : value.asText();
    }
    private static String text(JsonNode parent, String name) {
        String value = nullable(parent, name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Preuve ou valeur absente : " + name);
        return value;
    }
    private static void verifySource(JsonNode source, JsonNode blocks) {
        int page = required(source, "page").asInt(-1);
        int block = required(source, "block").asInt(-1);
        String evidence = text(source, "evidence");
        for (JsonNode item : blocks) {
            if (item.path("page").asInt(-1) == page && item.path("block").asInt(-1) == block
                    && evidence.contains(item.path("text").asText()) && !item.path("text").asText().isBlank()) return;
        }
        throw new IllegalArgumentException("Provenance PDF invalide");
    }
    private static String isoDate(String value) {
        if (value == null) return null;
        try {
            if (value.matches("[0-9]{4}")) { java.time.Year.parse(value); return value; }
            if (value.matches("[0-9]{4}-[0-9]{2}")) { YearMonth.parse(value); return value; }
            LocalDate.parse(value);
            return value;
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException("Date ISO invalide : " + value, exception);
        }
    }
}
