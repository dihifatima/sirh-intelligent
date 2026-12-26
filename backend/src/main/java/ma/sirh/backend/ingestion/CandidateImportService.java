package ma.sirh.backend.ingestion;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import ma.sirh.backend.candidate.Candidate;
import ma.sirh.backend.candidate.CandidateRepository;
import ma.sirh.backend.shared.EmbeddingContract;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Stores the grounded AI profile, passages and normalized facts in one transaction. */
@Service
public class CandidateImportService {
    private final CandidateRepository repository;
    private final JdbcTemplate jdbc;
    private final CvFactPersistenceService factPersistence;

    public CandidateImportService(
            CandidateRepository repository,
            JdbcTemplate jdbc,
            CvFactPersistenceService factPersistence) {
        this.repository = repository;
        this.jdbc = jdbc;
        this.factPersistence = factPersistence;
    }

    @Transactional
    public Long save(UUID jobId, String pdfSha256, JsonNode response) {
        var previous = repository.findByJobId(jobId);
        if (previous.isPresent()) return previous.get().id;
        if (pdfSha256 == null || !pdfSha256.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("Empreinte PDF SHA-256 invalide");
        JsonNode profile = object(response, "profile");
        JsonNode blocks = array(response, "blocks");
        JsonNode passages = array(response, "passages");
        array(profile, "sections");
        array(profile, "identity_block_ids");
        if (passages.isEmpty()) throw new IllegalArgumentException("Aucun passage CV indexable");
        if (!EmbeddingContract.MODEL.equals(text(response, "embedding_model"))
                || response.path("embedding_dimensions").asInt(-1) != EmbeddingContract.DIMENSIONS)
            throw new IllegalArgumentException("Modèle ou dimensions d'embedding incompatibles");

        Set<Integer> blockIds = new HashSet<>();
        for (JsonNode block : blocks) {
            int id = block.path("id").asInt(-1);
            if (id < 1 || !blockIds.add(id) || !block.path("text").isTextual()
                    || !block.path("pages").isArray())
                throw new IllegalArgumentException("Bloc Docling invalide");
        }
        for (JsonNode id : profile.path("identity_block_ids"))
            if (!id.isInt() || !blockIds.contains(id.asInt()))
                throw new IllegalArgumentException("Référence d'identité invalide");

        Candidate candidate = new Candidate();
        candidate.jobId = jobId;
        candidate.pdfSha256 = pdfSha256;
        candidate.fullName = optionalText(profile, "name");
        candidate.email = optionalText(profile, "email");
        candidate.phone = optionalText(profile, "phone");
        candidate.city = optionalText(profile, "location");
        long candidateId = repository.saveAndFlush(candidate).id;
        jdbc.update("INSERT INTO cv_analyses(candidate_id,profile,blocks,embedding_model,embedding_dimensions) "
                + "VALUES (?,CAST(? AS jsonb),CAST(? AS jsonb),?,?)",
                candidateId, profile.toString(), blocks.toString(), EmbeddingContract.MODEL, EmbeddingContract.DIMENSIONS);

        int ordinal = 0;
        for (JsonNode passage : passages) {
            String section = text(passage, "section");
            if (!Set.of("experience", "project", "skills").contains(section))
                throw new IllegalArgumentException("Section de passage invalide");
            String content = text(passage, "text");
            JsonNode refs = array(passage, "page_refs");
            if (refs.isEmpty()) throw new IllegalArgumentException("Passage sans source PDF");
            for (JsonNode ref : refs) {
                if (!blockIds.contains(ref.path("block_id").asInt(-1)) || !ref.path("pages").isArray())
                    throw new IllegalArgumentException("Référence de passage invalide");
            }
            String vector = vector(array(passage, "embedding"));
            jdbc.update("INSERT INTO cv_passages(candidate_id,ordinal,section,text,page_refs,embedding) "
                    + "VALUES (?,?,?,?,CAST(? AS jsonb),CAST(? AS vector))",
                    candidateId, ordinal++, section, content, refs.toString(), vector);
        }
        factPersistence.persistIfV2(candidateId, profile, blockIds);
        return candidateId;
    }

    private static String vector(JsonNode values) {
        if (values.size() != EmbeddingContract.DIMENSIONS)
            throw new IllegalArgumentException("Vecteur CV de dimension incorrecte");
        StringBuilder result = new StringBuilder("[");
        for (int i = 0; i < EmbeddingContract.DIMENSIONS; i++) {
            JsonNode value = values.get(i);
            if (!value.isNumber() || !Double.isFinite(value.doubleValue()))
                throw new IllegalArgumentException("Vecteur CV invalide");
            if (i > 0) result.append(',');
            result.append(value.doubleValue());
        }
        return result.append(']').toString();
    }

    private static JsonNode object(JsonNode parent, String field) {
        JsonNode value = parent == null ? null : parent.get(field);
        if (value == null || !value.isObject()) throw new IllegalArgumentException("Objet IA manquant : " + field);
        return value;
    }

    private static JsonNode array(JsonNode parent, String field) {
        JsonNode value = parent == null ? null : parent.get(field);
        if (value == null || !value.isArray()) throw new IllegalArgumentException("Liste IA manquante : " + field);
        return value;
    }

    private static String text(JsonNode parent, String field) {
        String value = optionalText(parent, field);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Texte IA manquant : " + field);
        return value;
    }

    private static String optionalText(JsonNode parent, String field) {
        JsonNode value = parent == null ? null : parent.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }
}
