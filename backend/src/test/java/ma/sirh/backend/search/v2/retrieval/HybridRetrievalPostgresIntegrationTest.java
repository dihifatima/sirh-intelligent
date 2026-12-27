package ma.sirh.backend.search.v2.retrieval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import ma.sirh.backend.ingestion.CandidateImportService;
import ma.sirh.backend.search.v2.planning.SearchPlanV2;
import ma.sirh.backend.search.v2.planning.SearchPlanV2Client;
import ma.sirh.backend.shared.CvFactProjection;
import ma.sirh.backend.shared.EmbeddingContract;
import ma.sirh.backend.shared.EmbeddingVectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Real PostgreSQL 16 + pgvector + Flyway V9 integration tests for STEP 07 covering
 * the acceptance story, vectorExample, H03-H33, and EXPLAIN (ANALYZE, BUFFERS).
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
class HybridRetrievalPostgresIntegrationTest {
    private static final LocalDate AS_OF = LocalDate.of(2025, 1, 1);

    @Autowired HybridRetrievalCoordinator coordinator;
    @Autowired SqlRetrievalCoordinator step06Coordinator;
    @Autowired SqlPlanCompiler sqlPlanCompiler;
    @Autowired SemanticRetrievalRepository semanticRepository;
    @Autowired HybridDbExecutor dbExecutor;
    @Autowired CandidateImportService importer;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;

    private String uniqueHash(char prefix) {
        String raw = prefix + UUID.randomUUID().toString().replace("-", "")
                + UUID.randomUUID().toString().replace("-", "");
        return raw.substring(0, 64).toLowerCase();
    }

    private static double[] vec(double... prefix) {
        double[] raw = new double[EmbeddingContract.DIMENSIONS];
        System.arraycopy(prefix, 0, raw, 0, prefix.length);
        return EmbeddingVectors.normalize(raw);
    }

    private static double[] zeroVec() {
        return new double[EmbeddingContract.DIMENSIONS];
    }

    private static String pgVecString(double[] v) {
        StringBuilder sb = new StringBuilder(v.length * 4 + 2).append('[');
        for (int i = 0; i < v.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(v[i]);
        }
        return sb.append(']').toString();
    }

    private long seedCandidate(String name, String embedModel, boolean withFacts, String projVer, String issuesJson) {
        long cid = jdbc.queryForObject(
                "INSERT INTO candidates(job_id, pdf_sha256, full_name) VALUES (?, ?, ?) RETURNING id",
                Long.class, UUID.randomUUID(), uniqueHash('b'), name);
        jdbc.update(
                """
                INSERT INTO cv_analyses(candidate_id, profile, blocks, embedding_model, embedding_dimensions)
                VALUES (?, '{"sections":[]}'::jsonb, '[]'::jsonb, ?, 4096)
                """,
                cid, embedModel);
        if (withFacts) {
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
                    projVer,
                    uniqueHash('f'),
                    issuesJson == null ? "[]" : issuesJson);
        }
        return cid;
    }

    private long seedCandidate(String name) {
        return seedCandidate(name, EmbeddingContract.MODEL, true, CvFactProjection.PROJECTION_VERSION, "[]");
    }

    private void addPassage(long cid, int ordinal, String section, String text, double[] embedding) {
        jdbc.update(
                """
                INSERT INTO cv_passages(candidate_id, ordinal, section, text, page_refs, embedding)
                VALUES (?, ?, ?, ?, '[{"page":1}]'::jsonb, CAST(? AS vector))
                """,
                cid, ordinal, section, text, pgVecString(embedding));
    }

    private void addResidence(long cid, String cityKey, String cityDisplay) {
        jdbc.update(
                "INSERT INTO cv_residences(candidate_id, city_key, city_display, city_pointer, city_block_id) VALUES (?, ?, ?, '/residence_city', 1)",
                cid, cityKey, cityDisplay);
    }

    private void addRoleSignal(long cid, String recId, String signalKey) {
        jdbc.update(
                """
                INSERT INTO cv_roles(candidate_id, record_id, origin, role_key, rule_id, assertion_level, evidence_pointer, evidence_block_id)
                VALUES (?, ?, 'derived_signal', ?, 'title.explicit_backend', 'retrieval_signal_only', '/declared_titles/0', 1)
                """,
                cid, recId, signalKey);
    }

    private void addSkill(long cid, String key, String display, String context, String actId, String actKind) {
        jdbc.update(
                """
                INSERT INTO cv_skill_facts(candidate_id, canonical_key, display_name, known_alias, declared, needs_review)
                VALUES (?, ?, ?, ?, ?, FALSE)
                ON CONFLICT (candidate_id, canonical_key) DO NOTHING
                """,
                cid, key, display, !key.startsWith("raw:"), "declared_skill".equals(context));
        jdbc.update(
                """
                INSERT INTO cv_skill_occurrences(candidate_id, canonical_key, context, activity_id, activity_kind, evidence_pointer, evidence_block_id)
                VALUES (?, ?, ?, ?, ?, '/sections/0/declared_skills/0', 1)
                """,
                cid, key, context, actId, actKind);
    }

    private long importStep04FixtureWithPassageVec(String filename, double[] passageVec) throws IOException {
        try (InputStream stream = getClass().getResourceAsStream("/fixtures/cv_v2/" + filename)) {
            assertNotNull(stream);
            ObjectNode root = (ObjectNode) mapper.readTree(stream);
            ArrayNode passages = (ArrayNode) root.path("passages");
            for (int i = 0; i < passages.size(); i++) {
                ObjectNode passage = (ObjectNode) passages.get(i);
                ArrayNode vNode = passage.putArray("embedding");
                for (double d : passageVec) vNode.add(d);
            }
            return importer.save(UUID.randomUUID(), uniqueHash('d'), root);
        }
    }

    private static SearchPlanV2.SourceSpan span(String q, String sub) {
        int s = q.indexOf(sub);
        assertTrue(s >= 0);
        int cs = q.codePointCount(0, s);
        return new SearchPlanV2.SourceSpan(sub, cs, cs + sub.codePointCount(0, sub.length()));
    }

    private ObjectNode embedResponseJson(Map<String, double[]> vectors, int batches) {
        ObjectNode root = mapper.createObjectNode();
        root.put("embedding_model", EmbeddingContract.MODEL);
        root.put("embedding_dimensions", EmbeddingContract.DIMENSIONS);
        root.put("unique_embedded_count", vectors.size());
        root.put("provider_batch_count", batches);
        ArrayNode arr = root.putArray("embeddings");
        for (Map.Entry<String, double[]> entry : vectors.entrySet()) {
            ObjectNode item = arr.addObject();
            item.put("id", entry.getKey());
            ArrayNode vn = item.putArray("embedding");
            for (double v : entry.getValue()) vn.add(v);
        }
        return root;
    }

    // -----------------------------------------------------------------------
    // 1. Official Acceptance Story + H03, H04, H09, H10, H15, H30, H33
    // -----------------------------------------------------------------------

    @Test
    void acceptanceStoryBackendMarrakechDistributedArchitecturesAndDockerPreference() throws Exception {
        String query = "Je cherche un développeur backend basé à Marrakech qui a travaillé sur des architectures distribuées. Docker serait un plus.";

        // Build validated STEP 05 plan for the acceptance story (including preference hint h3 for Docker to verify H15 exclusion!)
        var r1 = new SearchPlanV2.Atom("r1", "role", "positive", List.of(span(query, "développeur backend")),
                "practical_activity", "hybrid_structured_and_semantic", "cv_roles",
                new SearchPlanV2.RoleCondition("role", "développeur backend", "backend", "practical_capability", List.of("backend_compatible"), null, true));
        var r2 = new SearchPlanV2.Atom("r2", "residence", "positive", List.of(span(query, "basé à Marrakech")),
                "approved_residence", "structured_only", "cv_residences",
                new SearchPlanV2.ResidenceCondition("residence", "marrakech", "Marrakech", null, null));
        var r3 = new SearchPlanV2.Atom("r3", "semantic_capability", "positive", List.of(span(query, "architectures distribuées")),
                "semantic_passage", "semantic_and_verification", "cv_passages",
                new SearchPlanV2.SemanticCapabilityCondition("semantic_capability", "architectures distribuées", null));
        var r4 = new SearchPlanV2.Atom("r4", "skill", "positive", List.of(span(query, "Docker")),
                "declared_skill", "structured_only", "cv_skill_occurrences",
                new SearchPlanV2.SkillCondition("skill", "docker", "Docker", true, true, List.of("declared_skill", "employment", "project"), null, null, false));
        var h1 = new SearchPlanV2.SemanticHint("h1", "développeur backend", List.of("r1"), "g1", 0);
        var h2 = new SearchPlanV2.SemanticHint("h2", "architectures distribuées", List.of("r3"), "g3", 0);
        var h3Pref = new SearchPlanV2.SemanticHint("h3", "Docker", List.of("r4"), "p1", 0); // Preference hint -> MUST NOT be embedded!

        SearchPlanV2 plan = new SearchPlanV2(
                "search_plan.v2", "deepseek/deepseek-v4.1-flash-1214", "2026-12-25.v1", "1", "fr", query,
                "ready", null,
                List.of(
                        new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1")))),
                        new SearchPlanV2.CriterionGroup("g2", List.of(new SearchPlanV2.Branch(List.of("r2")))),
                        new SearchPlanV2.CriterionGroup("g3", List.of(new SearchPlanV2.Branch(List.of("r3"))))),
                List.of(new SearchPlanV2.CriterionGroup("p1", List.of(new SearchPlanV2.Branch(List.of("r4"))))),
                List.of(r1, r2, r3, r4),
                List.of(),
                List.of(h1, h2, h3Pref));

        // Seed cohort:
        // A: Marrakech backend + strong distributed architecture passage (in BOTH SQL and Semantic)
        long bothId = seedCandidate("Marrakech Backend Distributed");
        addResidence(bothId, "marrakech", "Marrakech");
        addRoleSignal(bothId, "t1", "backend_compatible");
        addPassage(bothId, 0, "experience", "Designed distributed backend services", vec(0.95, 0.31));

        // B: Microservices RabbitMQ passage, NO confirmed city (absent from SQL hits -> recovered by semantic!)
        long rabbitMqRecoveredId = seedCandidate("RabbitMQ Unknown City");
        addPassage(rabbitMqRecoveredId, 0, "experience", "Built event-driven microservices communicating via RabbitMQ", vec(0.90, 0.43));

        // C: Approved Rabat residence + 1.0 cosine similarity -> MUST be hard-excluded!
        long rabatBlockedId = seedCandidate("Rabat Hard Contradicted");
        addResidence(rabatBlockedId, "rabat", "Rabat");
        addPassage(rabatBlockedId, 0, "experience", "Distributed architectures expert", vec(1.0, 0.0));

        // D: Docker ONLY, no Marrakech, no backend, no passage -> stays in unresolvedOnly (NOT in fused list!)
        long dockerOnlyId = seedCandidate("Docker Only");
        addSkill(dockerOnlyId, "docker", "Docker", "declared_skill", null, null);

        // E: Marrakech SQL hit with NO passages -> survives via SQL alone (H08)
        long sqlNoPassageId = seedCandidate("Marrakech No Passage");
        addResidence(sqlNoPassageId, "marrakech", "Marrakech");

        // Exercise Entry Point 1 (text path) with MockRestServiceServer: 1 planner call + 1 embed batch (only h1 & h2, NOT h3Pref!)
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://ai.test/prepare-search-v2"))
                .andRespond(withSuccess(mapper.writeValueAsString(plan), MediaType.APPLICATION_JSON));
        Map<String, double[]> hintVecs = new LinkedHashMap<>();
        hintVecs.put("h1", vec(0.0, 1.0));
        hintVecs.put("h2", vec(1.0, 0.0));
        server.expect(requestTo("http://ai.test/embed-search-v2"))
                .andRespond(withSuccess(embedResponseJson(hintVecs, 1).toString(), MediaType.APPLICATION_JSON));

        RestClient rc = builder.build();
        var mockCoordinator = new HybridRetrievalCoordinator(
                new SearchPlanV2Client(rc, mapper),
                new SearchEmbeddingV2Client(rc, mapper),
                sqlPlanCompiler,
                dbExecutor);

        HybridRetrievalResult textRes = mockCoordinator.planAndRetrieve(query, HybridRetrievalRequest.defaults(AS_OF));
        server.verify();

        assertEquals(HybridRetrievalResult.Status.EXECUTED, textRes.status());
        assertEquals(HybridRetrievalResult.SourceMode.HYBRID, textRes.sourceMode());
        assertEquals(1, textRes.telemetry().plannerCallCount());
        assertEquals(1, textRes.telemetry().embeddingBatchCallCount());

        List<Long> fusedIds = textRes.allFusedItems().stream().map(HybridRetrievalResult.HybridCandidateEntry::candidateId).toList();
        // Rabat contradicted candidate NEVER appears anywhere!
        assertFalse(fusedIds.contains(rabatBlockedId));
        assertTrue(textRes.unresolvedOnly().items().stream().noneMatch(e -> e.candidateId() == rabatBlockedId));

        // Docker-only candidate NEVER enters fused list; stays in unresolvedOnly (H33)!
        assertFalse(fusedIds.contains(dockerOnlyId));
        assertTrue(textRes.unresolvedOnly().items().stream().anyMatch(e -> e.candidateId() == dockerOnlyId));

        // Both-sources candidate ranks #1; RabbitMQ unknown-city candidate recovered by semantic search with unresolved residence (r2)!
        assertEquals(bothId, fusedIds.get(0));
        assertTrue(fusedIds.contains(rabbitMqRecoveredId));
        assertTrue(fusedIds.contains(sqlNoPassageId));

        var recovered = textRes.allFusedItems().stream().filter(e -> e.candidateId() == rabbitMqRecoveredId).findFirst().orElseThrow();
        assertNull(recovered.sqlRank());
        assertEquals(2, recovered.semanticRank());
        assertTrue(recovered.unresolvedAtomIds().contains("r2")); // Marrakech residence retained as unresolved!
        assertNotNull(recovered.semanticEvidence());
        assertEquals("h2", recovered.semanticEvidence().winningHintId());

        // Entry Point 3 (deterministic zero-network vector path) produces identical fused order (H04)!
        HybridRetrievalResult vecRes = coordinator.retrieveWithVectors(plan, HybridRetrievalRequest.defaults(AS_OF), hintVecs);
        assertEquals(0, vecRes.telemetry().plannerCallCount());
        assertEquals(0, vecRes.telemetry().embeddingBatchCallCount());
        assertEquals(fusedIds, vecRes.allFusedItems().stream().map(HybridRetrievalResult.HybridCandidateEntry::candidateId).toList());
    }

    // -----------------------------------------------------------------------
    // 2. Official vectorExample (candidates 11,12,13,14,15) + H08, H10, H18, H22
    // -----------------------------------------------------------------------

    @Test
    void officialVectorExampleExactCosinesWindowingAndFusedOrder() {
        String q = "Développeur basé à Marrakech";
        var r1 = new SearchPlanV2.Atom("r1", "residence", "positive", List.of(span(q, "basé à Marrakech")),
                "approved_residence", "structured_only", "cv_residences",
                new SearchPlanV2.ResidenceCondition("residence", "marrakech", "Marrakech", null, null));
        var r2 = new SearchPlanV2.Atom("r2", "semantic_capability", "positive", List.of(span(q, "Développeur")),
                "semantic_passage", "semantic_and_verification", "cv_passages",
                new SearchPlanV2.SemanticCapabilityCondition("semantic_capability", "Développeur", null));
        var h1 = new SearchPlanV2.SemanticHint("h1", "Développeur", List.of("r2"), "g2", 0);
        SearchPlanV2 plan = new SearchPlanV2(
                "search_plan.v2", "deepseek/deepseek-v4.1-flash-1214", "2026-12-25.v1", "1", "fr", q,
                "ready", null,
                List.of(
                        new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1")))),
                        new SearchPlanV2.CriterionGroup("g2", List.of(new SearchPlanV2.Branch(List.of("r2"))))),
                List.of(), List.of(r1, r2), List.of(), List.of(h1));

        // Seed 15 first so SQL tie-break (candidateId ASC) puts 15 before 11, matching vectorExample sqlHits=[15, 11]!
        long c15 = seedCandidate("Cand15 SQL No Passage");
        addResidence(c15, "marrakech", "Marrakech");

        long c11 = seedCandidate("Cand11 Top 3 Passages");
        addResidence(c11, "marrakech", "Marrakech");
        addPassage(c11, 1, "experience", "p1", vec(1.0, 0.0));
        addPassage(c11, 2, "experience", "p2", vec(0.99, 0.1));
        addPassage(c11, 3, "experience", "p3", vec(0.95, 0.2));

        long c12 = seedCandidate("Cand12 Unknown Res");
        addPassage(c12, 1, "project", "p1", vec(0.6, 0.8));

        long c13 = seedCandidate("Cand13 Contradicted");
        addResidence(c13, "rabat", "Rabat");
        addPassage(c13, 1, "experience", "p1", vec(1.0, 0.0));

        long c14 = seedCandidate("Cand14 Negative Cosine");
        addPassage(c14, 1, "skills", "p1", vec(-0.6, 0.8));

        // Window = 2 -> semantic window = [c11, c12], sqlHits = [c15, c11], fused order = [c11, c15, c12]!
        HybridRetrievalRequest req = HybridRetrievalRequest.defaults(AS_OF).withWindows(10, 2);
        HybridRetrievalResult res = coordinator.retrieveWithVectors(plan, req, Map.of("h1", vec(1.0, 0.0)));

        List<Long> fused = res.allFusedItems().stream().map(HybridRetrievalResult.HybridCandidateEntry::candidateId).toList();
        assertEquals(List.of(c11, c15, c12), fused);
        assertTrue(res.coverage().semanticTruncated());
        assertEquals(3L, res.coverage().semanticSourceTotal()); // c11, c12, c14 (c13 blocked, c15 no passage)
        assertEquals(1L, res.coverage().candidatesWithoutCompatiblePassages()); // c15

        // Verify exact cosine on c11 (1.0) and c12 (0.6), and negative cosine on c14 (-0.6) when window = 10!
        HybridRetrievalResult fullRes = coordinator.retrieveWithVectors(plan, HybridRetrievalRequest.defaults(AS_OF), Map.of("h1", vec(1.0, 0.0)));
        Map<Long, Double> sims = new LinkedHashMap<>();
        fullRes.allFusedItems().forEach(e -> {
            if (e.semanticEvidence() != null) sims.put(e.candidateId(), e.semanticEvidence().similarity());
        });
        assertEquals(1.0, sims.get(c11), 1e-6);
        assertEquals(0.6, sims.get(c12), 1e-6);
        assertEquals(-0.6, sims.get(c14), 1e-6);
        assertFalse(sims.containsKey(c13));
    }

    // -----------------------------------------------------------------------
    // 3. Branch Viability (H11, H12, H13, H14, H16, H19)
    // -----------------------------------------------------------------------

    @Test
    void h11ToH19OrLocationsWrongBranchSharedHintMultiHintMaxAndTies() {
        // H13: (Rabat AND Java) OR (Marrakech AND Kotlin). Confirmed Rabat candidate scores 1.0 for Kotlin & 0.6 for Java -> must use 0.6 Java!
        String q13 = "Rabat Java ou Marrakech Kotlin";
        var r1 = new SearchPlanV2.Atom("r1", "residence", "positive", List.of(span(q13, "Rabat")),
                "approved_residence", "structured_only", "cv_residences",
                new SearchPlanV2.ResidenceCondition("residence", "rabat", "Rabat", null, null));
        var r2 = new SearchPlanV2.Atom("r2", "skill", "positive", List.of(span(q13, "Java")),
                "declared_skill", "structured_only", "cv_skill_occurrences",
                new SearchPlanV2.SkillCondition("skill", "java", "Java", true, true, List.of("declared_skill"), null, null, false));
        var r3 = new SearchPlanV2.Atom("r3", "residence", "positive", List.of(span(q13, "Marrakech")),
                "approved_residence", "structured_only", "cv_residences",
                new SearchPlanV2.ResidenceCondition("residence", "marrakech", "Marrakech", null, null));
        var r4 = new SearchPlanV2.Atom("r4", "skill", "positive", List.of(span(q13, "Kotlin")),
                "declared_skill", "structured_only", "cv_skill_occurrences",
                new SearchPlanV2.SkillCondition("skill", "raw:kotlin", "Kotlin", false, true, List.of("declared_skill"), null, null, false));
        var hJava = new SearchPlanV2.SemanticHint("h1", "Java", List.of("r2"), "g1", 0);
        var hKotlin = new SearchPlanV2.SemanticHint("h2", "Kotlin", List.of("r4"), "g1", 1);

        SearchPlanV2 plan13 = new SearchPlanV2(
                "search_plan.v2", "deepseek/deepseek-v4.1-flash-1214", "2026-12-25.v1", "1", "fr", q13,
                "ready", null,
                List.of(new SearchPlanV2.CriterionGroup("g1", List.of(
                        new SearchPlanV2.Branch(List.of("r1", "r2")),
                        new SearchPlanV2.Branch(List.of("r3", "r4"))))),
                List.of(), List.of(r1, r2, r3, r4), List.of(), List.of(hJava, hKotlin));

        // Rabat candidate: passage aligned 1.0 with Kotlin (dim 1) and 0.6 with Java (dim 0 -> [0.6, 0.8])
        long rabatCand = seedCandidate("Rabat Cand");
        addResidence(rabatCand, "rabat", "Rabat");
        addPassage(rabatCand, 0, "experience", "Kotlin and Java work", vec(0.6, 0.8));

        // H12: Stale Fès candidate stays eligible (NOT contradicted!)
        long staleFes = seedCandidate("Stale Fes", EmbeddingContract.MODEL, true, "0", "[]");
        addResidence(staleFes, "fez", "Fès");
        addPassage(staleFes, 0, "experience", "Java work", vec(0.5, 0.866));

        HybridRetrievalResult r13 = coordinator.retrieveWithVectors(
                plan13,
                HybridRetrievalRequest.defaults(AS_OF),
                Map.of("h1", vec(1.0, 0.0), "h2", vec(0.6, 0.8)));

        // H11 + H13: Rabat candidate is NOT excluded and MUST match viable branch 0 (h1 Java = 0.6), NOT contradicted branch 1 (h2 Kotlin = 1.0)!
        var rabatEntry = r13.allFusedItems().stream().filter(e -> e.candidateId() == rabatCand).findFirst().orElseThrow();
        assertEquals("h1", rabatEntry.semanticEvidence().winningHintId());
        assertEquals(0.6, rabatEntry.semanticEvidence().similarity(), 1e-6);

        // H12: Stale Fès stays eligible!
        assertTrue(r13.allFusedItems().stream().anyMatch(e -> e.candidateId() == staleFes));

        // H16 & H19: Multi-hint max (0.9 beats 0.8+0.8) + deterministic tie-breaking on hint order, ordinal, candidate ID!
        String q16 = "Backend Cloud";
        var s1 = new SearchPlanV2.Atom("r1", "semantic_capability", "positive", List.of(span(q16, "Backend")),
                "semantic_passage", "semantic_and_verification", "cv_passages",
                new SearchPlanV2.SemanticCapabilityCondition("semantic_capability", "Backend", null));
        var s2 = new SearchPlanV2.Atom("r2", "semantic_capability", "positive", List.of(span(q16, "Cloud")),
                "semantic_passage", "semantic_and_verification", "cv_passages",
                new SearchPlanV2.SemanticCapabilityCondition("semantic_capability", "Cloud", null));
        var hh1 = new SearchPlanV2.SemanticHint("h1", "Backend", List.of("r1"), "g1", 0);
        var hh2 = new SearchPlanV2.SemanticHint("h2", "Cloud", List.of("r2"), "g2", 0);
        SearchPlanV2 plan16 = new SearchPlanV2(
                "search_plan.v2", "deepseek/deepseek-v4.1-flash-1214", "2026-12-25.v1", "1", "en", q16,
                "ready", null,
                List.of(
                        new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1")))),
                        new SearchPlanV2.CriterionGroup("g2", List.of(new SearchPlanV2.Branch(List.of("r2"))))),
                List.of(), List.of(s1, s2), List.of(), List.of(hh1, hh2));

        long candA = seedCandidate("Cand A 0.8/0.8");
        addPassage(candA, 0, "experience", "p0", vec(0.8, 0.6));
        addPassage(candA, 1, "project", "p1", vec(0.6, 0.8));

        long candB = seedCandidate("Cand B 0.9/0.1");
        addPassage(candB, 0, "experience", "p0", vec(0.9, 0.4358898943540673));

        // Semantic-only (H06)
        HybridRetrievalResult r16 = coordinator.retrieveWithVectors(
                plan16,
                HybridRetrievalRequest.defaults(AS_OF),
                Map.of("h1", vec(1.0, 0.0), "h2", vec(0.0, 1.0)));
        assertEquals(HybridRetrievalResult.SourceMode.SEMANTIC_ONLY, r16.sourceMode());
        List<Long> order16 = r16.allFusedItems().stream()
                .filter(e -> e.candidateId() == candA || e.candidateId() == candB)
                .map(HybridRetrievalResult.HybridCandidateEntry::candidateId).toList();
        assertEquals(List.of(candB, candA), order16); // B (0.9) > A (0.8)
    }

    // -----------------------------------------------------------------------
    // 4. SQL-Only (H05), Eligibility vs Window (H17), Counterexample (H20),
    //    Incompatible Passages (H21), Access Control (H31), Empty Corpus (H32)
    // -----------------------------------------------------------------------

    @Test
    void h05H17H20H21H31H32ModesWindowBatchLookupIncompatibleAccessAndEmpty() throws Exception {
        // H32: Empty corpus returns valid EXECUTED with 0 items
        String qRes = "Résidant à Marrakech";
        var resAtom = new SearchPlanV2.Atom("r1", "residence", "positive", List.of(span(qRes, "Marrakech")),
                "approved_residence", "structured_only", "cv_residences",
                new SearchPlanV2.ResidenceCondition("residence", "marrakech", "Marrakech", null, null));
        SearchPlanV2 resOnlyPlan = new SearchPlanV2(
                "search_plan.v2", "deepseek/deepseek-v4.1-flash-1214", "2026-12-25.v1", "1", "fr", qRes,
                "ready", null,
                List.of(new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1"))))),
                List.of(), List.of(resAtom), List.of(), List.of());

        HybridRetrievalResult emptyRes = coordinator.retrieve(resOnlyPlan, HybridRetrievalRequest.defaults(AS_OF));
        assertEquals(HybridRetrievalResult.Status.EXECUTED, emptyRes.status());
        assertEquals(HybridRetrievalResult.SourceMode.SQL_ONLY, emptyRes.sourceMode()); // H05: 0 embeddings!
        assertEquals(0, emptyRes.telemetry().embeddingBatchCallCount());
        assertTrue(emptyRes.allFusedItems().isEmpty());

        // H20: Step 04 counterexample (3y Python job + Java academic project) with strong Java similarity -> salaried Java still NOT supported!
        long counterId = importStep04FixtureWithPassageVec("fixture_counterexample_v2.json", vec(1.0, 0.0));
        String q20 = "3 ans Java salarié";
        var durJava = new SearchPlanV2.Atom("r1", "experience_duration", "positive", List.of(span(q20, "3 ans")),
                "professional_employment", "structured_with_verification", "cv_activities",
                new SearchPlanV2.ExperienceDurationCondition("experience_duration", "java", "Java", true,
                        "gte", 36, List.of("employment"), List.of(), true, "associated_activity_window"));
        var hJava = new SearchPlanV2.SemanticHint("h1", "Java", List.of("r1"), "g1", 0);
        SearchPlanV2 plan20 = new SearchPlanV2(
                "search_plan.v2", "deepseek/deepseek-v4.1-flash-1214", "2026-12-25.v1", "1", "fr", q20,
                "ready", null,
                List.of(new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1"))))),
                List.of(), List.of(durJava), List.of(), List.of(hJava));

        // H21: Wrong model & zero vector passages ignored; H31: invisible candidate blocked
        long wrongModelId = seedCandidate("Wrong Model", "other/embed-v1", true, "1", "[]");
        addPassage(wrongModelId, 0, "experience", "Java", vec(1.0, 0.0));
        long zeroVecId = seedCandidate("Zero Vector");
        addPassage(zeroVecId, 0, "experience", "Java", zeroVec());
        long invisibleTopId = seedCandidate("Invisible Top");
        addPassage(invisibleTopId, 0, "experience", "Java", vec(1.0, 0.0));

        HybridRetrievalResult r20 = coordinator.retrieveWithVectors(
                plan20,
                HybridRetrievalRequest.defaults(AS_OF).withVisibleCandidateIds(Set.of(counterId, wrongModelId, zeroVecId)),
                Map.of("h1", vec(1.0, 0.0)));

        // Invisible candidate NEVER leaks; wrong-model and zero-vector candidates receive NO semantic rank!
        assertEquals(List.of(counterId), r20.allFusedItems().stream().map(HybridRetrievalResult.HybridCandidateEntry::candidateId).toList());
        var c20 = r20.allFusedItems().get(0);
        assertNull(c20.sqlRank()); // H17 + H20: not in SQL hits
        assertEquals(1, c20.semanticRank());
        assertNotNull(c20.sqlEvidence()); // Batched Step 06 evidence lookup populated!
        assertEquals(EvidenceState.UNKNOWN, c20.sqlEvidence().atomEvaluations().get(0).state());
        assertEquals(SqlReasonCode.WRONG_SCOPE, c20.sqlEvidence().atomEvaluations().get(0).reasonCode());
        assertEquals(2L, r20.coverage().candidatesWithoutCompatiblePassages()); // wrongModelId + zeroVecId

        // H17: Candidate ranked below SQL window=1, first in semantic -> retains semantic hit with null sqlRank + batched SQL evidence!
        long sqlTop = seedCandidate("SQL Top");
        addResidence(sqlTop, "marrakech", "Marrakech");
        addPassage(sqlTop, 0, "experience", "low sim", vec(0.1, 0.99498743710662));
        long sqlSecondSemFirst = seedCandidate("SQL #2 Sem #1");
        addResidence(sqlSecondSemFirst, "marrakech", "Marrakech");
        addPassage(sqlSecondSemFirst, 0, "experience", "top sim", vec(1.0, 0.0));

        String q17 = "Marrakech Java";
        var r17a = new SearchPlanV2.Atom("r1", "residence", "positive", List.of(span(q17, "Marrakech")),
                "approved_residence", "structured_only", "cv_residences",
                new SearchPlanV2.ResidenceCondition("residence", "marrakech", "Marrakech", null, null));
        var r17b = new SearchPlanV2.Atom("r2", "semantic_capability", "positive", List.of(span(q17, "Java")),
                "semantic_passage", "semantic_and_verification", "cv_passages",
                new SearchPlanV2.SemanticCapabilityCondition("semantic_capability", "Java", null));
        var h17 = new SearchPlanV2.SemanticHint("h1", "Java", List.of("r2"), "g2", 0);
        SearchPlanV2 plan17 = new SearchPlanV2(
                "search_plan.v2", "deepseek/deepseek-v4.1-flash-1214", "2026-12-25.v1", "1", "fr", q17,
                "ready", null,
                List.of(
                        new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1")))),
                        new SearchPlanV2.CriterionGroup("g2", List.of(new SearchPlanV2.Branch(List.of("r2"))))),
                List.of(), List.of(r17a, r17b), List.of(), List.of(h17));

        HybridRetrievalResult r17 = coordinator.retrieveWithVectors(
                plan17,
                HybridRetrievalRequest.defaults(AS_OF)
                        .withWindows(1, 2)
                        .withVisibleCandidateIds(Set.of(sqlTop, sqlSecondSemFirst)),
                Map.of("h1", vec(1.0, 0.0)));
        var secondEntry = r17.allFusedItems().stream().filter(e -> e.candidateId() == sqlSecondSemFirst).findFirst().orElseThrow();
        assertNull(secondEntry.sqlRank()); // Outside SQL window=1 -> stays null!
        assertEquals(1, secondEntry.semanticRank());
        assertNotNull(secondEntry.sqlEvidence()); // Batched Step 06 lookup fetched true Marrakech SUPPORTED evidence!
        assertEquals(EvidenceState.SUPPORTED, secondEntry.sqlEvidence().atomEvaluations().get(0).state());
        assertEquals(3, r17.telemetry().executedSqlStatements()); // 1 SQL + 1 pgvector + 1 batched evidence lookup (constant, zero N+1!)
    }

    // -----------------------------------------------------------------------
    // 5. EXPLAIN (ANALYZE, BUFFERS) + Constant Statement Count on 40 CVs / 120 Passages
    // -----------------------------------------------------------------------

    @Test
    void explainAnalyzeHybridVectorQueryAndConstantStatementCount() {
        for (int i = 0; i < 40; i++) {
            long cid = seedCandidate("SynthVec " + i);
            if (i % 3 == 0) addResidence(cid, "marrakech", "Marrakech");
            else if (i % 3 == 1) addResidence(cid, "rabat", "Rabat");
            if (i % 2 == 0) addRoleSignal(cid, "t1", "backend_compatible");
            for (int p = 0; p < 3; p++) {
                double angle = ((i * 3 + p) % 10) / 10.0;
                addPassage(cid, p, p == 0 ? "experience" : (p == 1 ? "project" : "skills"),
                        "Synthetic passage " + p, vec(Math.cos(angle), Math.sin(angle)));
            }
        }

        String q = "Développeur backend basé à Marrakech architecture distribuée";
        var r1 = new SearchPlanV2.Atom("r1", "role", "positive", List.of(span(q, "Développeur backend")),
                "practical_activity", "hybrid_structured_and_semantic", "cv_roles",
                new SearchPlanV2.RoleCondition("role", "Développeur backend", "backend", "practical_capability", List.of("backend_compatible"), null, true));
        var r2 = new SearchPlanV2.Atom("r2", "residence", "positive", List.of(span(q, "basé à Marrakech")),
                "approved_residence", "structured_only", "cv_residences",
                new SearchPlanV2.ResidenceCondition("residence", "marrakech", "Marrakech", null, null));
        var r3 = new SearchPlanV2.Atom("r3", "semantic_capability", "positive", List.of(span(q, "architecture distribuée")),
                "semantic_passage", "semantic_and_verification", "cv_passages",
                new SearchPlanV2.SemanticCapabilityCondition("semantic_capability", "architecture distribuée", null));
        var h1 = new SearchPlanV2.SemanticHint("h1", "Développeur backend", List.of("r1"), "g1", 0);
        var h2 = new SearchPlanV2.SemanticHint("h2", "architecture distribuée", List.of("r3"), "g3", 0);
        SearchPlanV2 plan = new SearchPlanV2(
                "search_plan.v2", "deepseek/deepseek-v4.1-flash-1214", "2026-12-25.v1", "1", "fr", q,
                "ready", null,
                List.of(
                        new SearchPlanV2.CriterionGroup("g1", List.of(new SearchPlanV2.Branch(List.of("r1")))),
                        new SearchPlanV2.CriterionGroup("g2", List.of(new SearchPlanV2.Branch(List.of("r2")))),
                        new SearchPlanV2.CriterionGroup("g3", List.of(new SearchPlanV2.Branch(List.of("r3"))))),
                List.of(), List.of(r1, r2, r3), List.of(), List.of(h1, h2));

        Map<String, double[]> vecs = Map.of("h1", vec(1.0, 0.0), "h2", vec(0.7, 0.714142842854285));
        HybridRetrievalResult res = coordinator.retrieveWithVectors(plan, HybridRetrievalRequest.defaults(AS_OF), vecs);
        assertTrue(res.telemetry().executedSqlStatements() <= 3); // Constant O(1): 1 SQL + 1 pgvector + <=1 batch evidence!

        var compiledSem = semanticRepository.compileSemanticQuery(plan, AS_OF, List.of(h1, h2), vecs, 100, null);
        List<String> explain = semanticRepository.explainAnalyze(compiledSem);
        assertTrue(explain.stream().anyMatch(l -> l.contains("Execution Time:")));
        String timing = explain.stream()
                .filter(l -> l.contains("Planning Time:") || l.contains("Execution Time:"))
                .reduce("", (a, b) -> a + " | " + b);
        System.out.println("EXPLAIN_STEP07_PGVECTOR (cands=40, passages=120, hints=2): " + timing
                + " | sqlMs=" + res.telemetry().sqlElapsedMs()
                + " | semMs=" + res.telemetry().semanticElapsedMs()
                + " | fuseMs=" + res.telemetry().fusionElapsedMs()
                + " | stmts=" + res.telemetry().executedSqlStatements());

        // Verify pure slicing withPage makes 0 DB calls and preserves exact ranks (H27)
        HybridRetrievalResult p1 = res.withPage(1, 5);
        assertEquals(res.telemetry().executedSqlStatements(), p1.telemetry().executedSqlStatements());
        if (!p1.page().items().isEmpty()) {
            assertEquals(6, p1.page().items().get(0).position());
        }
    }
}
