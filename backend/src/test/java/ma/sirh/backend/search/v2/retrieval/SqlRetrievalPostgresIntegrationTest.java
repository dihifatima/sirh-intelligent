package ma.sirh.backend.search.v2.retrieval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import ma.sirh.backend.ingestion.CandidateImportService;
import ma.sirh.backend.search.CandidateSearchRequest;
import ma.sirh.backend.search.CandidateSearchService;
import ma.sirh.backend.search.v2.planning.SearchPlanV2;
import ma.sirh.backend.search.v2.planning.SearchPlanV2Client;
import ma.sirh.backend.shared.CvFactProjection;
import ma.sirh.backend.shared.EmbeddingContract;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;

import static ma.sirh.backend.search.v2.retrieval.EvidenceState.CONTRADICTED;
import static ma.sirh.backend.search.v2.retrieval.EvidenceState.SUPPORTED;
import static ma.sirh.backend.search.v2.retrieval.EvidenceState.UNKNOWN;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Real PostgreSQL 16 + pgvector + Flyway V9 integration tests covering all
 * database-backed STEP 06 acceptance cases (SQL04-SQL36), the worked Q01 anchor
 * query end-to-end with MockRestServiceServer, and EXPLAIN (ANALYZE, BUFFERS).
 */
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
class SqlRetrievalPostgresIntegrationTest {
    private static final LocalDate AS_OF = LocalDate.of(2025, 1, 1);

    @Autowired SqlRetrievalCoordinator coordinator;
    @Autowired SqlPlanCompiler compiler;
    @Autowired SqlRetrievalRepository repository;
    @Autowired CandidateImportService importer;
    @Autowired CandidateSearchService legacyKeywordSearch;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;

    // -----------------------------------------------------------------------
    // Synthetic seeding helpers (test-only; never touch developer's sirh DB)
    // -----------------------------------------------------------------------

    private String uniqueHash(char prefix) {
        String raw = prefix + UUID.randomUUID().toString().replace("-", "")
                + UUID.randomUUID().toString().replace("-", "");
        return raw.substring(0, 64).toLowerCase();
    }

    private long seedCandidateWithFacts(String name, String projectionVersion, String issuesJson) {
        long cid = jdbc.queryForObject(
                "INSERT INTO candidates(job_id, pdf_sha256, full_name) VALUES (?, ?, ?) RETURNING id",
                Long.class, UUID.randomUUID(), uniqueHash('a'), name);
        jdbc.update(
                """
                INSERT INTO cv_analyses(candidate_id, profile, blocks, embedding_model, embedding_dimensions)
                VALUES (?, '{"sections":[]}'::jsonb, '[]'::jsonb, 'qwen/qwen3-embedding-8b', 4096)
                """,
                cid);
        if (projectionVersion != null) {
            jdbc.update(
                    """
                    INSERT INTO cv_fact_sets(
                        candidate_id, schema_version, extraction_model,
                        normalization_version, rules_version, projection_version,
                        source_fingerprint, issues
                    ) VALUES (?, ?, 'deepseek/deepseek-v4.1-flash-1214', ?, ?, ?, ?, CAST(? AS jsonb))
                    """,
                    cid,
                    CvFactProjection.SUPPORTED_SCHEMA_VERSION,
                    CvFactProjection.SUPPORTED_NORMALIZATION_VERSION,
                    CvFactProjection.SUPPORTED_RULES_VERSION,
                    projectionVersion,
                    uniqueHash('f'),
                    issuesJson == null ? "[]" : issuesJson);
        }
        return cid;
    }

    private long seedCandidate(String name) {
        return seedCandidateWithFacts(name, CvFactProjection.PROJECTION_VERSION, "[]");
    }

    private void addResidence(long cid, String cityKey, String cityDisplay) {
        jdbc.update(
                """
                INSERT INTO cv_residences(candidate_id, city_key, city_display, city_pointer, city_block_id)
                VALUES (?, ?, ?, '/residence_city', 1)
                """,
                cid, cityKey, cityDisplay);
    }

    private void addRoleTitle(long cid, String recordId, String normalizedText, String roleFamily) {
        jdbc.update(
                """
                INSERT INTO cv_roles(
                    candidate_id, record_id, origin, role_key, normalized_text,
                    role_family, rule_id, assertion_level, evidence_pointer, evidence_block_id
                ) VALUES (?, ?, 'declared_title', ?, ?, ?, NULL, 'declared', '/declared_titles/0', 1)
                """,
                cid, recordId, normalizedText.toLowerCase(), normalizedText, roleFamily);
    }

    private void addRoleSignal(long cid, String recordId, String signalKey, String ruleId) {
        jdbc.update(
                """
                INSERT INTO cv_roles(
                    candidate_id, record_id, origin, role_key, normalized_text,
                    role_family, rule_id, assertion_level, evidence_pointer, evidence_block_id
                ) VALUES (?, ?, 'derived_signal', ?, NULL, NULL, ?, 'retrieval_signal_only', '/declared_titles/0', 1)
                """,
                cid, recordId, signalKey, ruleId);
    }

    private void addExperience(
            long cid, String actId, int secIdx, String relationship, String workCityKey,
            String dateStatus, String startState, String startVal, String startPrec, LocalDate sEarly, LocalDate sLate,
            String endState, String endVal, String endPrec, LocalDate eEarly, LocalDate eLate) {
        jdbc.update(
                """
                INSERT INTO cv_activities(
                    candidate_id, activity_id, section_index, activity_kind, relationship, work_city_key,
                    date_range_status, start_state, start_value, start_precision, start_earliest_day, start_latest_day,
                    end_state, end_value, end_precision, end_earliest_day, end_latest_day
                ) VALUES (?, ?, ?, 'experience', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                cid, actId, secIdx, relationship, workCityKey,
                dateStatus, startState, startVal, startPrec,
                sEarly == null ? null : Date.valueOf(sEarly),
                sLate == null ? null : Date.valueOf(sLate),
                endState, endVal, endPrec,
                eEarly == null ? null : Date.valueOf(eEarly),
                eLate == null ? null : Date.valueOf(eLate));
    }

    private void addProject(long cid, String actId, int secIdx, String category) {
        jdbc.update(
                """
                INSERT INTO cv_activities(
                    candidate_id, activity_id, section_index, activity_kind, project_category,
                    date_range_status, start_state, end_state
                ) VALUES (?, ?, ?, 'project', ?, 'incomplete', 'unknown', 'unknown')
                """,
                cid, actId, secIdx, category);
    }

    private void addSkillFact(long cid, String canonicalKey, String displayName, boolean declared) {
        jdbc.update(
                """
                INSERT INTO cv_skill_facts(candidate_id, canonical_key, display_name, known_alias, declared, needs_review)
                VALUES (?, ?, ?, ?, ?, FALSE)
                ON CONFLICT (candidate_id, canonical_key) DO NOTHING
                """,
                cid, canonicalKey, displayName, !canonicalKey.startsWith("raw:"), declared);
    }

    private void addSkillOcc(
            long cid, String canonicalKey, String displayName, String context,
            String activityId, String activityKind, String ptr, boolean needsReview, String claimFlag) {
        addSkillFact(cid, canonicalKey, displayName, "declared_skill".equals(context));
        jdbc.update(
                """
                INSERT INTO cv_skill_occurrences(
                    candidate_id, canonical_key, context, activity_id, activity_kind,
                    evidence_pointer, evidence_block_id, needs_review, claim_flag
                ) VALUES (?, ?, ?, ?, ?, ?, 1, ?, ?)
                """,
                cid, canonicalKey, context, activityId, activityKind, ptr, needsReview, claimFlag);
    }

    private void addLanguage(long cid, String occId, String code, String display, String cefr, String desc, boolean conflict) {
        jdbc.update(
                """
                INSERT INTO cv_languages(
                    candidate_id, occurrence_id, language_code, display_name, known_code,
                    cefr_level, descriptive_level, has_conflict, name_pointer, name_block_id
                ) VALUES (?, ?, ?, ?, TRUE, ?, ?, ?, '/sections/0/languages/0/name', 1)
                """,
                cid, occId, code, display, cefr, desc, conflict);
    }

    private void addEducation(long cid, String recId, int secIdx, String qualLabel, String institution) {
        jdbc.update(
                """
                INSERT INTO cv_education(candidate_id, record_id, section_index, qualification_label, institution_text)
                VALUES (?, ?, ?, ?, ?)
                """,
                cid, recId, secIdx, qualLabel, institution);
    }

    private void addCertification(long cid, String recId, int secIdx, String label, String issuer) {
        jdbc.update(
                """
                INSERT INTO cv_certifications(candidate_id, record_id, section_index, label, issuer_text)
                VALUES (?, ?, ?, ?, ?)
                """,
                cid, recId, secIdx, label, issuer);
    }

    private long importStep04Fixture(String filename) throws IOException {
        try (InputStream stream = getClass().getResourceAsStream("/fixtures/cv_v2/" + filename)) {
            assertNotNull(stream, "Missing Step 04 fixture: " + filename);
            ObjectNode root = (ObjectNode) mapper.readTree(stream);
            ArrayNode passages = (ArrayNode) root.path("passages");
            for (int i = 0; i < passages.size(); i++) {
                ObjectNode passage = (ObjectNode) passages.get(i);
                ArrayNode vec = passage.putArray("embedding");
                for (int d = 0; d < EmbeddingContract.DIMENSIONS; d++) {
                    vec.add(d == (i % EmbeddingContract.DIMENSIONS) ? 1.0 : 0.0);
                }
            }
            return importer.save(UUID.randomUUID(), uniqueHash('c'), root);
        }
    }

    private SearchPlanV2 loadStep05Fixture(String filename) throws IOException {
        try (InputStream stream = getClass().getResourceAsStream("/fixtures/search_v2/" + filename)) {
            assertNotNull(stream, "Missing Step 05 fixture: " + filename);
            return mapper.readValue(stream, SearchPlanV2.class);
        }
    }

    private static SearchPlanV2 planOf(
            String query,
            List<SearchPlanV2.CriterionGroup> req,
            List<SearchPlanV2.CriterionGroup> pref,
            List<SearchPlanV2.Atom> atoms,
            List<SearchPlanV2.SharedActivityConstraint> sa) {
        return new SearchPlanV2(
                "search_plan.v2", "deepseek/deepseek-v4.1-flash-1214", "2026-12-25.v1", "1", "fr", query,
                "ready", null, req, pref, atoms, sa, List.of());
    }

    private static SearchPlanV2.SourceSpan span(String query, String sub) {
        int start = query.indexOf(sub);
        assertTrue(start >= 0, "Span '" + sub + "' not in query '" + query + "'");
        int cpStart = query.codePointCount(0, start);
        int cpEnd = cpStart + sub.codePointCount(0, sub.length());
        return new SearchPlanV2.SourceSpan(sub, cpStart, cpEnd);
    }

    private static SearchPlanV2.Atom resAtom(String id, String query, String sub, String cityKey, String display) {
        return new SearchPlanV2.Atom(id, "residence", "positive", List.of(span(query, sub)),
                "approved_residence", "structured_only", "cv_residences",
                new SearchPlanV2.ResidenceCondition("residence", cityKey, display, null, null));
    }

    private static SearchPlanV2.Atom skillAtom(
            String id, String query, String sub, String key, String display,
            boolean allowDeclared, List<String> contexts, String polarity) {
        return new SearchPlanV2.Atom(id, "skill", polarity, List.of(span(query, sub)),
                allowDeclared ? "declared_skill" : "practical_activity",
                allowDeclared ? "structured_only" : "hybrid_structured_and_semantic",
                "cv_skill_occurrences",
                new SearchPlanV2.SkillCondition("skill", key, display, !key.startsWith("raw:"),
                        allowDeclared, contexts, null, null, false));
    }

    private static SearchPlanV2.Atom durAtom(
            String id, String query, String sub, String subjKey, String subjDisp,
            String comp, int months, List<String> rels, List<String> projCats) {
        return new SearchPlanV2.Atom(id, "experience_duration", "positive", List.of(span(query, sub)),
                rels.equals(List.of("employment")) && projCats.isEmpty() ? "professional_employment" : "specific_activity_scope",
                "structured_with_verification", "cv_activities",
                new SearchPlanV2.ExperienceDurationCondition(
                        "experience_duration", subjKey, subjDisp,
                        subjKey == null ? null : !subjKey.startsWith("raw:"),
                        comp, months, rels, projCats, true, "associated_activity_window"));
    }

    private static SqlRetrievalResult.CandidateRetrievalEntry findEntry(
            List<SqlRetrievalResult.CandidateRetrievalEntry> items, long cid) {
        return items.stream().filter(e -> e.candidateId() == cid).findFirst().orElse(null);
    }

    // -----------------------------------------------------------------------
    // 1. Anchor Query Q01 End-to-End with MockRestServiceServer + Real Postgres
    // -----------------------------------------------------------------------

    @Test
    void workedAnchorQueryQ01EndToEndViaStep05ClientAndRealPostgres() throws Exception {
        // Seed diverse cohort including Step 04 fixtures:
        long salmaId = importStep04Fixture("fixture_salma_v2.json"); // Marrakech, Full Stack (backend_compatible), internship Java, French Courant, Docker
        long counterId = importStep04Fixture("fixture_counterexample_v2.json"); // 3y Python job + Java academic project, no residence
        long idealJavaId = seedCandidate("Ideal Java Marrakech");
        addResidence(idealJavaId, "marrakech", "Marrakech");
        addRoleTitle(idealJavaId, "t1", "Développeur Backend", "backend");
        addRoleSignal(idealJavaId, "t1", "backend_compatible", "title.explicit_backend");
        addExperience(idealJavaId, "exp_1", 0, "employment", "marrakech",
                "bounded", "exact", "2022-01-01", "day", LocalDate.of(2022, 1, 1), LocalDate.of(2022, 1, 1),
                "exact", "2024-12-31", "day", LocalDate.of(2024, 12, 31), LocalDate.of(2024, 12, 31));
        addSkillOcc(idealJavaId, "java", "Java", "employment", "exp_1", "experience", "/s/0", false, null);
        addSkillOcc(idealJavaId, "docker", "Docker", "declared_skill", null, null, "/s/1", false, null);
        addLanguage(idealJavaId, "l1", "fr", "Français", "C1", null, false);

        long kotlinMarrakechId = seedCandidate("Kotlin Marrakech NoDocker");
        addResidence(kotlinMarrakechId, "marrakech", "Marrakech");
        addRoleSignal(kotlinMarrakechId, "t1", "backend_compatible", "title.full_stack_implies_backend_signal");
        addExperience(kotlinMarrakechId, "exp_1", 0, "employment", "marrakech",
                "bounded", "exact", "2022-01-01", "day", LocalDate.of(2022, 1, 1), LocalDate.of(2022, 1, 1),
                "exact", "2024-06-30", "day", LocalDate.of(2024, 6, 30), LocalDate.of(2024, 6, 30));
        addSkillOcc(kotlinMarrakechId, "raw:kotlin", "Kotlin", "employment", "exp_1", "experience", "/s/0", false, null);
        addLanguage(kotlinMarrakechId, "l1", "fr", "Français", "B2", null, false);

        long rabatContradictedId = seedCandidate("Rabat Contradicted");
        addResidence(rabatContradictedId, "rabat", "Rabat");
        addSkillOcc(rabatContradictedId, "java", "Java", "declared_skill", null, null, "/s/0", false, null);
        addLanguage(rabatContradictedId, "l1", "fr", "Français", "C2", null, false);

        long missingFactsId = seedCandidateWithFacts("No Fact Set", null, null);

        // Drive via real SearchPlanV2Client + MockRestServiceServer (1 planner call, 1 SQL statement).
        String q01Json;
        try (InputStream stream = getClass().getResourceAsStream("/fixtures/search_v2/plan_q01_opening_ready.json")) {
            assertNotNull(stream);
            q01Json = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        String query = mapper.readTree(q01Json).path("original_query").asText();
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://ai.test/prepare-search-v2"))
                .andRespond(withSuccess(q01Json, MediaType.APPLICATION_JSON));

        var localCoordinator = new SqlRetrievalCoordinator(new SearchPlanV2Client(builder.build(), mapper), compiler, repository);
        SqlRetrievalResult result = localCoordinator.planAndRetrieve(query, SqlRetrievalRequest.defaults(AS_OF));
        server.verify();

        assertEquals(SqlRetrievalResult.Status.EXECUTED, result.status());
        assertEquals(1, result.executedStatementCount());

        // Rabat resident is hard-contradicted on Marrakech residence -> excluded from BOTH buckets!
        assertNull(findEntry(result.sqlHits().items(), rabatContradictedId));
        assertNull(findEntry(result.unresolvedOnly().items(), rabatContradictedId));

        // Ideal Java (2 supported: Marrakech+Fr, 2 signaled: backend+Java36m, 1 pref: Docker) ranks #1 ahead of Kotlin (no Docker) and Salma!
        List<Long> hitIds = result.sqlHits().items().stream().map(SqlRetrievalResult.CandidateRetrievalEntry::candidateId).toList();
        assertEquals(List.of(idealJavaId, kotlinMarrakechId, salmaId), hitIds);

        var idealEntry = findEntry(result.sqlHits().items(), idealJavaId);
        assertEquals(2, idealEntry.supportedMandatoryGroups()); // g2 (Marrakech) + g4 (French C1)
        assertEquals(2, idealEntry.signaledViableMandatoryGroups()); // g1 (backend signal) + g3 (Java 36m SKILL_TIME_UNPROVEN)
        assertEquals(1, idealEntry.supportedPreferenceGroups()); // p1 (Docker)
        var r3Eval = idealEntry.atomEvaluations().stream().filter(a -> "r3".equals(a.atomId())).findFirst().orElseThrow();
        assertEquals(UNKNOWN, r3Eval.state());
        assertTrue(r3Eval.positiveSignal());
        assertEquals(SqlReasonCode.SKILL_TIME_UNPROVEN, r3Eval.reasonCode());
        assertEquals(36, r3Eval.durationMetrics().guaranteedMonths());

        // Counterexample (Python job + Java project, no Marrakech/backend/Fr) and No-Fact-Set remain discoverable in unresolvedOnly!
        List<Long> unresIds = result.unresolvedOnly().items().stream().map(SqlRetrievalResult.CandidateRetrievalEntry::candidateId).toList();
        assertTrue(unresIds.contains(counterId));
        assertTrue(unresIds.contains(missingFactsId));
        var counterEntry = findEntry(result.unresolvedOnly().items(), counterId);
        var counterJava = counterEntry.atomEvaluations().stream().filter(a -> "r3".equals(a.atomId())).findFirst().orElseThrow();
        assertTrue(counterJava.durationMetrics().qualifyingActivityIds().isEmpty());
        assertEquals(SqlReasonCode.WRONG_SCOPE, counterJava.reasonCode());
    }

    // -----------------------------------------------------------------------
    // 2. Location, Stale Facts, Roles (SQL04, SQL05, SQL06, SQL07, SQL08)
    // -----------------------------------------------------------------------

    @Test
    void sql04Sql05Sql06LocationDisjunctionOwnershipAndStaleFacts() {
        long rabatId = seedCandidate("Rabat");
        addResidence(rabatId, "rabat", "Rabat");
        long marrakechId = seedCandidate("Marrakech");
        addResidence(marrakechId, "marrakech", "Marrakech");
        long fesId = seedCandidate("Fes");
        addResidence(fesId, "fez", "Fès");
        long missingCityId = seedCandidate("Missing City");
        // SQL05: school in Rabat + employer in Marrakech, NO approved residence
        long workAndSchoolOnlyId = seedCandidate("SchoolAndWorkOnly");
        addEducation(workAndSchoolOnlyId, "ed1", 0, "Master", "École Rabat");
        addExperience(workAndSchoolOnlyId, "exp_1", 1, "employment", "marrakech",
                "bounded", "exact", "2022-01", "month", LocalDate.of(2022, 1, 1), LocalDate.of(2022, 1, 31),
                "exact", "2023-01", "month", LocalDate.of(2023, 1, 1), LocalDate.of(2023, 1, 31));
        // SQL06: stale projection, residence conflict issue, and no cv_fact_sets
        long staleId = seedCandidateWithFacts("Stale Fes", "0", "[]");
        addResidence(staleId, "fez", "Fès");
        long conflictId = seedCandidateWithFacts("Conflict Fes", "1", "[{\"code\":\"conflicting_residence\"}]");
        addResidence(conflictId, "fez", "Fès");
        long noFactsId = seedCandidateWithFacts("No Fact Set", null, null);

        String q = "Résidant à Rabat ou à Marrakech";
        SearchPlanV2 plan = planOf(q,
                List.of(new SearchPlanV2.CriterionGroup("g1", List.of(
                        new SearchPlanV2.Branch(List.of("r1")),
                        new SearchPlanV2.Branch(List.of("r2"))))),
                List.of(),
                List.of(
                        resAtom("r1", q, "Rabat", "rabat", "Rabat"),
                        resAtom("r2", q, "Marrakech", "marrakech", "Marrakech")),
                List.of());

        SqlRetrievalResult res = coordinator.retrieve(plan, SqlRetrievalRequest.defaults(AS_OF));
        List<Long> hits = res.sqlHits().items().stream().map(SqlRetrievalResult.CandidateRetrievalEntry::candidateId).toList();
        List<Long> unres = res.unresolvedOnly().items().stream().map(SqlRetrievalResult.CandidateRetrievalEntry::candidateId).toList();

        assertEquals(List.of(rabatId, marrakechId), hits);
        assertFalse(hits.contains(fesId) || unres.contains(fesId), "Reliable non-matching Fès is contradicted");
        assertTrue(unres.containsAll(List.of(missingCityId, workAndSchoolOnlyId, staleId, conflictId, noFactsId)));
        assertEquals(SqlReasonCode.STALE_FACTS, findEntry(res.unresolvedOnly().items(), staleId).atomEvaluations().get(0).reasonCode());
        assertEquals(SqlReasonCode.CONFLICT, findEntry(res.unresolvedOnly().items(), conflictId).atomEvaluations().get(0).reasonCode());
        assertEquals(SqlReasonCode.MISSING_FACTS, findEntry(res.unresolvedOnly().items(), noFactsId).atomEvaluations().get(0).reasonCode());
    }

    @Test
    void sql07AndSql08MixedRoleSignalVsExactDeclaredTitle() {
        long fullStackId = seedCandidate("Full Stack Only");
        addRoleTitle(fullStackId, "t1", "Développeur Full Stack", "full_stack");
        addRoleSignal(fullStackId, "t1", "backend_compatible", "title.full_stack_implies_backend_signal");

        long exactBackendId = seedCandidate("Exact Backend");
        addRoleTitle(exactBackendId, "t1", "Développeur Backend", "backend");
        addRoleSignal(exactBackendId, "t1", "backend_compatible", "title.explicit_backend");

        // SQL07: Practical backend capability -> signal only (UNKNOWN + positiveSignal=true), never final SUPPORTED!
        String qPrac = "Développeur backend";
        var pracAtom = new SearchPlanV2.Atom("r1", "role", "positive", List.of(span(qPrac, qPrac)),
                "practical_activity", "hybrid_structured_and_semantic", "cv_roles",
                new SearchPlanV2.RoleCondition("role", "Développeur backend", "backend",
                        "practical_capability", List.of("backend_compatible"), null, true));
        SqlRetrievalResult resPrac = coordinator.retrieve(
                planOf(qPrac, List.of(new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1"))))),
                        List.of(), List.of(pracAtom), List.of()),
                SqlRetrievalRequest.defaults(AS_OF));
        var fsEval = findEntry(resPrac.sqlHits().items(), fullStackId);
        assertNotNull(fsEval);
        assertEquals(UNKNOWN, fsEval.atomEvaluations().get(0).state());
        assertTrue(fsEval.atomEvaluations().get(0).positiveSignal());
        assertEquals(SqlReasonCode.ROLE_SIGNAL_ONLY, fsEval.atomEvaluations().get(0).reasonCode());

        // SQL08: Exact declared title -> derived signal alone CANNOT support!
        String qExact = "Intitulé exact : Développeur Backend";
        var exactAtom = new SearchPlanV2.Atom("r1", "role", "positive", List.of(span(qExact, "Développeur Backend")),
                "declared_title_exact", "structured_only", "cv_roles",
                new SearchPlanV2.RoleCondition("role", "Développeur Backend", "backend",
                        "exact_declared_title", List.of(), null, false));
        SqlRetrievalResult resExact = coordinator.retrieve(
                planOf(qExact, List.of(new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1"))))),
                        List.of(), List.of(exactAtom), List.of()),
                SqlRetrievalRequest.defaults(AS_OF));
        assertEquals(List.of(exactBackendId), resExact.sqlHits().items().stream().map(SqlRetrievalResult.CandidateRetrievalEntry::candidateId).toList());
        assertEquals(SUPPORTED, findEntry(resExact.sqlHits().items(), exactBackendId).atomEvaluations().get(0).state());
        assertNotNull(findEntry(resExact.unresolvedOnly().items(), fullStackId));
    }

    // -----------------------------------------------------------------------
    // 3. Boolean Branches, Contradicted Branch Isolation, Shared Activity (SQL09-SQL13)
    // -----------------------------------------------------------------------

    @Test
    void sql09Sql10AlternatePairsAndContradictedBranchDoesNotSupplySignal() throws Exception {
        long javaSpringId = seedCandidate("Java+Spring");
        addSkillOcc(javaSpringId, "java", "Java", "declared_skill", null, null, "/s/0", false, null);
        addSkillOcc(javaSpringId, "spring_boot", "Spring Boot", "declared_skill", null, null, "/s/1", false, null);

        long pythonDjangoId = seedCandidate("Python+Django");
        addSkillOcc(pythonDjangoId, "python", "Python", "declared_skill", null, null, "/s/0", false, null);
        addSkillOcc(pythonDjangoId, "django", "Django", "declared_skill", null, null, "/s/1", false, null);

        long javaDjangoId = seedCandidate("Java+Django");
        addSkillOcc(javaDjangoId, "java", "Java", "declared_skill", null, null, "/s/0", false, null);
        addSkillOcc(javaDjangoId, "django", "Django", "declared_skill", null, null, "/s/1", false, null);

        // SQL09 using actual golden Step 05 fixture Q05
        SearchPlanV2 q05 = loadStep05Fixture("plan_q05_boolean_branches_ready.json");
        SqlRetrievalResult r09 = coordinator.retrieve(q05, SqlRetrievalRequest.defaults(AS_OF));
        assertEquals(SUPPORTED, findEntry(r09.sqlHits().items(), javaSpringId).overallRequiredState());
        assertEquals(SUPPORTED, findEntry(r09.sqlHits().items(), pythonDjangoId).overallRequiredState());
        assertEquals(UNKNOWN, findEntry(r09.sqlHits().items(), javaDjangoId).overallRequiredState());
        assertEquals(0, findEntry(r09.sqlHits().items(), javaDjangoId).supportedMandatoryGroups());

        // SQL10: (Marrakech AND Java) OR (Docker AND Python) on Rabat candidate with ONLY Java!
        long rabatJavaOnlyId = seedCandidate("Rabat Java Only");
        addResidence(rabatJavaOnlyId, "rabat", "Rabat");
        addSkillOcc(rabatJavaOnlyId, "java", "Java", "declared_skill", null, null, "/s/0", false, null);

        String q10 = "Marrakech Java ou Docker Python";
        SearchPlanV2 plan10 = planOf(q10,
                List.of(new SearchPlanV2.CriterionGroup("g1", List.of(
                        new SearchPlanV2.Branch(List.of("r1", "r2")),
                        new SearchPlanV2.Branch(List.of("r3", "r4"))))),
                List.of(),
                List.of(
                        resAtom("r1", q10, "Marrakech", "marrakech", "Marrakech"),
                        skillAtom("r2", q10, "Java", "java", "Java", true, List.of("declared_skill"), "positive"),
                        skillAtom("r3", q10, "Docker", "docker", "Docker", true, List.of("declared_skill"), "positive"),
                        skillAtom("r4", q10, "Python", "python", "Python", true, List.of("declared_skill"), "positive")),
                List.of());
        SqlRetrievalResult r10 = coordinator.retrieve(plan10, SqlRetrievalRequest.defaults(AS_OF));
        // Contradicted branch 0 (Marrakech+Java) MUST NOT leak Java signal; candidate must be in unresolvedOnly!
        assertNull(findEntry(r10.sqlHits().items(), rabatJavaOnlyId));
        var entry10 = findEntry(r10.unresolvedOnly().items(), rabatJavaOnlyId);
        assertNotNull(entry10);
        assertEquals(List.of(CONTRADICTED, UNKNOWN), entry10.groupEvaluations().get(0).branchStates());
        assertEquals(UNKNOWN, entry10.overallRequiredState());
    }

    @Test
    void sql11Sql12Sql13SameProjectIndependentProjectsAndActivityOwnership() throws Exception {
        long separateProjId = seedCandidate("Separate Projects");
        addProject(separateProjId, "proj_a", 0, "academic");
        addProject(separateProjId, "proj_b", 1, "personal");
        addSkillOcc(separateProjId, "java", "Java", "project", "proj_a", "project", "/s/0", false, null);
        addSkillOcc(separateProjId, "spring_boot", "Spring Boot", "project", "proj_b", "project", "/s/1", false, null);

        long sameProjId = seedCandidate("Same Project");
        addProject(sameProjId, "proj_a", 0, "academic");
        addSkillOcc(sameProjId, "java", "Java", "project", "proj_a", "project", "/s/0", false, null);
        addSkillOcc(sameProjId, "spring_boot", "Spring Boot", "project", "proj_a", "project", "/s/1", false, null);

        // SQL11: golden Step 05 Q38 (same project required)
        SearchPlanV2 q38 = loadStep05Fixture("plan_q38_shared_activity_ready.json");
        SqlRetrievalResult r11 = coordinator.retrieve(q38, SqlRetrievalRequest.defaults(AS_OF));
        assertEquals(List.of(sameProjId), r11.sqlHits().items().stream().map(SqlRetrievalResult.CandidateRetrievalEntry::candidateId).toList());
        assertEquals(SUPPORTED, findEntry(r11.sqlHits().items(), sameProjId).overallRequiredState());
        assertEquals(List.of("proj_a"), findEntry(r11.sqlHits().items(), sameProjId).sharedActivityEvaluations().get(0).witnessActivityIds());
        var sepEntry = findEntry(r11.unresolvedOnly().items(), separateProjId);
        assertNotNull(sepEntry);
        assertEquals(SqlReasonCode.NO_SHARED_ACTIVITY, sepEntry.sharedActivityEvaluations().get(0).reasonCode());

        // SQL12: independent practical skills (no shared_activity_constraint) -> BOTH candidates supported!
        String q12 = "Java et Spring Boot";
        SearchPlanV2 plan12 = planOf(q12,
                List.of(
                        new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1")))),
                        new SearchPlanV2.CriterionGroup("g2", List.of(new SearchPlanV2.Branch(List.of("r2"))))),
                List.of(),
                List.of(
                        skillAtom("r1", q12, "Java", "java", "Java", false, List.of("project"), "positive"),
                        skillAtom("r2", q12, "Spring Boot", "spring_boot", "Spring Boot", false, List.of("project"), "positive")),
                List.of());
        SqlRetrievalResult r12 = coordinator.retrieve(plan12, SqlRetrievalRequest.defaults(AS_OF));
        assertEquals(SUPPORTED, findEntry(r12.sqlHits().items(), separateProjId).overallRequiredState());
        assertEquals(SUPPORTED, findEntry(r12.sqlHits().items(), sameProjId).overallRequiredState());

        // SQL13: Activity ownership isolation (same activity_id 'exp_1' across two candidates)
        long candA = seedCandidate("Cand A exp_1");
        addExperience(candA, "exp_1", 0, "employment", null,
                "bounded", "exact", "2022-01", "month", LocalDate.of(2022, 1, 1), LocalDate.of(2022, 1, 31),
                "exact", "2024-01", "month", LocalDate.of(2024, 1, 1), LocalDate.of(2024, 1, 31));
        long candB = seedCandidate("Cand B exp_1");
        addExperience(candB, "exp_1", 0, "employment", null,
                "bounded", "exact", "2022-01", "month", LocalDate.of(2022, 1, 1), LocalDate.of(2022, 1, 31),
                "exact", "2024-01", "month", LocalDate.of(2024, 1, 1), LocalDate.of(2024, 1, 31));
        addSkillOcc(candB, "java", "Java", "employment", "exp_1", "experience", "/s/0", false, null);

        String q13 = "Java emploi";
        SearchPlanV2 plan13 = planOf(q13,
                List.of(new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1"))))),
                List.of(),
                List.of(skillAtom("r1", q13, "Java", "java", "Java", false, List.of("employment"), "positive")),
                List.of());
        SqlRetrievalResult r13 = coordinator.retrieve(plan13, SqlRetrievalRequest.defaults(AS_OF));
        assertNotNull(findEntry(r13.sqlHits().items(), candB));
        assertNull(findEntry(r13.sqlHits().items(), candA));
    }

    // -----------------------------------------------------------------------
    // 4. Scopes & Exact Step 03 Duration Parity (SQL14-SQL23)
    // -----------------------------------------------------------------------

    @Test
    void sql14Sql15Sql16Sql17ScopesCounterexampleAndNoDurationPooling() throws Exception {
        // SQL14: Docker declared only -> generic Docker supported; Docker employment unestablished
        long dockerDeclId = seedCandidate("Docker Declared");
        addSkillOcc(dockerDeclId, "docker", "Docker", "declared_skill", null, null, "/s/0", false, null);
        String q14 = "Docker";
        var genericDocker = planOf(q14, List.of(new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1"))))),
                List.of(), List.of(skillAtom("r1", q14, "Docker", "docker", "Docker", true,
                        List.of("declared_skill", "employment", "project"), "positive")), List.of());
        var empDocker = planOf(q14, List.of(new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1"))))),
                List.of(), List.of(skillAtom("r1", q14, "Docker", "docker", "Docker", false,
                        List.of("employment"), "positive")), List.of());
        assertEquals(SUPPORTED, findEntry(coordinator.retrieve(genericDocker, SqlRetrievalRequest.defaults(AS_OF)).sqlHits().items(), dockerDeclId).overallRequiredState());
        assertEquals(SqlReasonCode.WRONG_SCOPE, findEntry(coordinator.retrieve(empDocker, SqlRetrievalRequest.defaults(AS_OF)).unresolvedOnly().items(), dockerDeclId).atomEvaluations().get(0).reasonCode());

        // SQL15: Step 04 counterexample (3y Python CDI + Java academic project)
        long counterId = importStep04Fixture("fixture_counterexample_v2.json");
        String q15a = "3 ans Java salarié";
        var salariedJava = planOf(q15a, List.of(new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1"))))),
                List.of(), List.of(durAtom("r1", q15a, "3 ans", "java", "Java", "gte", 36, List.of("employment"), List.of())), List.of());
        SqlRetrievalResult r15a = coordinator.retrieve(salariedJava, SqlRetrievalRequest.defaults(AS_OF));
        assertNull(findEntry(r15a.sqlHits().items(), counterId));
        var c15a = findEntry(r15a.unresolvedOnly().items(), counterId);
        assertTrue(c15a.atomEvaluations().get(0).durationMetrics().qualifyingActivityIds().isEmpty());

        // Separate general employment >=36m AND Java skill on counterexample (2021-01..2024-01 month-precision = 35 guar / 37 poss):
        // general employment enters sqlHits with positiveSignal=true (35/37 -> DURATION_REVIEW), while Java skill is SUPPORTED!
        String q15b = "3 ans salarié et Java";
        var sepGenAndJava = planOf(q15b,
                List.of(
                        new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1")))),
                        new SearchPlanV2.CriterionGroup("g2", List.of(new SearchPlanV2.Branch(List.of("r2"))))),
                List.of(),
                List.of(
                        durAtom("r1", q15b, "3 ans", null, null, "gte", 36, List.of("employment"), List.of()),
                        skillAtom("r2", q15b, "Java", "java", "Java", true, List.of("declared_skill", "employment", "project"), "positive")),
                List.of());
        SqlRetrievalResult r15b = coordinator.retrieve(sepGenAndJava, SqlRetrievalRequest.defaults(AS_OF));
        var c15b = findEntry(r15b.sqlHits().items(), counterId);
        assertNotNull(c15b);
        assertEquals(UNKNOWN, c15b.atomEvaluations().get(0).state());
        assertTrue(c15b.atomEvaluations().get(0).positiveSignal());
        assertEquals(SqlReasonCode.DURATION_REVIEW, c15b.atomEvaluations().get(0).reasonCode());
        assertEquals(35, c15b.atomEvaluations().get(0).durationMetrics().guaranteedMonths());
        assertEquals(37, c15b.atomEvaluations().get(0).durationMetrics().possibleMonths());
        assertEquals(SUPPORTED, c15b.atomEvaluations().get(1).state());

        // SQL16: All relationships separated (only employment qualifies for salaried scope)
        long allRelsId = seedCandidate("All Relationships");
        for (int i = 0; i < 5; i++) {
            String rel = List.of("internship", "employment", "freelance", "apprenticeship", "unknown").get(i);
            String aid = "exp_" + rel;
            addExperience(allRelsId, aid, i, rel, null,
                    "bounded", "exact", "2023-01-01", "day", LocalDate.of(2023, 1, 1), LocalDate.of(2023, 1, 1),
                    "exact", "2023-12-31", "day", LocalDate.of(2023, 12, 31), LocalDate.of(2023, 12, 31));
            addSkillOcc(allRelsId, "python", "Python", "unknown".equals(rel) ? "unknown_experience" : rel,
                    aid, "experience", "/s/" + i, false, null);
        }
        addProject(allRelsId, "proj_py", 5, "academic");
        addSkillOcc(allRelsId, "python", "Python", "project", "proj_py", "project", "/s/5", false, null);

        String q16 = "12 mois Python";
        var empPy = planOf(q16, List.of(new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1"))))),
                List.of(), List.of(durAtom("r1", q16, "12 mois", "python", "Python", "gte", 12, List.of("employment"), List.of())), List.of());
        var e16 = findEntry(coordinator.retrieve(empPy, SqlRetrievalRequest.defaults(AS_OF)).sqlHits().items(), allRelsId);
        assertEquals(List.of("exp_employment"), e16.atomEvaluations().get(0).durationMetrics().qualifyingActivityIds());

        // SQL17: 12m Java + 12m Kotlin != 24m in either
        long splitLangId = seedCandidate("12m Java + 12m Kotlin");
        addExperience(splitLangId, "exp_j", 0, "employment", null,
                "bounded", "exact", "2022-01-01", "day", LocalDate.of(2022, 1, 1), LocalDate.of(2022, 1, 1),
                "exact", "2022-12-31", "day", LocalDate.of(2022, 12, 31), LocalDate.of(2022, 12, 31));
        addSkillOcc(splitLangId, "java", "Java", "employment", "exp_j", "experience", "/s/0", false, null);
        addExperience(splitLangId, "exp_k", 1, "employment", null,
                "bounded", "exact", "2023-01-01", "day", LocalDate.of(2023, 1, 1), LocalDate.of(2023, 1, 1),
                "exact", "2023-12-31", "day", LocalDate.of(2023, 12, 31), LocalDate.of(2023, 12, 31));
        addSkillOcc(splitLangId, "raw:kotlin", "Kotlin", "employment", "exp_k", "experience", "/s/1", false, null);

        String q17 = "24 mois Java ou Kotlin";
        var plan17 = planOf(q17,
                List.of(new SearchPlanV2.CriterionGroup("g1", List.of(
                        new SearchPlanV2.Branch(List.of("r1")),
                        new SearchPlanV2.Branch(List.of("r2"))))),
                List.of(),
                List.of(
                        durAtom("r1", q17, "24 mois", "java", "Java", "gte", 24, List.of("employment"), List.of()),
                        durAtom("r2", q17, "24 mois", "raw:kotlin", "Kotlin", "gte", 24, List.of("employment"), List.of())),
                List.of());
        SqlRetrievalResult r17 = coordinator.retrieve(plan17, SqlRetrievalRequest.defaults(AS_OF));
        // Neither Java (12/12) nor Kotlin (12/12) reaches 24 -> zero hit signal -> unresolvedOnly!
        assertNull(findEntry(r17.sqlHits().items(), splitLangId));
        var e17 = findEntry(r17.unresolvedOnly().items(), splitLangId);
        assertEquals(12, e17.atomEvaluations().get(0).durationMetrics().guaranteedMonths());
        assertEquals(12, e17.atomEvaluations().get(1).durationMetrics().guaranteedMonths());
    }

    @Test
    void lot2aProfessionalPowerShellShortlistsOnlyGroundedPositiveEmployment() {
        String query = "Un profil ayant une expérience professionnelle avec PowerShell";
        var plan = planOf(query,
                List.of(new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1"))))),
                List.of(), List.of(skillAtom("r1", query, "PowerShell", "raw:powershell",
                        "PowerShell", false, List.of("employment"), "positive")), List.of());
        long professional = seedCandidate("QA emploi PowerShell");
        long negated = seedCandidate("QA PowerShell nié");
        long declared = seedCandidate("QA PowerShell déclaré");
        LocalDate start = LocalDate.of(2023, 1, 1);
        LocalDate end = LocalDate.of(2023, 12, 31);
        for (long id : List.of(professional, negated)) {
            addExperience(id, "exp_s0", 0, "employment", null, "bounded",
                    "exact", start.toString(), "day", start, start,
                    "exact", end.toString(), "day", end, end);
        }
        addSkillOcc(professional, "raw:powershell", "PowerShell", "employment", "exp_s0",
                "experience", "/sections/0/experience/technologies/0", false, null);
        addSkillOcc(negated, "raw:powershell", "PowerShell", "employment", "exp_s0",
                "experience", "/sections/0/experience/technologies/0", true, "negated");
        addSkillOcc(declared, "raw:powershell", "PowerShell", "declared_skill", null,
                null, "/sections/0/declared_skills/0", false, null);
        var result = coordinator.retrieve(plan, SqlRetrievalRequest.defaults(AS_OF));
        assertEquals(SUPPORTED, findEntry(result.sqlHits().items(), professional).atomEvaluations().getFirst().state());
        assertNull(findEntry(result.sqlHits().items(), negated));
        assertNull(findEntry(result.sqlHits().items(), declared));
    }

    @Test
    void lot2aExactDurationDistinguishes35_36_37AndUnboundedDates() {
        String query = "Exactement 36 mois d’emploi";
        var plan = planOf(query,
                List.of(new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1"))))),
                List.of(), List.of(durAtom("r1", query, query, null, null, "eq", 36,
                        List.of("employment"), List.of())), List.of());
        long[] candidates = new long[3];
        LocalDate start = LocalDate.of(2021, 1, 1);
        for (int months = 35; months <= 37; months++) {
            long candidate = seedCandidate("QA " + months + " mois");
            candidates[months - 35] = candidate;
            LocalDate end = start.plusMonths(months).minusDays(1);
            addExperience(candidate, "e1", 0, "employment", null, "bounded",
                    "exact", start.toString(), "day", start, start,
                    "exact", end.toString(), "day", end, end);
        }
        long incomplete = seedCandidate("QA durée sans fin");
        addExperience(incomplete, "e1", 0, "employment", null, "incomplete",
                "exact", start.toString(), "day", start, start,
                "unknown", null, null, null, null);
        var result = coordinator.retrieve(plan, SqlRetrievalRequest.defaults(AS_OF));
        assertNull(findEntry(result.sqlHits().items(), candidates[0]));
        assertEquals(SUPPORTED, findEntry(result.sqlHits().items(), candidates[1]).atomEvaluations().getFirst().state());
        assertNull(findEntry(result.sqlHits().items(), candidates[2]));
        var missing = findEntry(result.unresolvedOnly().items(), incomplete).atomEvaluations().getFirst();
        assertEquals(UNKNOWN, missing.state());
        assertNull(missing.durationMetrics().possibleMonths());
    }

    @Test
    void sql18ToSql23ExactStep03CalendarMonthParityAndCaveats() {
        String qDur = "24 mois";
        var genGte24 = planOf(qDur, List.of(new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1"))))),
                List.of(), List.of(durAtom("r1", qDur, "24 mois", null, null, "gte", 24, List.of("employment"), List.of())), List.of());
        var genGt24 = planOf(qDur, List.of(new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1"))))),
                List.of(), List.of(durAtom("r1", qDur, "24 mois", null, null, "gt", 24, List.of("employment"), List.of())), List.of());

        // SQL18: Overlap 2024-01..2024-06 and 2024-04..2024-09 -> 7 guaranteed, 9 possible
        long overlapId = seedCandidate("Overlap 7/9");
        addExperience(overlapId, "e1", 0, "employment", null,
                "bounded", "exact", "2024-01", "month", LocalDate.of(2024, 1, 1), LocalDate.of(2024, 1, 31),
                "exact", "2024-06", "month", LocalDate.of(2024, 6, 1), LocalDate.of(2024, 6, 30));
        addExperience(overlapId, "e2", 1, "employment", null,
                "bounded", "exact", "2024-04", "month", LocalDate.of(2024, 4, 1), LocalDate.of(2024, 4, 30),
                "exact", "2024-09", "month", LocalDate.of(2024, 9, 1), LocalDate.of(2024, 9, 30));

        // SQL19: Adjacent month-precision 2024-01..2024-03 and 2024-04..2024-06 -> 2 guaranteed, 6 possible
        long adjacentId = seedCandidate("Adjacent 2/6");
        addExperience(adjacentId, "e1", 0, "employment", null,
                "bounded", "exact", "2024-01", "month", LocalDate.of(2024, 1, 1), LocalDate.of(2024, 1, 31),
                "exact", "2024-03", "month", LocalDate.of(2024, 3, 1), LocalDate.of(2024, 3, 31));
        addExperience(adjacentId, "e2", 1, "employment", null,
                "bounded", "exact", "2024-04", "month", LocalDate.of(2024, 4, 1), LocalDate.of(2024, 4, 30),
                "exact", "2024-06", "month", LocalDate.of(2024, 6, 1), LocalDate.of(2024, 6, 30));

        // SQL20: Ongoing vs missing end (2024-01 start)
        long ongoingId = seedCandidate("Ongoing");
        addExperience(ongoingId, "e1", 0, "employment", null,
                "ongoing", "exact", "2024-01", "month", LocalDate.of(2024, 1, 1), LocalDate.of(2024, 1, 31),
                "ongoing", null, null, null, null);
        long missingEndId = seedCandidate("Missing End");
        addExperience(missingEndId, "e1", 0, "employment", null,
                "incomplete", "exact", "2024-01", "month", LocalDate.of(2024, 1, 1), LocalDate.of(2024, 1, 31),
                "unknown", null, null, null, null);

        // SQL21: Exact 24 complete months 2022-01-01..2023-12-31
        long exact24Id = seedCandidate("Exact 24m");
        addExperience(exact24Id, "e1", 0, "employment", null,
                "bounded", "exact", "2022-01-01", "day", LocalDate.of(2022, 1, 1), LocalDate.of(2022, 1, 1),
                "exact", "2023-12-31", "day", LocalDate.of(2023, 12, 31), LocalDate.of(2023, 12, 31));

        // SQL23: Future-only, reversed, unknown start
        long futureId = seedCandidate("Future Only");
        addExperience(futureId, "e1", 0, "employment", null,
                "bounded", "exact", "2026-01", "month", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31),
                "exact", "2026-12", "month", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31));
        long reversedId = seedCandidate("Reversed");
        addExperience(reversedId, "e1", 0, "employment", null,
                "invalid", "exact", "2024-06", "month", LocalDate.of(2024, 6, 1), LocalDate.of(2024, 6, 30),
                "exact", "2023-01", "month", LocalDate.of(2023, 1, 1), LocalDate.of(2023, 1, 31));
        long unknownStartId = seedCandidate("Unknown Start");
        addExperience(unknownStartId, "e1", 0, "employment", null,
                "incomplete", "unknown", null, null, null, null,
                "exact", "2024-06", "month", LocalDate.of(2024, 6, 1), LocalDate.of(2024, 6, 30));

        // Check SQL18, SQL19, SQL21, SQL23 at as_of = 2025-01-01
        SqlRetrievalResult rGte = coordinator.retrieve(genGte24, SqlRetrievalRequest.defaults(AS_OF));
        var mOverlap = findEntry(rGte.unresolvedOnly().items(), overlapId).atomEvaluations().get(0).durationMetrics();
        assertEquals(7, mOverlap.guaranteedMonths());
        assertEquals(9, mOverlap.possibleMonths());
        var mAdj = findEntry(rGte.unresolvedOnly().items(), adjacentId).atomEvaluations().get(0).durationMetrics();
        assertEquals(2, mAdj.guaranteedMonths());
        assertEquals(6, mAdj.possibleMonths());

        // SQL21: >=24 SUPPORTED, >24 NOT supported!
        var e24Gte = findEntry(rGte.sqlHits().items(), exact24Id);
        assertEquals(SUPPORTED, e24Gte.atomEvaluations().get(0).state());
        assertEquals(24, e24Gte.atomEvaluations().get(0).durationMetrics().guaranteedMonths());
        SqlRetrievalResult rGt = coordinator.retrieve(genGt24, SqlRetrievalRequest.defaults(AS_OF));
        assertNull(findEntry(rGt.sqlHits().items(), exact24Id));
        assertEquals(UNKNOWN, findEntry(rGt.unresolvedOnly().items(), exact24Id).atomEvaluations().get(0).state());

        // SQL23: future -> 0/0 complete; reversed & unknownStart -> incomplete (possibleMonths == null)
        var mFuture = findEntry(rGte.unresolvedOnly().items(), futureId).atomEvaluations().get(0).durationMetrics();
        assertEquals(0, mFuture.guaranteedMonths());
        assertEquals(0, mFuture.possibleMonths());
        assertTrue(mFuture.complete());
        assertNull(findEntry(rGte.unresolvedOnly().items(), reversedId).atomEvaluations().get(0).durationMetrics().possibleMonths());
        assertNull(findEntry(rGte.unresolvedOnly().items(), unknownStartId).atomEvaluations().get(0).durationMetrics().possibleMonths());

        // SQL20: Ongoing at 2024-04-15 (2/4) vs 2024-05-31 (4/5); missing end stays unresolved
        SqlRetrievalResult rApr = coordinator.retrieve(genGte24, SqlRetrievalRequest.defaults(LocalDate.of(2024, 4, 15)));
        var mApr = findEntry(rApr.unresolvedOnly().items(), ongoingId).atomEvaluations().get(0).durationMetrics();
        assertEquals(2, mApr.guaranteedMonths());
        assertEquals(4, mApr.possibleMonths());
        SqlRetrievalResult rMay = coordinator.retrieve(genGte24, SqlRetrievalRequest.defaults(LocalDate.of(2024, 5, 31)));
        var mMay = findEntry(rMay.unresolvedOnly().items(), ongoingId).atomEvaluations().get(0).durationMetrics();
        assertEquals(4, mMay.guaranteedMonths());
        assertEquals(5, mMay.possibleMonths());
        var mMiss = findEntry(rMay.unresolvedOnly().items(), missingEndId).atomEvaluations().get(0).durationMetrics();
        assertFalse(mMiss.complete());
        assertNull(mMiss.possibleMonths());

        // SQL22: Java mentioned in 36m job -> UNKNOWN + positiveSignal + SKILL_TIME_UNPROVEN!
        long java36Id = seedCandidate("Java 36m Job");
        addExperience(java36Id, "e1", 0, "employment", null,
                "bounded", "exact", "2021-01-01", "day", LocalDate.of(2021, 1, 1), LocalDate.of(2021, 1, 1),
                "exact", "2023-12-31", "day", LocalDate.of(2023, 12, 31), LocalDate.of(2023, 12, 31));
        addSkillOcc(java36Id, "java", "Java", "employment", "e1", "experience", "/s/0", false, null);
        String q22 = "24 mois Java";
        var plan22 = planOf(q22, List.of(new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1"))))),
                List.of(), List.of(durAtom("r1", q22, "24 mois", "java", "Java", "gte", 24, List.of("employment"), List.of())), List.of());
        var e22 = findEntry(coordinator.retrieve(plan22, SqlRetrievalRequest.defaults(AS_OF)).sqlHits().items(), java36Id);
        assertNotNull(e22);
        assertEquals(UNKNOWN, e22.atomEvaluations().get(0).state());
        assertTrue(e22.atomEvaluations().get(0).positiveSignal());
        assertEquals(SqlReasonCode.SKILL_TIME_UNPROVEN, e22.atomEvaluations().get(0).reasonCode());
        assertEquals(36, e22.atomEvaluations().get(0).durationMetrics().guaranteedMonths());
    }

    // -----------------------------------------------------------------------
    // 5. Languages, Certifications, Education, Pairwise Skills (SQL24-SQL28)
    // -----------------------------------------------------------------------

    @Test
    void sql24Sql25Sql26Sql27Sql28LanguagesCertsEducationAndSkillEquality() {
        // SQL24 & SQL25: French B2 minimum
        long frB1 = seedCandidate("Fr B1"); addLanguage(frB1, "l1", "fr", "Français", "B1", null, false);
        long frB2 = seedCandidate("Fr B2"); addLanguage(frB2, "l1", "fr", "Français", "B2", null, false);
        long frC1 = seedCandidate("Fr C1"); addLanguage(frC1, "l1", "fr", "Français", "C1", null, false);
        long frC2 = seedCandidate("Fr C2"); addLanguage(frC2, "l1", "fr", "Français", "C2", null, false);
        long frCourant = seedCandidate("Fr Courant"); addLanguage(frCourant, "l1", "fr", "Français", null, "Courant", false);
        long frConflict = seedCandidate("Fr Conflict"); addLanguage(frConflict, "l1", "fr", "Français", "B1", null, true); addLanguage(frConflict, "l2", "fr", "Français", "C1", null, true);
        long frA2EnC1 = seedCandidate("Fr A2 En C1"); addLanguage(frA2EnC1, "l1", "fr", "Français", "A2", null, false); addLanguage(frA2EnC1, "l2", "en", "Anglais", "C1", null, false);

        String qLang = "Français B2";
        var langAtom = new SearchPlanV2.Atom("r1", "language", "positive", List.of(span(qLang, qLang)),
                "explicit_language", "structured_only", "cv_languages",
                new SearchPlanV2.LanguageCondition("language", "fr", "Français", true, "B2", "gte", List.of("B2", "C1", "C2"), null));
        SqlRetrievalResult rLang = coordinator.retrieve(
                planOf(qLang, List.of(new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1"))))),
                        List.of(), List.of(langAtom), List.of()),
                SqlRetrievalRequest.defaults(AS_OF));
        assertEquals(List.of(frB2, frC1, frC2), rLang.sqlHits().items().stream().map(SqlRetrievalResult.CandidateRetrievalEntry::candidateId).toList());
        assertEquals(SqlReasonCode.DESCRIPTIVE_LANGUAGE_REVIEW, findEntry(rLang.unresolvedOnly().items(), frCourant).atomEvaluations().get(0).reasonCode());
        assertEquals(SqlReasonCode.CONFLICT, findEntry(rLang.unresolvedOnly().items(), frConflict).atomEvaluations().get(0).reasonCode());
        assertEquals(SqlReasonCode.WRONG_SCOPE, findEntry(rLang.unresolvedOnly().items(), frA2EnC1).atomEvaluations().get(0).reasonCode());

        // SQL26: AWS skill alone does NOT establish AWS certification
        long awsSkillOnly = seedCandidate("AWS Skill");
        addSkillOcc(awsSkillOnly, "raw:aws", "AWS", "declared_skill", null, null, "/s/0", false, null);
        long awsCert = seedCandidate("AWS Cert");
        addCertification(awsCert, "cert_1", 0, "AWS Certified Solutions Architect", "Amazon Web Services");
        String qCert = "AWS Certified Solutions Architect";
        var certAtom = new SearchPlanV2.Atom("r1", "certification", "positive", List.of(span(qCert, qCert)),
                "credential", "structured_with_verification", "cv_certifications",
                new SearchPlanV2.CertificationCondition("certification", qCert, true));
        SqlRetrievalResult rCert = coordinator.retrieve(
                planOf(qCert, List.of(new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1"))))),
                        List.of(), List.of(certAtom), List.of()),
                SqlRetrievalRequest.defaults(AS_OF));
        assertEquals(List.of(awsCert), rCert.sqlHits().items().stream().map(SqlRetrievalResult.CandidateRetrievalEntry::candidateId).toList());
        assertNull(findEntry(rCert.sqlHits().items(), awsSkillOnly));

        // SQL27: Education single-row correlation (qualification + field_text on same row vs split rows)
        long eduSameRow = seedCandidate("Edu Same Row");
        addEducation(eduSameRow, "ed1", 0, "Master en informatique", "Université A");
        long eduSplitRows = seedCandidate("Edu Split Rows");
        addEducation(eduSplitRows, "ed1", 0, "Master en finance", "Université A");
        addEducation(eduSplitRows, "ed2", 1, "Licence en informatique", "École B");
        String qEdu = "Master en informatique";
        var eduAtom = new SearchPlanV2.Atom("r1", "education", "positive", List.of(span(qEdu, qEdu)),
                "credential", "structured_with_verification", "cv_education",
                new SearchPlanV2.EducationCondition("education", "Master", "informatique", true));
        SqlRetrievalResult rEdu = coordinator.retrieve(
                planOf(qEdu, List.of(new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1"))))),
                        List.of(), List.of(eduAtom), List.of()),
                SqlRetrievalRequest.defaults(AS_OF));
        assertEquals(SUPPORTED, findEntry(rEdu.sqlHits().items(), eduSameRow).atomEvaluations().get(0).state());
        assertEquals(UNKNOWN, findEntry(rEdu.sqlHits().items(), eduSplitRows).atomEvaluations().get(0).state());
        assertEquals(SqlReasonCode.EDUCATION_REVIEW, findEntry(rEdu.sqlHits().items(), eduSplitRows).atomEvaluations().get(0).reasonCode());

        // SQL28: Pairwise canonical skill equality (no substring conflation)
        long jsOnly = seedCandidate("JS Only"); addSkillOcc(jsOnly, "javascript", "JavaScript", "declared_skill", null, null, "/s/0", false, null);
        long cppOnly = seedCandidate("C++ Only"); addSkillOcc(cppOnly, "cpp", "C++", "declared_skill", null, null, "/s/0", false, null);
        long rnOnly = seedCandidate("RN Only"); addSkillOcc(rnOnly, "react_native", "React Native", "declared_skill", null, null, "/s/0", false, null);
        long pgOnly = seedCandidate("PG Only"); addSkillOcc(pgOnly, "postgresql", "PostgreSQL", "declared_skill", null, null, "/s/0", false, null);
        long aspOnly = seedCandidate("ASP Only"); addSkillOcc(aspOnly, "aspnet_core", "ASP.NET Core", "declared_skill", null, null, "/s/0", false, null);

        for (String[] pair : new String[][] {{"java", "Java"}, {"c", "C"}, {"react", "React"}, {"sql", "SQL"}, {"dotnet", ".NET"}}) {
            String q = pair[1];
            SqlRetrievalResult res = coordinator.retrieve(
                    planOf(q, List.of(new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1"))))),
                            List.of(), List.of(skillAtom("r1", q, q, pair[0], pair[1], true, List.of("declared_skill"), "positive")), List.of()),
                    SqlRetrievalRequest.defaults(AS_OF));
            assertTrue(res.sqlHits().items().isEmpty(), "Expected 0 hits for exact key " + pair[0]);
        }
    }

    // -----------------------------------------------------------------------
    // 6. Preferences, Duplicates, Wildcards, Paging, Negation, Isolation (SQL29-SQL36)
    // -----------------------------------------------------------------------

    @Test
    void sql29ToSql36PreferencesDuplicatesWildcardsPagingNegationAndLegacyIsolation() {
        // SQL29 & SQL30 & SQL31: Preferences counted at most once, preference alone != hit, duplicate observations = 1 row
        long bothPref = seedCandidate("Java + Docker + K8s");
        addSkillOcc(bothPref, "java", "Java", "declared_skill", null, null, "/s/0", false, null);
        addSkillOcc(bothPref, "java", "Java", "declared_skill", null, null, "/s/1", false, null); // duplicate valid obs
        addSkillOcc(bothPref, "docker", "Docker", "declared_skill", null, null, "/s/2", false, null);
        addSkillOcc(bothPref, "kubernetes", "Kubernetes", "declared_skill", null, null, "/s/3", false, null);

        long onePref = seedCandidate("Java + Docker");
        addSkillOcc(onePref, "java", "Java", "declared_skill", null, null, "/s/0", false, null);
        addSkillOcc(onePref, "docker", "Docker", "declared_skill", null, null, "/s/1", false, null);

        long zeroPref = seedCandidate("Java Only");
        addSkillOcc(zeroPref, "java", "Java", "declared_skill", null, null, "/s/0", false, null);

        long prefOnly = seedCandidate("Docker Only No Java");
        addSkillOcc(prefOnly, "docker", "Docker", "declared_skill", null, null, "/s/0", false, null);

        String q29 = "Java idéalement Docker ou Kubernetes";
        SearchPlanV2 plan29 = planOf(q29,
                List.of(new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1"))))),
                List.of(new SearchPlanV2.CriterionGroup("p1", List.of(
                        new SearchPlanV2.Branch(List.of("r2")),
                        new SearchPlanV2.Branch(List.of("r3"))))),
                List.of(
                        skillAtom("r1", q29, "Java", "java", "Java", true, List.of("declared_skill"), "positive"),
                        skillAtom("r2", q29, "Docker", "docker", "Docker", true, List.of("declared_skill"), "positive"),
                        skillAtom("r3", q29, "Kubernetes", "kubernetes", "Kubernetes", true, List.of("declared_skill"), "positive")),
                List.of());

        SqlRetrievalResult r29 = coordinator.retrieve(plan29, SqlRetrievalRequest.defaults(AS_OF));
        assertEquals(List.of(bothPref, onePref, zeroPref),
                r29.sqlHits().items().stream().map(SqlRetrievalResult.CandidateRetrievalEntry::candidateId).toList());
        assertEquals(1, findEntry(r29.sqlHits().items(), bothPref).supportedPreferenceGroups());
        assertEquals(1, findEntry(r29.sqlHits().items(), onePref).supportedPreferenceGroups());
        assertEquals(0, findEntry(r29.sqlHits().items(), zeroPref).supportedPreferenceGroups());
        // SQL30: Docker-only candidate is in unresolvedOnly (preference alone != SQL hit)
        assertNull(findEntry(r29.sqlHits().items(), prefOnly));
        assertNotNull(findEntry(r29.unresolvedOnly().items(), prefOnly));

        // SQL33: Deterministic pagination across page sizes 1, 2, 5
        for (int pageSize : new int[] {1, 2, 5}) {
            List<Long> collected = new ArrayList<>();
            int page = 0;
            while (true) {
                SqlRetrievalResult paged = coordinator.retrieve(plan29, new SqlRetrievalRequest(AS_OF, page, pageSize, 0, pageSize));
                paged.sqlHits().items().forEach(item -> collected.add(item.candidateId()));
                assertEquals(3L, paged.sqlHits().totalElements());
                if (!paged.sqlHits().hasNext()) break;
                page = paged.sqlHits().nextPage();
            }
            assertEquals(List.of(bothPref, onePref, zeroPref), collected, "Pagination mismatch for size=" + pageSize);
        }

        // SQL32: Literal wildcard/apostrophe exact matching on real Postgres
        long exactWeird = seedCandidate("Weird Literal Exact");
        addSkillOcc(exactWeird, "raw:o'reilly_100%", "O'Reilly_100%", "declared_skill", null, null, "/s/0", false, null);
        long decoyWeird = seedCandidate("Weird Literal Decoy");
        addSkillOcc(decoyWeird, "raw:o'reillyX100000", "O'ReillyX100000", "declared_skill", null, null, "/s/0", false, null);
        String q32 = "O'Reilly_100%";
        SqlRetrievalResult r32 = coordinator.retrieve(
                planOf(q32, List.of(new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1"))))),
                        List.of(), List.of(skillAtom("r1", q32, q32, "raw:o'reilly_100%", q32, true, List.of("declared_skill"), "positive")), List.of()),
                SqlRetrievalRequest.defaults(AS_OF));
        assertEquals(List.of(exactWeird), r32.sqlHits().items().stream().map(SqlRetrievalResult.CandidateRetrievalEntry::candidateId).toList());

        // SQL36: Negative intent (Python without Django) -> missing Django NEVER becomes SUPPORTED!
        long pyNoDjango = seedCandidate("Python No Django");
        addSkillOcc(pyNoDjango, "python", "Python", "declared_skill", null, null, "/s/0", false, null);
        String q36 = "Python sans Django";
        SearchPlanV2 plan36 = planOf(q36,
                List.of(
                        new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1")))),
                        new SearchPlanV2.CriterionGroup("g2", List.of(new SearchPlanV2.Branch(List.of("r2"))))),
                List.of(),
                List.of(
                        skillAtom("r1", q36, "Python", "python", "Python", true, List.of("declared_skill"), "positive"),
                        skillAtom("r2", q36, "sans Django", "django", "Django", true, List.of("declared_skill"), "exclude")),
                List.of());
        SqlRetrievalResult r36 = coordinator.retrieve(plan36, SqlRetrievalRequest.defaults(AS_OF));
        var e36 = findEntry(r36.sqlHits().items(), pyNoDjango);
        assertNotNull(e36);
        assertEquals(SUPPORTED, e36.atomEvaluations().get(0).state());
        assertEquals(UNKNOWN, e36.atomEvaluations().get(1).state());
        assertEquals(SqlReasonCode.NEGATIVE_ABSENCE_UNPROVEN, e36.atomEvaluations().get(1).reasonCode());

        // SQL34: Legacy keyword search still operates cleanly on V9 without touching V2 planner
        var legacyRes = legacyKeywordSearch.search(new CandidateSearchRequest(
                null, List.of("Java"), null, 0, 20));
        assertTrue(legacyRes.content().size() >= 3);
    }

    // -----------------------------------------------------------------------
    // 7. EXPLAIN (ANALYZE, BUFFERS) on Representative 50-Candidate Synthetic Cohort
    // -----------------------------------------------------------------------

    @Test
    void explainAnalyzeSelectiveAndGroupedPlansOnSyntheticCohort() throws Exception {
        for (int i = 0; i < 50; i++) {
            long cid = seedCandidate("Synth " + i);
            if (i % 3 == 0) addResidence(cid, "marrakech", "Marrakech");
            else if (i % 3 == 1) addResidence(cid, "rabat", "Rabat");
            if (i % 2 == 0) {
                addRoleSignal(cid, "t1", "backend_compatible", "title.explicit_backend");
                addExperience(cid, "exp_1", 0, "employment", "marrakech",
                        "bounded", "exact", "2022-01-01", "day", LocalDate.of(2022, 1, 1), LocalDate.of(2022, 1, 1),
                        "exact", "2024-06-30", "day", LocalDate.of(2024, 6, 30), LocalDate.of(2024, 6, 30));
                addSkillOcc(cid, "java", "Java", "employment", "exp_1", "experience", "/s/0", false, null);
                addLanguage(cid, "l1", "fr", "Français", "B2", null, false);
            }
            if (i % 5 == 0) {
                addSkillOcc(cid, "docker", "Docker", "declared_skill", null, null, "/s/1", false, null);
            }
        }

        // Plan 1: Selective skill + location
        String qSel = "Marrakech Java";
        CompiledSqlPlan selCompiled = compiler.compile(
                planOf(qSel,
                        List.of(
                                new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1")))),
                                new SearchPlanV2.CriterionGroup("g2", List.of(new SearchPlanV2.Branch(List.of("r2"))))),
                        List.of(),
                        List.of(
                                resAtom("r1", qSel, "Marrakech", "marrakech", "Marrakech"),
                                skillAtom("r2", qSel, "Java", "java", "Java", true, List.of("declared_skill", "employment"), "positive")),
                        List.of()),
                SqlRetrievalRequest.defaults(AS_OF));
        List<String> selPlan = repository.explainAnalyze(selCompiled);
        assertTrue(selPlan.stream().anyMatch(line -> line.contains("Execution Time:")));

        // Plan 2: Grouped anchor Q01 plan (duration CTEs + OR branches + preferences)
        CompiledSqlPlan q01Compiled = compiler.compile(
                loadStep05Fixture("plan_q01_opening_ready.json"),
                SqlRetrievalRequest.defaults(AS_OF));
        List<String> q01Plan = repository.explainAnalyze(q01Compiled);
        assertTrue(q01Plan.stream().anyMatch(line -> line.contains("Execution Time:")));

        // Emit sanitized timing summary only (zero candidate PII or bound query values).
        String selTiming = selPlan.stream().filter(l -> l.contains("Planning Time:") || l.contains("Execution Time:")).reduce("", (a, b) -> a + " | " + b);
        String q01Timing = q01Plan.stream().filter(l -> l.contains("Planning Time:") || l.contains("Execution Time:")).reduce("", (a, b) -> a + " | " + b);
        System.out.println("EXPLAIN_SUMMARY_SELECTIVE (n=50): " + selTiming);
        System.out.println("EXPLAIN_SUMMARY_Q01_GROUPED (n=50): " + q01Timing);
    }
}
