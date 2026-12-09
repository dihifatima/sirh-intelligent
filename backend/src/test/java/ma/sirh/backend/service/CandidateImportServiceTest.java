package ma.sirh.backend.service;

import static ma.sirh.backend.service.CandidateImportService.DIMENSIONS;
import static ma.sirh.backend.service.CandidateImportService.EMBEDDING_MODEL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import ma.sirh.backend.entity.Candidate;
import ma.sirh.backend.repository.CandidateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

class CandidateImportServiceTest {

    private static final String SHA = "a".repeat(64);

    private final UUID jobId = UUID.randomUUID();
    private final ObjectMapper mapper = new ObjectMapper();
    private final CandidateRepository repository = mock(CandidateRepository.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final CandidateImportService service = new CandidateImportService(repository, jdbc);

    @BeforeEach
    void setUp() {
        when(repository.saveAndFlush(any(Candidate.class))).thenAnswer(invocation -> {
            Candidate c = invocation.getArgument(0);
            c.id = 42L;
            return c;
        });
    }

    private ArrayNode vector(int size) {
        ArrayNode array = mapper.createArrayNode();
        for (int i = 0; i < size; i++) array.add(0.5);
        return array;
    }

    private ObjectNode validResponse() {
        ObjectNode response = mapper.createObjectNode();
        ObjectNode profile = response.putObject("profile");
        profile.put("name", "Salma El Amrani");
        profile.put("email", "salma@test.ma");
        profile.put("phone", "0600000000");
        profile.put("location", "Marrakech");
        profile.putArray("sections");
        profile.putArray("identity_block_ids").add(1);

        ArrayNode blocks = response.putArray("blocks");
        blocks.addObject().put("id", 1).put("text", "Salma El Amrani").putArray("pages").add(1);
        blocks.addObject().put("id", 2).put("text", "Java Spring Boot").putArray("pages").add(1);

        ObjectNode passage = response.putArray("passages").addObject();
        passage.put("section", "skills").put("text", "Java Spring Boot");
        passage.putArray("page_refs").addObject().put("block_id", 2).putArray("pages").add(1);
        passage.set("embedding", vector(DIMENSIONS));

        response.put("embedding_model", EMBEDDING_MODEL);
        response.put("embedding_dimensions", DIMENSIONS);
        return response;
    }

    private ObjectNode passage(ObjectNode response) { return (ObjectNode) response.path("passages").get(0); }
    private ObjectNode block(ObjectNode response, int index) { return (ObjectNode) response.path("blocks").get(index); }
    private ObjectNode profile(ObjectNode response) { return (ObjectNode) response.get("profile"); }

    private void assertInvalid(Consumer<ObjectNode> change, String message) {
        ObjectNode response = validResponse();
        change.accept(response);
        assertThatThrownBy(() -> service.save(jobId, SHA, response))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(message);
    }

    @Test
    void save_returnsExistingCandidate_whenJobAlreadyImported() {
        Candidate existing = new Candidate();
        existing.id = 7L;
        when(repository.findByJobId(jobId)).thenReturn(Optional.of(existing));

        assertThat(service.save(jobId, SHA, validResponse())).isEqualTo(7L);

        verify(repository, never()).saveAndFlush(any());
        verifyNoInteractions(jdbc);
    }

    @Test
    void save_persistsCandidateAnalysisAndPassages() {
        ObjectNode response = validResponse();
        ObjectNode second = passage(response).deepCopy();
        second.put("section", "experience").put("text", "Stage EMSI");
        ((ArrayNode) response.get("passages")).add(second);

        Long id = service.save(jobId, SHA, response);

        assertThat(id).isEqualTo(42L);
        ArgumentCaptor<Candidate> captor = ArgumentCaptor.forClass(Candidate.class);
        verify(repository).saveAndFlush(captor.capture());
        Candidate saved = captor.getValue();
        assertThat(saved.jobId).isEqualTo(jobId);
        assertThat(saved.pdfSha256).isEqualTo(SHA);
        assertThat(saved.fullName).isEqualTo("Salma El Amrani");
        assertThat(saved.email).isEqualTo("salma@test.ma");
        assertThat(saved.phone).isEqualTo("0600000000");
        assertThat(saved.city).isEqualTo("Marrakech");

        verify(jdbc).update(startsWith("INSERT INTO cv_analyses"), eq(42L), anyString(), anyString(),
                eq(EMBEDDING_MODEL), eq(DIMENSIONS));
        verify(jdbc).update(startsWith("INSERT INTO cv_passages"), eq(42L), eq(0), eq("skills"),
                eq("Java Spring Boot"), anyString(), anyString());
        verify(jdbc).update(startsWith("INSERT INTO cv_passages"), eq(42L), eq(1), eq("experience"),
                eq("Stage EMSI"), anyString(), anyString());
    }

    @Test
    void save_missingOptionalProfileFields_areStoredAsNull() {
        ObjectNode response = validResponse();
        profile(response).putNull("name");
        profile(response).remove("email");
        profile(response).remove("phone");
        profile(response).remove("location");

        service.save(jobId, SHA, response);

        ArgumentCaptor<Candidate> captor = ArgumentCaptor.forClass(Candidate.class);
        verify(repository).saveAndFlush(captor.capture());
        assertThat(captor.getValue().fullName).isNull();
        assertThat(captor.getValue().email).isNull();
        assertThat(captor.getValue().phone).isNull();
        assertThat(captor.getValue().city).isNull();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "abc", "ZZZZ"})
    void save_rejectsInvalidSha(String sha) {
        assertThatThrownBy(() -> service.save(jobId, sha, validResponse()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Empreinte PDF SHA-256 invalide");
    }

    @Test
    void save_rejectsMissingStructures() {
        assertInvalid(r -> r.remove("profile"), "Objet IA manquant : profile");
        assertInvalid(r -> r.put("profile", "x"), "Objet IA manquant : profile");
        assertInvalid(r -> r.remove("blocks"), "Liste IA manquante : blocks");
        assertInvalid(r -> r.remove("passages"), "Liste IA manquante : passages");
        assertInvalid(r -> profile(r).remove("sections"), "Liste IA manquante : sections");
        assertInvalid(r -> profile(r).remove("identity_block_ids"), "Liste IA manquante : identity_block_ids");
        assertInvalid(r -> r.putArray("passages"), "Aucun passage CV indexable");
    }

    @Test
    void save_rejectsIncompatibleEmbedding() {
        assertInvalid(r -> r.put("embedding_model", "autre-modele"), "Modèle ou dimensions d'embedding incompatibles");
        assertInvalid(r -> r.put("embedding_dimensions", 3), "Modèle ou dimensions d'embedding incompatibles");
        assertInvalid(r -> r.remove("embedding_model"), "Texte IA manquant : embedding_model");
    }

    @Test
    void save_rejectsInvalidBlocks() {
        assertInvalid(r -> block(r, 0).put("id", 0), "Bloc Docling invalide");
        assertInvalid(r -> block(r, 1).put("id", 1), "Bloc Docling invalide");
        assertInvalid(r -> block(r, 0).put("text", 5), "Bloc Docling invalide");
        assertInvalid(r -> block(r, 0).put("pages", "x"), "Bloc Docling invalide");
    }

    @Test
    void save_rejectsInvalidIdentityReferences() {
        assertInvalid(r -> ((ArrayNode) profile(r).get("identity_block_ids")).removeAll().add(99),
                "Référence d'identité invalide");
        assertInvalid(r -> ((ArrayNode) profile(r).get("identity_block_ids")).removeAll().add("x"),
                "Référence d'identité invalide");
    }

    @Test
    void save_rejectsInvalidPassages() {
        assertInvalid(r -> passage(r).put("section", "education"), "Section de passage invalide");
        assertInvalid(r -> passage(r).put("text", " "), "Texte IA manquant : text");
        assertInvalid(r -> passage(r).remove("page_refs"), "Liste IA manquante : page_refs");
        assertInvalid(r -> passage(r).putArray("page_refs"), "Passage sans source PDF");
        assertInvalid(r -> ((ObjectNode) passage(r).path("page_refs").get(0)).put("block_id", 99),
                "Référence de passage invalide");
        assertInvalid(r -> ((ObjectNode) passage(r).path("page_refs").get(0)).remove("pages"),
                "Référence de passage invalide");
        assertInvalid(r -> passage(r).remove("embedding"), "Liste IA manquante : embedding");
        assertInvalid(r -> passage(r).set("embedding", vector(3)), "Vecteur CV de dimension incorrecte");
        assertInvalid(r -> ((ArrayNode) passage(r).get("embedding")).set(0, TextNode.valueOf("x")),
                "Vecteur CV invalide");
    }
}