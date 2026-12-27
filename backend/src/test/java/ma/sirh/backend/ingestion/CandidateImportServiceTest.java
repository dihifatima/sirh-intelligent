package ma.sirh.backend.ingestion;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import ma.sirh.backend.candidate.Candidate;
import ma.sirh.backend.candidate.CandidateRepository;
import ma.sirh.backend.shared.EmbeddingContract;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class CandidateImportServiceTest {
    CandidateRepository repo = mock(CandidateRepository.class);
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    CvFactPersistenceService facts = mock(CvFactPersistenceService.class);
    CandidateImportService service = new CandidateImportService(repo, jdbc, facts);
    String sha = "a".repeat(64);
    UUID job = UUID.randomUUID();

    static ObjectNode response() {
        var r = V2Fixtures.json("{'profile':{'sections':[],'identity_block_ids':[1],'name':'N','email':null},"
                + "'blocks':[{'id':1,'text':'t','pages':[1]}],"
                + "'passages':[{'section':'skills','text':'Java','page_refs':[{'block_id':1,'pages':[1]}]}]}");
        r.put("embedding_model", EmbeddingContract.MODEL);
        r.put("embedding_dimensions", EmbeddingContract.DIMENSIONS);
        ArrayNode vector = ((ObjectNode) r.at("/passages/0")).putArray("embedding");
        for (int i = 0; i < EmbeddingContract.DIMENSIONS; i++) vector.add(0.5);
        return r;
    }

    @Test void importe() {
        var saved = new Candidate();
        saved.id = 9L;
        when(repo.saveAndFlush(any())).thenReturn(saved);
        assertThat(service.save(job, sha, response())).isEqualTo(9L);
        verify(facts).persistIfV2(eq(9L), any(), eq(Set.of(1)));
    }

    @Test void jobDejaImporte() {
        var previous = new Candidate();
        previous.id = 3L;
        when(repo.findByJobId(job)).thenReturn(Optional.of(previous));
        assertThat(service.save(job, null, null)).isEqualTo(3L);
    }

    void refuse(Consumer<ObjectNode> change) {
        var r = response();
        change.accept(r);
        assertThatIllegalArgumentException().isThrownBy(() -> service.save(job, sha, r));
    }

    static ObjectNode at(ObjectNode r, String pointer) { return (ObjectNode) r.at(pointer); }

    @Test void reponsesInvalides() {
        var saved = new Candidate();
        saved.id = 1L;
        when(repo.saveAndFlush(any())).thenReturn(saved);
        assertThatIllegalArgumentException().isThrownBy(() -> service.save(job, null, response()));
        assertThatIllegalArgumentException().isThrownBy(() -> service.save(job, "x", response()));
        assertThatIllegalArgumentException().isThrownBy(() -> service.save(job, sha, null));
        refuse(r -> r.remove("blocks"));
        refuse(r -> r.putArray("passages"));
        refuse(r -> r.put("embedding_model", "autre"));
        refuse(r -> r.put("embedding_dimensions", 2));
        refuse(r -> at(r, "/blocks/0").put("id", 0));
        refuse(r -> at(r, "/blocks/0").put("text", 1));
        refuse(r -> at(r, "/profile").putArray("identity_block_ids").add(7));
        refuse(r -> at(r, "/passages/0").put("section", "x"));
        refuse(r -> at(r, "/passages/0").put("text", " "));
        refuse(r -> at(r, "/passages/0").putArray("page_refs"));
        refuse(r -> at(r, "/passages/0/page_refs/0").put("block_id", 5));
        refuse(r -> at(r, "/passages/0").putArray("embedding").add(1));
        refuse(r -> ((ArrayNode) r.at("/passages/0/embedding")).set(0, r.textNode("x")));
    }
}
