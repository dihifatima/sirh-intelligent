package ma.sirh.backend.search.v2.verification;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import ma.sirh.backend.ingestion.CandidateImportService;
import ma.sirh.backend.search.v2.planning.SearchPlanV2;
import ma.sirh.backend.search.v2.retrieval.HybridRetrievalCoordinator;
import ma.sirh.backend.search.v2.retrieval.HybridRetrievalRequest;
import ma.sirh.backend.search.v2.retrieval.HybridRetrievalResult;
import ma.sirh.backend.shared.CvFactProjection;
import ma.sirh.backend.shared.EmbeddingContract;
import ma.sirh.backend.shared.EmbeddingVectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Real PostgreSQL 16 + pgvector + Flyway V9 integration tests & offline end-to-end
 * demonstration for STEP 08 covering:
 * - V37: deleted candidate, modified CV revision fingerprint, and revoked authorization
 * - V06: candidate with missing cv_fact_sets projection verified conservatively via original evidence
 * - Complete offline end-to-end V2 search pipeline (Step 05 plan -> Step 06 SQL -> Step 07 pgvector RRF
 *   -> Step 08 batched evidence loader + deterministic-first + mocked selective AI verification)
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
class VerificationV2PostgresIntegrationTest {
    private static final LocalDate AS_OF = LocalDate.of(2025, 1, 1);

    @Autowired HybridRetrievalCoordinator hybridCoordinator;
    @Autowired VerificationEvidenceLoader evidenceLoader;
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

    private static String pgVecString(double[] v) {
        StringBuilder sb = new StringBuilder(v.length * 4 + 2).append('[');
        for (int i = 0; i < v.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(v[i]);
        }
        return sb.append(']').toString();
    }

    private long seedCandidate(
            String name,
            String city,
            String profileJson,
            String blocksJson,
            boolean withFacts,
            String cityKey,
            String langCefr,
            boolean hasDocker,
            boolean hasKubernetes,
            double[] passageVec,
            String passageText) {
        long cid = jdbc.queryForObject(
                "INSERT INTO candidates(job_id, pdf_sha256, full_name, city) VALUES (?, ?, ?, ?) RETURNING id",
                Long.class, UUID.randomUUID(), uniqueHash('a'), name, city);
        jdbc.update(
                """
                INSERT INTO cv_analyses(candidate_id, profile, blocks, embedding_model, embedding_dimensions)
                VALUES (?, CAST(? AS jsonb), CAST(? AS jsonb), ?, 4096)
                """,
                cid, profileJson, blocksJson, EmbeddingContract.MODEL);
        if (withFacts) {
            jdbc.update(
                    """
                    INSERT INTO cv_fact_sets(
                        candidate_id, schema_version, extraction_model,
                        normalization_version, rules_version, projection_version,
                        source_fingerprint, issues
                    ) VALUES (?, ?, 'deepseek/deepseek-v4.1-flash-1214', ?, ?, ?, ?, '[]'::jsonb)
                    """,
                    cid,
                    CvFactProjection.SUPPORTED_SCHEMA_VERSION,
                    CvFactProjection.SUPPORTED_NORMALIZATION_VERSION,
                    CvFactProjection.SUPPORTED_RULES_VERSION,
                    CvFactProjection.PROJECTION_VERSION,
                    uniqueHash('f'));
            if (cityKey != null) {
                jdbc.update(
                        "INSERT INTO cv_residences(candidate_id, city_key, city_display, city_pointer, city_block_id) VALUES (?, ?, ?, '/residence_city', 1)",
                        cid, cityKey, city);
            }
            if (langCefr != null) {
                jdbc.update(
                        """
                        INSERT INTO cv_languages(candidate_id, occurrence_id, language_code, display_name, known_code, cefr_level, has_conflict, name_pointer, name_block_id)
                        VALUES (?, 'l1', 'fr', 'Français', true, ?, false, '/sections/0/languages/0/name', 1)
                        """,
                        cid, langCefr);
            }
            if (hasDocker) {
                jdbc.update(
                        "INSERT INTO cv_skill_facts(candidate_id, canonical_key, display_name, known_alias, declared, needs_review, contexts) VALUES (?, 'docker', 'Docker', true, true, false, '[\"declared_skill\"]'::jsonb)",
                        cid);
                jdbc.update(
                        "INSERT INTO cv_skill_occurrences(candidate_id, canonical_key, context, evidence_pointer, evidence_block_id) VALUES (?, 'docker', 'declared_skill', '/sections/0/declared_skills/0', 1)",
                        cid);
            }
            if (hasKubernetes) {
                jdbc.update(
                        "INSERT INTO cv_skill_facts(candidate_id, canonical_key, display_name, known_alias, declared, needs_review, contexts) VALUES (?, 'kubernetes', 'Kubernetes', true, true, false, '[\"declared_skill\"]'::jsonb)",
                        cid);
                jdbc.update(
                        "INSERT INTO cv_skill_occurrences(candidate_id, canonical_key, context, evidence_pointer, evidence_block_id) VALUES (?, 'kubernetes', 'declared_skill', '/sections/0/declared_skills/1', 1)",
                        cid);
            }
        }
        if (passageVec != null) {
            jdbc.update(
                    """
                    INSERT INTO cv_passages(candidate_id, ordinal, section, text, page_refs, embedding)
                    VALUES (?, 0, 'project', ?, '[{"block_id":2,"pages":[1]}]'::jsonb, CAST(? AS vector))
                    """,
                    cid, passageText, pgVecString(passageVec));
        }
        return cid;
    }

    private String readResource(String path) throws IOException {
        try (InputStream is = getClass().getClassLoader().getResourceAsStream(path)) {
            assertNotNull(is, "Missing resource: " + path);
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void v37AccessAndFreshnessAndV06MissingProjectionInRealPostgres() throws Exception {
        String profBase = "{\"name\":\"Cand A\",\"email\":\"private@example.invalid\",\"sections\":[{\"kind\":\"project\",\"block_ids\":[1],\"text\":\"Event-driven microservices Kafka\",\"pages\":[1]}]}";
        String blocksBase = "[{\"id\":1,\"text\":\"Event-driven microservices Kafka\",\"pages\":[1]}]";

        long cValid = seedCandidate("Valid Cand", "Marrakech", profBase, blocksBase, true, "marrakech", "C1", true, false, vec(1, 0), "Kafka");
        long cDeleted = seedCandidate("Deleted Cand", "Marrakech", profBase, blocksBase, true, "marrakech", "C1", true, false, vec(0.9, 0.1), "Kafka");
        long cStale = seedCandidate("Stale Cand", "Marrakech", profBase, blocksBase, true, "marrakech", "C1", true, false, vec(0.8, 0.2), "Kafka");
        long cUnauth = seedCandidate("Secret Unauth Cand", "Marrakech", profBase, blocksBase, true, "marrakech", "C1", true, false, vec(0.7, 0.3), "Kafka");
        long cNoFacts = seedCandidate("No Facts Cand", null, profBase, blocksBase, false, null, null, false, false, vec(0.85, 0.15), "Event-driven microservices Kafka");

        // Capture revision fingerprints at Step 07 shortlist time
        Map<Long, String> snapshotFps = evidenceLoader.captureFingerprints(
                List.of(cValid, cDeleted, cStale, cUnauth, cNoFacts));

        // Mutate DB between Step 07 and Step 08:
        // 1. Delete cDeleted
        jdbc.update("DELETE FROM candidates WHERE id = ?", cDeleted);
        // 2. Modify cStale's stored CV analysis
        jdbc.update(
                "UPDATE cv_analyses SET profile = '{\"name\":\"Stale Cand Revised\",\"sections\":[]}'::jsonb WHERE candidate_id = ?",
                cStale);

        // 3. Revoke authorization for cUnauth
        Set<Long> authorized = Set.of(cValid, cDeleted, cStale, cNoFacts);

        // Single batched read-only DB query!
        VerificationEvidenceLoader.BatchLoadResult batch = evidenceLoader.loadBatch(
                List.of(cValid, cDeleted, cStale, cUnauth, cNoFacts),
                authorized,
                snapshotFps);

        assertEquals(1, batch.executedSqlStatements(), "Must execute strictly 1 batched DB query (no N+1)");
        assertEquals(VerificationEvidenceLoader.LoadStatus.LOADED, batch.byCandidateId().get(cValid).status());
        assertEquals(VerificationEvidenceLoader.LoadStatus.NOT_FOUND, batch.byCandidateId().get(cDeleted).status());
        assertEquals(VerificationEvidenceLoader.LoadStatus.STALE_REVISION, batch.byCandidateId().get(cStale).status());
        assertEquals(VerificationEvidenceLoader.LoadStatus.UNAUTHORIZED, batch.byCandidateId().get(cUnauth).status());
        // Zero private data leaked for unauthorized / deleted / stale candidates!
        assertNull(batch.byCandidateId().get(cUnauth).candidateName());
        assertNull(batch.byCandidateId().get(cUnauth).profile());
        assertNull(batch.byCandidateId().get(cStale).profile());

        // V06: cNoFacts has no cv_fact_sets row -> loaded with factsMissing=true, original profile preserved!
        VerificationEvidenceLoader.LoadedCandidateEvidence noFactsEv = batch.byCandidateId().get(cNoFacts);
        assertEquals(VerificationEvidenceLoader.LoadStatus.LOADED, noFactsEv.status());
        assertTrue(noFactsEv.factsMissing());
        assertFalse(noFactsEv.factsReliable());
        assertTrue(noFactsEv.profile().toString().contains("Event-driven microservices Kafka"));
    }

    @Test
    void fullEndToEndOfflineV2PipelineDemonstrationOnRealPostgresAndPgvector() throws Exception {
        // Load golden Step 05 ready plan (residence Marrakech, French >= B2, Backend practical,
        // Distributed systems OR Kubernetes, preference Docker) and attach semantic hint for pgvector.
        JsonNode golden = mapper.readTree(readResource("fixtures/search_v2/step08_golden_verify_response.json"));
        ObjectNode planObj = (ObjectNode) golden.get("plan").deepCopy();
        ArrayNode hints = mapper.createArrayNode();
        ObjectNode h1 = mapper.createObjectNode();
        h1.put("id", "h1");
        h1.put("text", "systèmes distribués");
        h1.set("atom_ids", mapper.createArrayNode().add("r4"));
        h1.put("group_id", "g4");
        h1.put("branch_index", 0);
        hints.add(h1);
        planObj.set("semantic_hints", hints);
        SearchPlanV2 plan = mapper.treeToValue(planObj, SearchPlanV2.class);
        plan.validate(null);

        String baseBlocks = "[{\"id\":1,\"text\":\"Réside à Marrakech\",\"pages\":[1]},{\"id\":2,\"text\":\"API backend et systèmes distribués\",\"pages\":[1]}]";
        String baseProfile = "{\"name\":\"Demo\",\"sections\":[{\"kind\":\"project\",\"block_ids\":[2],\"text\":\"API backend et systèmes distribués\",\"pages\":[1]}]}";

        // Seed 6 distinct candidates exercising every required demo scenario:
        // 1. Deterministic match (SQL + semantic, has Kubernetes so OR g4 short-circuits; 0 AI calls in demo sim)
        long cDetOr = seedCandidate("Cand Det-OR-K8s", "Marrakech", baseProfile, baseBlocks, true, "marrakech", "C1", true, true, vec(0.95, 0.05), "API backend Kubernetes");
        // 2. Contextual match with literal quote (SQL + semantic, Docker preference, 1 batched AI call)
        long cCtxMatch = seedCandidate("Cand Contextual-Match", "Marrakech", baseProfile, baseBlocks, true, "marrakech", "C1", true, false, vec(0.99, 0.01), "API backend et systèmes distribués");
        // 3. Unresolved duration / language needs_review (0 AI calls)
        long cNeedsReview = seedCandidate("Cand Needs-Review", "Marrakech", baseProfile, baseBlocks, true, "marrakech", null, false, false, vec(0.70, 0.30), "Backend");
        // 4. Requirement failure (wrong city Casablanca -> filtered or fails)
        long cFail = seedCandidate("Cand Fails-Req", "Marrakech", baseProfile, baseBlocks, true, "marrakech", "B1", false, false, vec(0.60, 0.40), "Frontend HTML");
        // 5. SQL-only candidate (no pgvector passage at all!)
        long cSqlOnly = seedCandidate("Cand SQL-Only", "Marrakech", baseProfile, baseBlocks, true, "marrakech", "C2", false, true, null, null);
        // 6. Semantic-only candidate (no cv_fact_sets row, retrieved solely by pgvector!)
        long cSemOnly = seedCandidate("Cand Semantic-Only", null, baseProfile, baseBlocks, false, null, null, false, false, vec(0.98, 0.02), "Systèmes distribués Kafka");
        // 7. Simulated provider timeout candidate
        long cTimeout = seedCandidate("Cand Provider-Timeout", "Marrakech", baseProfile, baseBlocks, true, "marrakech", "C1", false, false, vec(0.90, 0.10), "API distribuée");

        Set<Long> demoScope = Set.of(cDetOr, cCtxMatch, cNeedsReview, cFail, cSqlOnly, cSemOnly, cTimeout);
        Map<String, double[]> vectors = Map.of("h1", vec(1.0, 0.0));

        // Step 07 REAL PostgreSQL SQL + pgvector hybrid retrieval!
        HybridRetrievalRequest retrievalReq = HybridRetrievalRequest.defaults(AS_OF)
                .withVisibleCandidateIds(demoScope);
        HybridRetrievalResult shortlist = hybridCoordinator.retrieveWithVectors(plan, retrievalReq, vectors);
        assertEquals(HybridRetrievalResult.Status.EXECUTED, shortlist.status());
        assertEquals(HybridRetrievalResult.SourceMode.HYBRID, shortlist.sourceMode());

        // Verify SQL-only and Semantic-only candidates both entered the fused shortlist!
        Map<Long, HybridRetrievalResult.HybridCandidateEntry> shortlistById = new LinkedHashMap<>();
        for (HybridRetrievalResult.HybridCandidateEntry item : shortlist.allFusedItems()) {
            shortlistById.put(item.candidateId(), item);
        }
        assertTrue(shortlistById.containsKey(cSqlOnly) && shortlistById.get(cSqlOnly).retrievedBySql() && !shortlistById.get(cSqlOnly).retrievedBySemantic(),
                "SQL-only candidate must be present in shortlist");
        assertTrue(shortlistById.containsKey(cSemOnly) && !shortlistById.get(cSemOnly).retrievedBySql() && shortlistById.get(cSemOnly).retrievedBySemantic(),
                "Semantic-only candidate must be present in shortlist");

        // Track evaluated candidate IDs to prove zero duplicates!
        Set<Long> evaluatedOnce = new HashSet<>();
        AtomicInteger mockCalls = new AtomicInteger(0);
        CandidateVerifierV2Provider demoProvider = req -> {
            assertTrue(evaluatedOnce.add(req.candidateId()), "Candidate evaluated twice: " + req.candidateId());
            mockCalls.incrementAndGet();
            long cid = req.candidateId();
            if (cid == cDetOr || cid == cSqlOnly) {
                return demoResponse(cid, plan, "completed", "matched", cid == cDetOr ? 1 : 0, 0, null, "skipped_short_circuit");
            }
            if (cid == cCtxMatch) {
                return demoResponse(cid, plan, "completed", "matched", 1, 1, null, "model_assisted");
            }
            if (cid == cNeedsReview || cid == cSemOnly) {
                return demoResponse(cid, plan, "completed", "needs_review", 0, 0, null, "deterministic");
            }
            if (cid == cTimeout) {
                return demoResponse(cid, plan, "technical_error", null, 0, 1, "provider_timeout", "technical_error");
            }
            return demoResponse(cid, plan, "completed", "not_matched", 0, 0, null, "deterministic");
        };

        VerifiedSearchV2Coordinator verifier = new VerifiedSearchV2Coordinator(
                hybridCoordinator, evidenceLoader, demoProvider, mapper);

        // Run Step 08 directly from the prepared Step 07 shortlist (0 planner, 0 embedding, 1 batched DB read!)
        VerifiedSearchV2Result result = verifier.verifyShortlist(
                shortlist,
                VerificationV2Request.defaults().withBudget(20, 10, 1, true).withPage(0, 2));

        assertEquals(VerifiedSearchV2Result.OverallStatus.MATCHES_FOUND, result.overallStatus());
        assertEquals(0, result.telemetry().plannerCalls());
        assertEquals(0, result.telemetry().embeddingBatchCalls());
        assertEquals(1, result.telemetry().dbEvidenceBatchQueries(), "Single batched evidence DB query");
        assertEquals(2, result.telemetry().paidVerificationAttempts(), "Only cCtxMatch + cTimeout used paid calls");
        assertEquals(1, result.telemetry().timeouts());
        assertEquals(3, result.verificationCoverage().matchedCount());
        assertEquals(2, result.verificationCoverage().needsReviewCount());
        assertEquals(1, result.verificationCoverage().failedCount());
        assertFalse(result.verificationCoverage().verificationComplete(), "One timeout means incomplete coverage");

        // Verify preference-first + fused-position ranking: cDetOr & cCtxMatch (1 pref) ahead of cSqlOnly (0 pref)
        List<Long> matchedIds = result.allMatched().stream()
                .map(VerifiedSearchV2Result.VerifiedCandidateEntry::candidateId)
                .toList();
        assertEquals(cSqlOnly, matchedIds.get(2), "0-preference SQL-only match must rank after 1-preference matches");

        // Verify withPage() re-slices with ZERO additional provider or DB calls!
        int callsBeforePage2 = mockCalls.get();
        VerifiedSearchV2Result page2 = result.withPage(1, 2);
        assertEquals(1, page2.matchedPage().items().size());
        assertEquals(cSqlOnly, page2.matchedPage().items().get(0).candidateId());
        assertEquals(callsBeforePage2, mockCalls.get());
    }

    private VerificationV2WireModels.VerifyResponse demoResponse(
            long cid,
            SearchPlanV2 plan,
            String opStatus,
            String finalStatus,
            int satPref,
            int paidAttempts,
            String errCat,
            String r4Method) {
        String verdict = "completed".equals(opStatus)
                ? ("matched".equals(finalStatus) ? "satisfied" : "needs_review".equals(finalStatus) ? "uncertain" : "not_established")
                : null;
        List<VerificationV2WireModels.AtomResult> atoms = new ArrayList<>();
        for (SearchPlanV2.Atom a : plan.atoms()) {
            String m = "r4".equals(a.id()) ? r4Method
                    : ("completed".equals(opStatus) ? (paidAttempts > 0 && "r3".equals(a.id()) ? "model_assisted" : "deterministic") : "technical_error");
            String v = "skipped_short_circuit".equals(m) || !"completed".equals(opStatus) ? null : verdict;
            atoms.add(new VerificationV2WireModels.AtomResult(
                    a.id(), a.kind(), v, m,
                    "satisfied".equals(v) ? "approved_residence_match" : "skipped_or_branch_satisfied",
                    "Audited explanation for " + a.id(),
                    "satisfied".equals(v)
                            ? List.of(new VerificationV2WireModels.EvidenceReference(
                                    "s0", "project", null, null, null, List.of(2), List.of(1), null, "API backend et systèmes distribués"))
                            : List.of(),
                    null, List.of()));
        }
        List<VerificationV2WireModels.GroupResult> reqGroups = plan.requiredGroups().stream()
                .map(g -> new VerificationV2WireModels.GroupResult(
                        g.id(), false, verdict, "completed".equals(opStatus), "completed".equals(opStatus),
                        List.of(new VerificationV2WireModels.BranchResult(
                                0, g.anyOf().get(0).allOf(), verdict, "completed".equals(opStatus), false))))
                .toList();
        List<VerificationV2WireModels.GroupResult> prefGroups = plan.preferenceGroups().stream()
                .map(g -> new VerificationV2WireModels.GroupResult(
                        g.id(), true, satPref > 0 ? "satisfied" : "not_established", true, true,
                        List.of(new VerificationV2WireModels.BranchResult(
                                0, g.anyOf().get(0).allOf(), satPref > 0 ? "satisfied" : "not_established", true, false))))
                .toList();
        return new VerificationV2WireModels.VerifyResponse(
                VerificationV2WireModels.EXPECTED_SCHEMA_VERSION,
                "2026-12-26.v1",
                paidAttempts > 0 ? "deepseek/deepseek-v4.1-flash-1214" : null,
                cid,
                AS_OF,
                opStatus,
                "completed".equals(opStatus) ? finalStatus : null,
                "completed".equals(opStatus),
                !"completed".equals(opStatus),
                !"completed".equals(opStatus) ? List.of("r3", "r4") : List.of(),
                "matched".equals(finalStatus) ? reqGroups.size() : 0,
                reqGroups.size(),
                satPref,
                prefGroups.size(),
                prefGroups.size(),
                atoms,
                List.of(),
                reqGroups,
                prefGroups,
                false,
                List.of(),
                paidAttempts,
                0,
                false,
                null,
                errCat,
                errCat != null ? "Simulated timeout" : null,
                paidAttempts > 0 ? Map.of("prompt_tokens", 150, "completion_tokens", 50, "total_tokens", 200) : Map.of(),
                3);
    }
}
