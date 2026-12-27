package ma.sirh.backend.candidate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.UUID;
import ma.sirh.backend.ingestion.CandidateImportService;
import ma.sirh.backend.shared.EmbeddingContract;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;

@org.springframework.test.context.ContextConfiguration(initializers = ma.sirh.backend.testing.QaDatabaseGuard.class)
@SpringBootTest(properties = {
    "spring.autoconfigure.exclude=",
    "spring.config.import=",
    "spring.datasource.url=${CANDIDATE_TEST_DATABASE_URL}",
    "spring.datasource.username=${CANDIDATE_TEST_DATABASE_USER:sirh}",
    "spring.datasource.password=${CANDIDATE_TEST_DATABASE_PASSWORD}",
    "spring.jpa.hibernate.ddl-auto=validate",
    "ai.service.url=http://127.0.0.1:1",
    "apify.token=",
    "security.conseiller.username=",
    "security.conseiller.password="
})
@Transactional
class CandidatePersistenceTest {
    @Autowired CandidateImportService importer;
    @Autowired CandidateQueryService queries;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;

    private JsonNode response() {
        ObjectNode profile = mapper.createObjectNode();
        profile.put("name", "Nora Example");
        profile.put("email", "nora@example.test");
        profile.putNull("phone");
        profile.putArray("identity_block_ids").add(1);
        ObjectNode section = profile.putArray("sections").addObject();
        section.put("kind", "experience");
        section.put("text", "Java developer");
        section.putArray("block_ids").add(2);
        section.putArray("pages").add(1);
        ObjectNode answer = mapper.createObjectNode();
        answer.set("profile", profile);
        ArrayNode blocks = answer.putArray("blocks");
        blocks.addObject().put("id", 1).put("text", "Nora Example | nora@example.test")
                .putArray("pages").add(1);
        blocks.addObject().put("id", 2).put("text", "Java developer")
                .putArray("pages").add(1);
        ObjectNode passage = answer.putArray("passages").addObject();
        passage.put("section", "experience");
        passage.put("text", "Java developer");
        passage.putArray("page_refs").addObject().put("block_id", 2)
                .putArray("pages").add(1);
        ArrayNode vector = passage.putArray("embedding");
        vector.add(1.0);
        for (int i = 1; i < EmbeddingContract.DIMENSIONS; i++) vector.add(0.0);
        answer.put("embedding_model", EmbeddingContract.MODEL);
        answer.put("embedding_dimensions", EmbeddingContract.DIMENSIONS);
        return answer;
    }

    @Test
    void storesGroundedProfileAnd4096DimensionalPassageUnderSpringCandidateId() {
        UUID jobId = UUID.randomUUID();
        String pdfHash = "a".repeat(64);
        Long candidateId = importer.save(jobId, pdfHash, response());
        assertEquals(candidateId, importer.save(jobId, pdfHash, response()));
        assertEquals(pdfHash, jdbc.queryForObject("SELECT pdf_sha256 FROM candidates WHERE id = ?", String.class, candidateId));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM cv_passages WHERE candidate_id = ?", Integer.class, candidateId));
        assertEquals(EmbeddingContract.DIMENSIONS, jdbc.queryForObject(
                "SELECT vector_dims(embedding) FROM cv_passages WHERE candidate_id = ?", Integer.class, candidateId));
        var saved = queries.get(candidateId);
        assertEquals("Nora Example", saved.name());
        assertEquals("Java developer", saved.analysis().path("sections").get(0).path("text").asText());
        assertTrue(saved.events().isEmpty());
    }

    @Test
    void rejectsWrongEmbeddingDimensionBeforeSaving() {
        ObjectNode invalid = (ObjectNode) response();
        ((ArrayNode) invalid.path("passages").get(0).path("embedding")).remove(0);
        assertThrows(IllegalArgumentException.class, () -> importer.save(UUID.randomUUID(), "b".repeat(64), invalid));
    }

    @Test
    void rejectsSecondCandidateWithSamePdfHash() {
        String hash = "c".repeat(64);
        importer.save(UUID.randomUUID(), hash, response());
        assertThrows(DataIntegrityViolationException.class,
                () -> importer.save(UUID.randomUUID(), hash, response()));
    }
}
