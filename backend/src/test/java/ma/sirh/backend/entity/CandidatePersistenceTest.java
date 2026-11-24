package ma.sirh.backend.entity;

import jakarta.persistence.EntityManager;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.UUID;
import ma.sirh.backend.service.CandidateImportService;
import ma.sirh.backend.service.CandidateQueryService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
    "spring.autoconfigure.exclude=",
    "spring.config.import=optional:file:../.env[.properties]",
    "spring.datasource.url=${CANDIDATE_TEST_DATABASE_URL:jdbc:postgresql://127.0.0.1:5434/sirh_candidates_test}",
    "spring.datasource.username=sirh",
    "spring.datasource.password=${POSTGRES_PASSWORD}",
    "spring.jpa.hibernate.ddl-auto=validate"
})
@AutoConfigureMockMvc
@org.springframework.security.test.context.support.WithMockUser(authorities = "SCOPE_conseiller")
class CandidatePersistenceTest {
    @Autowired MockMvc mvc;
    @Autowired EntityManager entityManager;
    @Autowired TransactionTemplate transactions;
    @Autowired JdbcTemplate jdbc;
    @Autowired CandidateImportService importer;
    @Autowired CandidateQueryService query;
    @Autowired ObjectMapper mapper;

    @Test void migrationAndRelations() {
        assertEquals(6, jdbc.queryForObject("SELECT max(version::integer) FROM flyway_schema_history WHERE success", Integer.class));
        Long id = transactions.execute(status -> {
            Candidate candidate = new Candidate();
            candidate.fullName = "Test Candidate";
            CandidateEvent event = new CandidateEvent();
            event.candidate = candidate;
            event.type = CandidateEvent.Type.EDUCATION;
            event.title = "Licence";
            event.startDate = "2021";
            event.endDate = "2024-06";
            event.evidence = "Licence 2021-2024";
            event.sourcePage = 1;
            event.sourceBlock = 0;
            candidate.events.add(event);
            CandidateSkill skill = new CandidateSkill();
            skill.candidate = candidate;
            skill.name = "Java";
            skill.evidence = "Java";
            skill.sourcePage = 1;
            skill.sourceBlock = 1;
            candidate.skills.add(skill);
            CandidateIdentitySource source = new CandidateIdentitySource();
            source.candidate = candidate;
            source.fieldName = CandidateIdentitySource.FieldName.FULL_NAME;
            source.evidence = "Test Candidate";
            source.sourcePage = 1;
            source.sourceBlock = 0;
            candidate.identitySources.add(source);
            entityManager.persist(candidate);
            entityManager.flush();
            return candidate.id;
        });
        try {
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM candidate_events WHERE candidate_id = ?", Integer.class, id));
            assertEquals("2024-06", jdbc.queryForObject("SELECT end_date FROM candidate_events WHERE candidate_id = ?", String.class, id));
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM candidate_skills WHERE candidate_id = ?", Integer.class, id));
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM candidate_identity_sources WHERE candidate_id = ?", Integer.class, id));
        } finally {
            transactions.executeWithoutResult(status -> entityManager.remove(entityManager.find(Candidate.class, id)));
        }
    }

    @Test void importIsIdempotentAndAtomic() throws Exception {
        String valid = """
            {"extraction":{"identity":{"name":"Test Candidate","email":null,"phone":null,"location":null},
            "education":[{"title":"Licence","organization":null,"start_date":"2021","end_date":"2024-06","description":null}],
            "internships":[],"experience":[],"projects":[],"certifications":[],"skills":["Java"]},
            "identity_sources":{"name":{"page":1,"block":0,"evidence":"Test Candidate"}},
            "event_sources":{"education":[{"page":1,"block":1,"evidence":"Licence 2021 Java"}],"internships":[],"experience":[],"projects":[],"certifications":[]},
            "text_blocks":[{"page":1,"block":0,"text":"Test Candidate"},{"page":1,"block":1,"text":"Licence 2021 Java"}]}
            """;
        UUID jobId = UUID.randomUUID();
        long id = importer.save(jobId, mapper.readTree(valid));
        try {
            assertEquals(id, importer.save(jobId, mapper.readTree(valid)));
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM candidates WHERE job_id = ?", Integer.class, jobId));
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM candidate_events WHERE candidate_id = ?", Integer.class, id));
            UUID failedId = UUID.randomUUID();
            String invalid = valid.replace("2024-06", "2024-99");
            assertThrows(Exception.class, () -> importer.save(failedId, mapper.readTree(invalid)));
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM candidates WHERE job_id = ?", Integer.class, failedId));
        } finally {
            transactions.executeWithoutResult(status -> entityManager.remove(entityManager.find(Candidate.class, id)));
        }
    }

    @Test void importPreservesThreeOverlappingInternshipsAndThirteenEvents() throws Exception {
        String[][] rows = {
            {"education", "Diplôme A", "2017-09", "2018-06"},
            {"education", "Diplôme B", "2018-09", "2020-06"},
            {"education", "Diplôme C", "2020-09", "2022-06"},
            {"internships", "Stage d'initiation", "2019-04", "2019-06"},
            {"internships", "Stage de développement web", "2020-03", "2020-06"},
            {"internships", "Stage de fin d'études Backend Java", "2022-02", "2022-06"},
            {"experience", "Emploi A", "2022-07", "2022-12"},
            {"experience", "Emploi B", "2023-01", "2023-12"},
            {"experience", "Emploi C", "2024-01", "2024-12"},
            {"projects", "Projet A", "2021-01", "2021-03"},
            {"projects", "Projet B", "2021-09", "2021-12"},
            {"certifications", "Certificat A", "2023-03", "2023-03"},
            {"certifications", "Certificat B", "2024-05", "2024-05"}
        };
        ObjectNode response = mapper.createObjectNode();
        ObjectNode extraction = response.putObject("extraction");
        extraction.putObject("identity");
        extraction.putArray("skills");
        response.putObject("identity_sources");
        ObjectNode sources = response.putObject("event_sources");
        var blocks = response.putArray("text_blocks");
        for (String field : new String[]{"education", "internships", "experience", "projects", "certifications"}) {
            var entries = extraction.putArray(field);
            var proofs = sources.putArray(field);
            for (int i = 0; i < rows.length; i++) {
                String[] row = rows[i];
                if (!field.equals(row[0])) continue;
                entries.addObject().put("title", row[1]).put("start_date", row[2]).put("end_date", row[3]);
                String evidence = row[1] + " " + row[2] + " " + row[3];
                blocks.addObject().put("page", i < 8 ? 1 : 2).put("block", i).put("text", evidence);
                proofs.addObject().put("page", i < 8 ? 1 : 2).put("block", i).put("evidence", evidence);
            }
        }
        UUID jobId = UUID.randomUUID();
        long id = importer.save(jobId, response);
        try {
            assertEquals(id, importer.save(jobId, response));
            var events = query.get(id).events();
            assertEquals(13, events.size());
            assertEquals(3, events.stream().filter(event -> event.type() == CandidateEvent.Type.INTERNSHIP).count());
            assertEquals("2019-04", events.stream().filter(event -> event.title().equals("Stage d'initiation"))
                    .findFirst().orElseThrow().startDate());
            for (int i = 1; i < events.size(); i++)
                assertTrue(events.get(i - 1).startDate().compareTo(events.get(i).startDate()) <= 0);
            assertEquals(13, jdbc.queryForObject("SELECT count(*) FROM candidate_events WHERE candidate_id = ?", Integer.class, id));
        } finally {
            transactions.executeWithoutResult(status -> entityManager.remove(entityManager.find(Candidate.class, id)));
        }
    }

    @Test void candidateApiReadsPostgresAndPreservesChronology() throws Exception {
        Long id = transactions.execute(status -> {
            Candidate candidate = new Candidate();
            candidate.fullName = "Chronologie";
            candidate.city = "Rabat";
            for (String date : new String[]{null, "2024-06", "2021"}) {
                CandidateEvent event = new CandidateEvent();
                event.candidate = candidate;
                event.type = CandidateEvent.Type.PROJECT;
                event.title = "Projet " + date;
                event.startDate = date;
                event.description = "Description";
                event.evidence = "Preuve";
                event.sourcePage = 1;
                event.sourceBlock = 0;
                candidate.events.add(event);
            }
            entityManager.persist(candidate);
            entityManager.flush();
            return candidate.id;
        });
        try {
            var list = mapper.readTree(mvc.perform(get("/api/candidates").param("size", "100"))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            boolean found = false;
            for (var row : list.get("content")) {
                if (row.get("id").asLong() == id) {
                    found = true;
                    assertEquals(3, row.get("eventCount").asInt());
                }
            }
            assertTrue(found);
            var profile = mapper.readTree(mvc.perform(get("/api/candidates/{id}", id))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            assertEquals("2021", profile.get("events").get(0).get("startDate").asText());
            assertEquals("2024-06", profile.get("events").get(1).get("startDate").asText());
            assertTrue(profile.get("events").get(2).get("startDate").isNull());
            assertEquals("Preuve", profile.get("events").get(0).get("evidence").asText());
            mvc.perform(get("/api/candidates/{id}", -1)).andExpect(status().isNotFound());
        } finally {
            transactions.executeWithoutResult(status -> entityManager.remove(entityManager.find(Candidate.class, id)));
        }
    }
}
