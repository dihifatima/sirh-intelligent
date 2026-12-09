package ma.sirh.backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Optional;
import ma.sirh.backend.dto.CandidatePage;
import ma.sirh.backend.dto.CandidateProfile;
import ma.sirh.backend.dto.CandidateSummary;
import ma.sirh.backend.entity.Candidate;
import ma.sirh.backend.entity.CandidateEvent;
import ma.sirh.backend.entity.CandidateIdentitySource;
import ma.sirh.backend.entity.CandidateSkill;
import ma.sirh.backend.repository.CandidateRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;

class CandidateQueryServiceTest {

    private final CandidateRepository repository = mock(CandidateRepository.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final CandidateQueryService service = new CandidateQueryService(repository, jdbc, new ObjectMapper());

    private static CandidateEvent event(long id, String start, String title) {
        CandidateEvent e = new CandidateEvent();
        e.id = id;
        e.type = CandidateEvent.Type.EXPERIENCE;
        e.title = title;
        e.organization = "EMSI";
        e.startDate = start;
        e.endDate = "2025-12";
        e.description = "desc";
        e.evidence = "preuve";
        e.sourcePage = 1;
        e.sourceBlock = 2;
        return e;
    }

    private static Candidate candidate() {
        Candidate c = new Candidate();
        c.id = 1L;
        c.fullName = "Salma El Amrani";
        c.email = "salma@test.ma";
        c.phone = "0600000000";
        c.city = "Marrakech";

        CandidateIdentitySource proof = new CandidateIdentitySource();
        proof.fieldName = CandidateIdentitySource.FieldName.EMAIL;
        proof.evidence = "salma@test.ma";
        proof.sourcePage = 1;
        proof.sourceBlock = 0;
        c.identitySources.add(proof);

        CandidateSkill skill = new CandidateSkill();
        skill.name = "Java";
        skill.evidence = "Compétences : Java";
        skill.sourcePage = 2;
        skill.sourceBlock = 3;
        c.skills.add(skill);

        c.events.add(event(1, "2024-01", "Stage"));
        c.events.add(event(2, null, "Sans date"));
        c.events.add(event(3, "2023-05", "Projet"));
        c.events.add(event(4, "2024-01", "Mission"));
        return c;
    }

    @Test
    void list_mapsPageAndSortsById() {
        var summaries = List.of(new CandidateSummary(1L, "Salma El Amrani", "Marrakech", 2L));
        when(repository.findSummaries(any(Pageable.class)))
                .thenReturn(new PageImpl<>(summaries, PageRequest.of(0, 10), 25));

        CandidatePage page = service.list(0, 10);

        assertThat(page.content()).isEqualTo(summaries);
        assertThat(page.page()).isZero();
        assertThat(page.size()).isEqualTo(10);
        assertThat(page.totalElements()).isEqualTo(25);
        assertThat(page.totalPages()).isEqualTo(3);

        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
        verify(repository).findSummaries(captor.capture());
        assertThat(captor.getValue().getPageSize()).isEqualTo(10);
        assertThat(captor.getValue().getSort().getOrderFor("id").getDirection()).isEqualTo(Sort.Direction.ASC);
    }

    @Test
    void get_unknownCandidate_returnsNull() {
        when(repository.findById(anyLong())).thenReturn(Optional.empty());

        assertThat(service.get(99L)).isNull();
    }

    @Test
    void get_buildsProfile_withSortedEventsAndAnalysis() {
        when(repository.findById(1L)).thenReturn(Optional.of(candidate()));
        when(jdbc.queryForList(anyString(), eq(String.class), any())).thenReturn(List.of("{\"score\":90}"));

        CandidateProfile profile = service.get(1L);

        assertThat(profile.id()).isEqualTo(1L);
        assertThat(profile.name()).isEqualTo("Salma El Amrani");
        assertThat(profile.email()).isEqualTo("salma@test.ma");
        assertThat(profile.phone()).isEqualTo("0600000000");
        assertThat(profile.city()).isEqualTo("Marrakech");
        assertThat(profile.identitySources()).containsExactly(new CandidateProfile.IdentityProof(
                CandidateIdentitySource.FieldName.EMAIL, "salma@test.ma", 1, 0));
        assertThat(profile.skills()).containsExactly(new CandidateProfile.Skill("Java", "Compétences : Java", 2, 3));
        assertThat(profile.events()).extracting(CandidateProfile.Event::title)
                .containsExactly("Projet", "Stage", "Mission", "Sans date");
        assertThat(profile.analysis().get("score").asInt()).isEqualTo(90);
    }

    @Test
    void get_withoutAnalysis_hasNullAnalysis() {
        when(repository.findById(1L)).thenReturn(Optional.of(candidate()));
        when(jdbc.queryForList(anyString(), eq(String.class), any())).thenReturn(List.of());

        assertThat(service.get(1L).analysis()).isNull();
    }

    @Test
    void get_invalidStoredJson_throwsIllegalState() {
        when(repository.findById(1L)).thenReturn(Optional.of(candidate()));
        when(jdbc.queryForList(anyString(), eq(String.class), any())).thenReturn(List.of("not-json"));

        assertThatThrownBy(() -> service.get(1L))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Profil CV enregistré invalide");
    }
}