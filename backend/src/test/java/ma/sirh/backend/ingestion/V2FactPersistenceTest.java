package ma.sirh.backend.ingestion;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ma.sirh.backend.candidate.Candidate;
import ma.sirh.backend.candidate.CandidateQueryService;
import ma.sirh.backend.candidate.CandidateRepository;
import ma.sirh.backend.shared.EmbeddingContract;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
@AutoConfigureMockMvc
@org.springframework.security.test.context.support.WithMockUser(authorities = "SCOPE_conseiller")
class V2FactPersistenceTest {
    @Autowired CandidateImportService importer;
    @Autowired CandidateQueryService queries;
    @Autowired CandidateRepository repository;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    @Autowired MockMvc mvc;

    private ObjectNode loadFixture(String filename) throws IOException {
        String resource = "/fixtures/cv_v2/" + filename;
        try (InputStream stream = getClass().getResourceAsStream(resource)) {
            assertNotNull(stream, "Fixture missing: " + resource);
            ObjectNode root = (ObjectNode) mapper.readTree(stream);
            ArrayNode passages = (ArrayNode) root.path("passages");
            for (int i = 0; i < passages.size(); i++) {
                ObjectNode passage = (ObjectNode) passages.get(i);
                ArrayNode vec = passage.putArray("embedding");
                for (int d = 0; d < EmbeddingContract.DIMENSIONS; d++) {
                    vec.add(d == (i % EmbeddingContract.DIMENSIONS) ? 1.0 : 0.0);
                }
            }
            return root;
        }
    }

    private String uniqueHash(char prefix) {
        String raw = prefix + UUID.randomUUID().toString().replace("-", "")
                + UUID.randomUUID().toString().replace("-", "");
        return raw.substring(0, 64).toLowerCase();
    }

    @Test
    @Transactional
    void importsSalmaStep03FixtureAtomicallyAndVerifiesAllNormalizedTablesAndEndpoints() throws Exception {
        ObjectNode payload = loadFixture("fixture_salma_v2.json");
        for (JsonNode block : payload.path("blocks")) {
            if (block.path("id").asInt() == 3 || block.path("id").asInt() == 11) {
                ((ObjectNode) block).putArray("pages").add(2);
            }
        }
        UUID jobId = UUID.randomUUID();
        String hash = uniqueHash('1');

        Long id = importer.save(jobId, hash, payload);
        // Repeated import by same jobId is idempotent with zero duplicate facts.
        assertEquals(id, importer.save(jobId, hash, payload));

        // 1. Fact set metadata
        Map<String, Object> factSet = jdbc.queryForMap("SELECT * FROM cv_fact_sets WHERE candidate_id = ?", id);
        assertEquals("cv_v2.1", factSet.get("schema_version"));
        assertEquals("deepseek/deepseek-v4.1-flash-1214", factSet.get("extraction_model"));
        assertEquals("1", factSet.get("normalization_version"));
        assertEquals("1", factSet.get("rules_version"));
        assertEquals("1", factSet.get("projection_version"));
        assertEquals(64, factSet.get("source_fingerprint").toString().length());

        // 2. Marrakech residence, Casablanca internship workplace, Rabat education
        Map<String, Object> res = jdbc.queryForMap("SELECT * FROM cv_residences WHERE candidate_id = ?", id);
        assertEquals("marrakech", res.get("city_key"));
        assertEquals("MA", res.get("country_key"));
        assertEquals("/residence_city", res.get("city_pointer"));
        assertEquals(2, res.get("city_block_id"));

        Map<String, Object> exp = jdbc.queryForMap(
                "SELECT * FROM cv_activities WHERE candidate_id = ? AND activity_id = 'exp_s0'", id);
        assertEquals("experience", exp.get("activity_kind"));
        assertEquals("internship", exp.get("relationship"));
        assertEquals("casablanca", exp.get("work_city_key"));
        assertEquals("2025-06", exp.get("start_value"));
        assertEquals("2025-09", exp.get("end_value"));
        assertEquals("month", exp.get("start_precision"));
        assertEquals("2025-06-01", exp.get("start_earliest_day").toString());
        assertEquals("2025-06-30", exp.get("start_latest_day").toString());
        assertEquals("2025-09-01", exp.get("end_earliest_day").toString());
        assertEquals("2025-09-30", exp.get("end_latest_day").toString());

        Map<String, Object> edu = jdbc.queryForMap(
                "SELECT * FROM cv_education WHERE candidate_id = ? AND record_id = 'edu_s4_0'", id);
        assertEquals("École Exemple, Rabat", edu.get("institution_text"));

        // 3. Skills: Docker declaration-only; Java has declared + internship + project evidence
        List<String> dockerContexts = jdbc.queryForList(
                "SELECT context FROM cv_skill_occurrences WHERE candidate_id = ? AND canonical_key = 'docker'",
                String.class, id);
        assertEquals(List.of("declared_skill"), dockerContexts);

        List<String> javaContexts = jdbc.queryForList(
                "SELECT context FROM cv_skill_occurrences WHERE candidate_id = ? AND canonical_key = 'java' ORDER BY context",
                String.class, id);
        assertEquals(List.of("declared_skill", "internship", "project"), javaContexts);

        // 4. Languages: French "Courant" has NULL CEFR; English keeps B2
        Map<String, Object> fr = jdbc.queryForMap(
                "SELECT * FROM cv_languages WHERE candidate_id = ? AND language_code = 'fr'", id);
        assertNull(fr.get("cefr_level"));
        assertEquals("Courant", fr.get("descriptive_level"));
        Map<String, Object> en = jdbc.queryForMap(
                "SELECT * FROM cv_languages WHERE candidate_id = ? AND language_code = 'en'", id);
        assertEquals("B2", en.get("cefr_level"));

        // 5. Roles: declared title + derived retrieval signals
        Integer derivedSignals = jdbc.queryForObject(
                "SELECT count(*) FROM cv_roles WHERE candidate_id = ? AND origin = 'derived_signal'",
                Integer.class, id);
        assertEquals(3, derivedSignals);

        // 6. Candidate listing & detail HTTP endpoints work cleanly without legacy tables
        mvc.perform(get("/api/candidates?page=0&size=20")).andExpect(status().isOk());
        mvc.perform(get("/api/candidates/" + id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Salma Exemple"))
                .andExpect(jsonPath("$.city").value("Marrakech"))
                .andExpect(jsonPath("$.identitySources[?(@.fieldName == 'FULL_NAME')].sourceBlock").value(1))
                .andExpect(jsonPath("$.identitySources[?(@.fieldName == 'EMAIL')].sourcePage").value(2))
                .andExpect(jsonPath("$.identitySources[?(@.fieldName == 'PHONE')]").isEmpty())
                .andExpect(jsonPath("$.analysis.block_pages['11'][0]").value(2))
                .andExpect(jsonPath("$.analysis.draft.sections[4].block_ids[0]").value(11))
                .andExpect(jsonPath("$.analysis.normalized.version").value("1"));
    }

    @Test
    @Transactional
    void multijobCounterexampleCoexistenceAndConstraints() throws Exception {
        Long multiId = importer.save(UUID.randomUUID(), uniqueHash('2'), loadFixture("fixture_multijob_v2.json"));
        Long counterId = importer.save(UUID.randomUUID(), uniqueHash('3'), loadFixture("fixture_counterexample_v2.json"));

        // Both candidates use local activity ID 'exp_s0' and coexist cleanly.
        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM cv_activities WHERE candidate_id = ? AND activity_id = 'exp_s0'",
                Integer.class, multiId));
        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM cv_activities WHERE candidate_id = ? AND activity_id = 'exp_s0'",
                Integer.class, counterId));

        // Counterexample: 3-year unrelated Python job + Java academic project -> 0 Java employment rows!
        Integer javaEmpRows = jdbc.queryForObject(
                """
                SELECT count(*) FROM cv_skill_occurrences o
                JOIN cv_activities a ON a.candidate_id = o.candidate_id AND a.activity_id = o.activity_id
                WHERE o.candidate_id = ? AND o.canonical_key = 'java' AND a.relationship = 'employment'
                """,
                Integer.class, counterId);
        assertEquals(0, javaEmpRows);

        Integer javaProjRows = jdbc.queryForObject(
                """
                SELECT count(*) FROM cv_skill_occurrences o
                JOIN cv_activities a ON a.candidate_id = o.candidate_id AND a.activity_id = o.activity_id
                WHERE o.candidate_id = ? AND o.canonical_key = 'java' AND a.activity_kind = 'project'
                """,
                Integer.class, counterId);
        assertEquals(1, javaProjRows);

        // Multi-job: overlapping jobs keep separate intervals; ongoing keeps end_state='ongoing' and NULL end days!
        Map<String, Object> ongoing = jdbc.queryForMap(
                "SELECT * FROM cv_activities WHERE candidate_id = ? AND activity_id = 'exp_s1'", multiId);
        assertEquals("ongoing", ongoing.get("end_state"));
        assertNull(ongoing.get("end_earliest_day"));
        assertNull(ongoing.get("end_latest_day"));

        // Year-only project keeps Jan 1..Dec 31 bounds with precision='year'.
        Map<String, Object> yrProj = jdbc.queryForMap(
                "SELECT * FROM cv_activities WHERE candidate_id = ? AND activity_id = 'proj_s2'", multiId);
        assertEquals("year", yrProj.get("start_precision"));
        assertEquals("2020-01-01", yrProj.get("start_earliest_day").toString());
        assertEquals("2020-12-31", yrProj.get("start_latest_day").toString());

        // Conflicting language proficiency (B1 + C1) preserved with has_conflict=true.
        List<String> cefrs = jdbc.queryForList(
                "SELECT cefr_level FROM cv_languages WHERE candidate_id = ? AND language_code = 'en' AND has_conflict = true ORDER BY cefr_level",
                String.class, multiId);
        assertEquals(List.of("B1", "C1"), cefrs);

        // Unknown skill & non-developer title survive.
        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM cv_skill_facts WHERE candidate_id = ? AND canonical_key = 'raw:proprietarytool-x'",
                Integer.class, multiId));
        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM cv_roles WHERE candidate_id = ? AND origin = 'declared_title' AND normalized_text = 'Comptable Senior'",
                Integer.class, counterId));

        // Database constraints reject null-safe duplicate declared skills, wrong activity_kind, and cross-candidate activity refs!
        assertConstraintViolation("sp_dup_declared", () -> jdbc.update(
                """
                INSERT INTO cv_skill_occurrences(
                    candidate_id, canonical_key, context, activity_id, activity_kind, evidence_pointer, evidence_block_id
                ) VALUES (?, 'docker', 'declared_skill', NULL, NULL, '/sections/3/declared_skills/0', 7)
                """,
                multiId));
        assertConstraintViolation("sp_wrong_kind", () -> jdbc.update(
                """
                INSERT INTO cv_skill_occurrences(
                    candidate_id, canonical_key, context, activity_id, activity_kind, evidence_pointer, evidence_block_id
                ) VALUES (?, 'java', 'project', 'exp_s0', 'project', '/sections/0/experience/technologies/0', 4)
                """,
                multiId));
        assertConstraintViolation("sp_cross_cand", () -> jdbc.update(
                """
                INSERT INTO cv_skill_occurrences(
                    candidate_id, canonical_key, context, activity_id, activity_kind, evidence_pointer, evidence_block_id
                ) VALUES (?, 'java', 'project', 'proj_s1', 'project', '/sections/0/experience/technologies/0', 4)
                """,
                multiId));
    }

    private void assertConstraintViolation(String savepoint, Runnable insert) {
        jdbc.execute("SAVEPOINT " + savepoint);
        try {
            assertThrows(DataIntegrityViolationException.class, insert::run);
        } finally {
            jdbc.execute("ROLLBACK TO SAVEPOINT " + savepoint);
            jdbc.execute("RELEASE SAVEPOINT " + savepoint);
        }
    }

    @Test
    @Transactional
    void rejectsMissingNormalizedV2UnapprovedResidenceAndInvalidPointers() throws Exception {
        // 1. V2 payload missing 'normalized' is rejected (never silently treated as V1!).
        ObjectNode missingNorm = loadFixture("fixture_salma_v2.json");
        ((ObjectNode) missingNorm.path("profile").path("extraction_v2")).remove("normalized");
        assertThrows(IllegalArgumentException.class,
                () -> importer.save(UUID.randomUUID(), uniqueHash('4'), missingNorm));

        // 2. Unapproved residence (profile.location is null, but normalized.residence is populated) rejected!
        ObjectNode unapprovedRes = loadFixture("fixture_salma_v2.json");
        ((ObjectNode) unapprovedRes.path("profile")).putNull("location");
        assertThrows(IllegalArgumentException.class,
                () -> importer.save(UUID.randomUUID(), uniqueHash('5'), unapprovedRes));

        // 3. Invalid evidence pointer rejected!
        ObjectNode badPtr = loadFixture("fixture_salma_v2.json");
        ((ObjectNode) badPtr.path("profile").path("extraction_v2").path("normalized")
                .path("skills").get(0).path("occurrences").get(0).path("evidence_ref"))
                .put("json_pointer", "/sections/99/nonexistent");
        assertThrows(IllegalArgumentException.class,
                () -> importer.save(UUID.randomUUID(), uniqueHash('6'), badPtr));
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void partialWriteFailureRollsBackCompletelyAndCascadeDeletesAndV1ReimportWorks() throws Exception {
        // 1. Force failure after candidates, cv_analyses, cv_passages, cv_fact_sets, and cv_activities writes:
        //    corrupt a skill occurrence to point to a nonexistent activity_id.
        ObjectNode failing = loadFixture("fixture_salma_v2.json");
        ((ObjectNode) failing.path("profile").path("extraction_v2").path("normalized")
                .path("skills").get(1).path("occurrences").get(1))
                .put("activity_id", "exp_nonexistent");
        String rollbackHash = uniqueHash('7');

        assertThrows(IllegalArgumentException.class,
                () -> importer.save(UUID.randomUUID(), rollbackHash, failing));

        // Verify from outside transaction: ZERO committed rows anywhere!
        assertEquals(0, jdbc.queryForObject(
                "SELECT count(*) FROM candidates WHERE pdf_sha256 = ?", Integer.class, rollbackHash));
        assertTrue(repository.findByPdfSha256(rollbackHash).isEmpty());

        // 2. Retry with valid payload and SAME hash succeeds cleanly!
        Long committedId = importer.save(UUID.randomUUID(), rollbackHash, loadFixture("fixture_salma_v2.json"));
        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM cv_fact_sets WHERE candidate_id = ?", Integer.class, committedId));

        // 3. Seed a synthetic V1 candidate with a separate hash, verify V1 basic import works,
        //    delete V1 via scoped cleanup, then re-import exact same bytes as V2 + verify dedup!
        String v1Hash = uniqueHash('8');
        ObjectNode v1Payload = loadFixture("fixture_salma_v2.json");
        ((ObjectNode) v1Payload.path("profile")).remove("extraction_v2");
        Long v1Id = importer.save(UUID.randomUUID(), v1Hash, v1Payload);
        assertEquals(0, jdbc.queryForObject(
                "SELECT count(*) FROM cv_fact_sets WHERE candidate_id = ?", Integer.class, v1Id));

        int deleted = jdbc.update(
                "DELETE FROM candidates WHERE id IN (SELECT candidate_id FROM cv_analyses WHERE NOT jsonb_exists(profile, 'extraction_v2')) AND pdf_sha256 = ?",
                v1Hash);
        assertEquals(1, deleted);
        assertTrue(repository.findByPdfSha256(v1Hash).isEmpty());

        Long v2ReimportedId = importer.save(UUID.randomUUID(), v1Hash, loadFixture("fixture_salma_v2.json"));
        assertNotEquals(v1Id, v2ReimportedId);
        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM cv_fact_sets WHERE candidate_id = ?", Integer.class, v2ReimportedId));
        assertEquals(v2ReimportedId, repository.findByPdfSha256(v1Hash).orElseThrow().id);

        // 4. Cascade delete one synthetic candidate without affecting the other!
        jdbc.update("DELETE FROM candidates WHERE id = ?", committedId);
        assertEquals(0, jdbc.queryForObject(
                "SELECT count(*) FROM cv_fact_sets WHERE candidate_id = ?", Integer.class, committedId));
        assertEquals(0, jdbc.queryForObject(
                "SELECT count(*) FROM cv_skill_occurrences WHERE candidate_id = ?", Integer.class, committedId));
        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM cv_fact_sets WHERE candidate_id = ?", Integer.class, v2ReimportedId));

        // Cleanup remaining synthetic test row from non-transactional test
        jdbc.update("DELETE FROM candidates WHERE id = ?", v2ReimportedId);
    }
}
