package ma.sirh.backend.search.v2.verification;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import ma.sirh.backend.search.v2.planning.SearchPlanV2;
import ma.sirh.backend.search.v2.retrieval.HybridRetrievalCoordinator;
import ma.sirh.backend.search.v2.retrieval.HybridRetrievalResult;
import ma.sirh.backend.search.v2.retrieval.SqlRetrievalResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Unit and Python/Java contract tests for STEP 08 covering:
 * - Python-generated golden VerifyCandidateV2Response deserialization & strict validation
 * - Exact budget_example (6 candidates 101..106, cap 2) in both sequential and concurrent modes
 * - V01 (clarification), V02 (prepared shortlist zero-replan), V34 (budget exhaustion),
 *   V35 (correction budget cap), V38 (bounded truncated shortlist), V39 (stable ranking &
 *   zero-call withPage pagination), V40 (PII stripping on wire & unauthorized isolation)
 */
class VerificationV2UnitAndContractTest {
    private static final LocalDate AS_OF = LocalDate.of(2025, 1, 1);

    private ObjectMapper mapper;
    private JsonNode goldenNode;
    private SearchPlanV2 goldenPlan;

    @BeforeEach
    void setUp() throws IOException {
        mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        goldenNode = mapper.readTree(readResource("fixtures/search_v2/step08_golden_verify_response.json"));
        goldenPlan = mapper.treeToValue(goldenNode.get("plan"), SearchPlanV2.class);
        goldenPlan.validate(null);
    }

    private String readResource(String path) throws IOException {
        try (InputStream is = getClass().getClassLoader().getResourceAsStream(path)) {
            assertNotNull(is, "Missing resource: " + path);
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private HybridRetrievalResult.HybridCandidateEntry shortlistEntry(long cid, int pos, double rrf) {
        return new HybridRetrievalResult.HybridCandidateEntry(
                cid, pos, rrf, 1.0 / (60 + pos), 0.0, pos, null, true, false,
                null, null, List.of(), List.of());
    }

    private VerificationEvidenceLoader.LoadedCandidateEvidence loadedEv(long cid, String name) {
        ObjectNode prof = mapper.createObjectNode();
        prof.put("name", name);
        prof.put("email", "secret." + cid + "@example.invalid");
        prof.put("phone", "+212699887766");
        prof.set("sections", mapper.createArrayNode());
        return new VerificationEvidenceLoader.LoadedCandidateEvidence(
                cid, VerificationEvidenceLoader.LoadStatus.LOADED, name, "Marrakech",
                prof, mapper.createArrayNode(), true, false, "fp-" + cid);
    }

    private VerificationV2WireModels.VerifyResponse buildSimpleResponse(
            long cid,
            SearchPlanV2 plan,
            String operationalStatus,
            String finalStatus,
            boolean complete,
            boolean needsAi,
            int satPref,
            int paidAttempts,
            int corrAttempts,
            boolean retryable,
            String errorCategory) {
        String atomVerdict = "completed".equals(operationalStatus)
                ? ("matched".equals(finalStatus) ? "satisfied" : "needs_review".equals(finalStatus) ? "uncertain" : "not_established")
                : null;
        String method = "completed".equals(operationalStatus)
                ? (paidAttempts > 0 ? "model_assisted" : "deterministic")
                : ("deferred_budget".equals(operationalStatus) ? "deferred_budget" : "technical_error");

        List<VerificationV2WireModels.AtomResult> atoms = plan.atoms().stream()
                .map(a -> new VerificationV2WireModels.AtomResult(
                        a.id(), a.kind(), atomVerdict, method,
                        "satisfied".equals(atomVerdict) ? "approved_residence_match" : "context_ambiguous",
                        "Explanation for " + a.id(),
                        "satisfied".equals(atomVerdict)
                                ? List.of(new VerificationV2WireModels.EvidenceReference(
                                        "s0", "project", null, null, null, List.of(1), List.of(1), null, "literal quote"))
                                : List.of(),
                        null, List.of()))
                .toList();

        List<VerificationV2WireModels.GroupResult> reqGroups = plan.requiredGroups().stream()
                .map(g -> new VerificationV2WireModels.GroupResult(
                        g.id(), false, atomVerdict, complete, "completed".equals(operationalStatus),
                        List.of(new VerificationV2WireModels.BranchResult(
                                0, g.anyOf().get(0).allOf(), atomVerdict, complete, false))))
                .toList();

        List<VerificationV2WireModels.GroupResult> prefGroups = new java.util.ArrayList<>();
        for (int i = 0; i < plan.preferenceGroups().size(); i++) {
            SearchPlanV2.CriterionGroup g = plan.preferenceGroups().get(i);
            String pv = i < satPref ? "satisfied" : "not_established";
            prefGroups.add(new VerificationV2WireModels.GroupResult(
                    g.id(), true, pv, true, true,
                    List.of(new VerificationV2WireModels.BranchResult(0, g.anyOf().get(0).allOf(), pv, true, false))));
        }

        int satReq = "matched".equals(finalStatus) ? reqGroups.size() : 0;
        return new VerificationV2WireModels.VerifyResponse(
                VerificationV2WireModels.EXPECTED_SCHEMA_VERSION,
                "2026-12-26.v1",
                paidAttempts > 0 ? "deepseek/deepseek-v4.1-flash-1214" : null,
                cid,
                AS_OF,
                operationalStatus,
                "completed".equals(operationalStatus) ? finalStatus : null,
                complete,
                needsAi,
                needsAi ? List.of("r3") : List.of(),
                satReq,
                reqGroups.size(),
                Math.min(satPref, prefGroups.size()),
                prefGroups.size(),
                prefGroups.size(),
                atoms,
                List.of(),
                reqGroups,
                prefGroups,
                false,
                List.of(),
                paidAttempts,
                corrAttempts,
                retryable,
                retryable ? "Citation mismatch on r3" : null,
                errorCategory,
                errorCategory != null ? "Controlled technical failure" : null,
                paidAttempts > 0 ? Map.of("prompt_tokens", 120, "completion_tokens", 45, "total_tokens", 165) : Map.of(),
                5);
    }

    @Test
    void goldenPythonResponseDeserializesAndStrictValidationRejectsTampering() throws Exception {
        String rawResp = mapper.writeValueAsString(goldenNode.get("response"));
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai.local");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        CandidateVerifierV2Client client = new CandidateVerifierV2Client(builder.build(), mapper);

        VerificationV2WireModels.VerifyResponse decoded = client.decodeAndValidate(rawResp, 102L, AS_OF, goldenPlan);
        assertEquals("verification.v2", decoded.schemaVersion());
        assertEquals("completed", decoded.operationalStatus());
        assertEquals("matched", decoded.finalStatus());
        assertEquals(1, decoded.paidModelAttempts());
        assertEquals(1, decoded.satisfiedPreferenceGroups());

        // Candidate correlation mismatch rejected
        assertThrows(IllegalArgumentException.class, () -> client.decodeAndValidate(rawResp, 999L, AS_OF, goldenPlan));
        // Wrong as_of rejected
        assertThrows(IllegalArgumentException.class,
                () -> client.decodeAndValidate(rawResp, 102L, AS_OF.plusDays(1), goldenPlan));
        // Group-to-status mismatch rejected
        ObjectNode tampered = (ObjectNode) mapper.readTree(rawResp);
        tampered.put("final_status", "not_matched");
        assertThrows(IllegalArgumentException.class,
                () -> client.decodeAndValidate(tampered.toString(), 102L, AS_OF, goldenPlan));
        // Unknown extra field rejected
        ObjectNode extra = (ObjectNode) mapper.readTree(rawResp);
        extra.put("unexpected_field", true);
        assertThrows(IllegalArgumentException.class,
                () -> client.decodeAndValidate(extra.toString(), 102L, AS_OF, goldenPlan));

        // Client strips email & phone on wire, emits ISO as_of date string, and handles HTTP 502 gracefully
        server.expect(requestTo("http://ai.local/verify-candidate-v2"))
                .andExpect(req -> {
                    String body = req.getBody().toString();
                    assertTrue(body.contains("\"as_of\":\"2025-01-01\""), "as_of must serialize as ISO YYYY-MM-DD string");
                    assertFalse(body.contains("secret.102@example.invalid"), "Email must be stripped before wire");
                    assertFalse(body.contains("+212699887766"), "Phone must be stripped before wire");
                })
                .andRespond(withSuccess(rawResp, MediaType.APPLICATION_JSON));

        VerificationEvidenceLoader.LoadedCandidateEvidence ev = loadedEv(102L, "Candidate 102");
        VerificationV2WireModels.VerifyResponse ok = client.verifyCandidate(
                new VerificationV2WireModels.VerifyRequest(
                        102L, goldenPlan, AS_OF, ev.profile(), ev.blocks(),
                        true, false, Map.of(), null, true, 2, 12000, null));
        assertEquals("matched", ok.finalStatus());

        server.reset();
        server.expect(requestTo("http://ai.local/verify-candidate-v2"))
                .andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        VerificationV2WireModels.VerifyResponse err = client.verifyCandidate(
                new VerificationV2WireModels.VerifyRequest(
                        102L, goldenPlan, AS_OF, ev.profile(), ev.blocks(),
                        true, false, Map.of(), null, true, 1, 12000, null));
        assertEquals("technical_error", err.operationalStatus());
        assertNull(err.finalStatus());
        server.verify();
    }

    @Test
    void budgetExampleMatchesAcceptanceSpecInBothSequentialAndConcurrentModes() throws Exception {
        JsonNode spec = mapper.readTree(readResource("fixtures/search_v2/step08_acceptance_cases.json"));
        JsonNode expected = spec.get("budget_example").get("expected");

        HybridRetrievalCoordinator hybridMock = mock(HybridRetrievalCoordinator.class);
        VerificationEvidenceLoader loaderMock = mock(VerificationEvidenceLoader.class);

        List<Long> ids = List.of(101L, 102L, 103L, 104L, 105L, 106L);
        List<HybridRetrievalResult.HybridCandidateEntry> shortlistItems = List.of(
                shortlistEntry(101L, 1, 0.032),
                shortlistEntry(102L, 2, 0.031),
                shortlistEntry(103L, 3, 0.030),
                shortlistEntry(104L, 4, 0.029),
                shortlistEntry(105L, 5, 0.028),
                shortlistEntry(106L, 6, 0.027));

        Map<Long, VerificationEvidenceLoader.LoadedCandidateEvidence> loadedMap = new LinkedHashMap<>();
        for (Long id : ids) {
            loadedMap.put(id, loadedEv(id, "Cand " + id));
        }
        when(loaderMock.loadBatch(any(), any(), any()))
                .thenReturn(new VerificationEvidenceLoader.BatchLoadResult(loadedMap, 1));

        HybridRetrievalResult preparedShortlist = new HybridRetrievalResult(
                SearchPlanV2.EXPECTED_SCHEMA_VERSION,
                AS_OF,
                HybridRetrievalResult.Status.EXECUTED,
                HybridRetrievalResult.SourceMode.HYBRID,
                goldenPlan,
                null,
                null,
                HybridRetrievalResult.FusedPage.fromAll(shortlistItems, 0, 20),
                shortlistItems,
                SqlRetrievalResult.BucketPage.empty(0, 20),
                new HybridRetrievalResult.CoverageInfo(6, 100, 6, false, 6, 100, 6, false, 0, 6, 60),
                new HybridRetrievalResult.Telemetry(0, 0, 2, 1, 1, 1));

        CandidateVerifierV2Provider provider = req -> {
            long cid = req.candidateId();
            if (cid == 101L || cid == 106L) {
                return buildSimpleResponse(cid, goldenPlan, "completed", "matched", true, false, 0, 0, 0, false, null);
            }
            if (cid == 103L) {
                return buildSimpleResponse(cid, goldenPlan, "completed", "needs_review", true, false, 0, 0, 0, false, null);
            }
            if (!req.allowAi() || req.maxPaidAttempts() == 0) {
                return buildSimpleResponse(cid, goldenPlan, "deferred_budget", null, false, true, 0, 0, 0, false, null);
            }
            if (cid == 102L) {
                return buildSimpleResponse(cid, goldenPlan, "completed", "matched", true, false, 1, 1, 0, false, null);
            }
            if (cid == 104L) {
                return buildSimpleResponse(cid, goldenPlan, "technical_error", null, false, true, 0, 1, 0, false, "provider_timeout");
            }
            // 105 should never receive allowAi=true once cap=2 is consumed by 102 & 104!
            return fail("Candidate 105 exceeded paid call cap of 2!");
        };

        VerifiedSearchV2Coordinator coordinator = new VerifiedSearchV2Coordinator(
                hybridMock, loaderMock, provider, mapper);

        for (int concurrency : List.of(1, 2)) {
            VerificationV2Request req = VerificationV2Request.defaults().withBudget(20, 2, concurrency, false);
            VerifiedSearchV2Result result = coordinator.verifyShortlist(preparedShortlist, req);

            // V02: zero upstream planner/embedding/SQL retrieval calls!
            verifyNoInteractions(hybridMock);

            assertEquals(expected.get("paid_verification_attempts").asInt(), result.telemetry().paidVerificationAttempts(),
                    "concurrency=" + concurrency);
            assertEquals(expected.get("matched").asInt(), result.verificationCoverage().matchedCount());
            assertEquals(expected.get("needs_review").asInt(), result.verificationCoverage().needsReviewCount());
            assertEquals(expected.get("technical_error").asInt(), result.verificationCoverage().failedCount());
            assertEquals(expected.get("deferred_budget").asInt(), result.verificationCoverage().deferredBudgetCount());
            assertEquals(expected.get("planner_calls").asInt(), result.telemetry().plannerCalls());
            assertEquals(expected.get("embedding_calls").asInt(), result.telemetry().embeddingBatchCalls());
            assertEquals(expected.get("complete").asBoolean(), result.verificationCoverage().verificationComplete());
            // Candidate 102 has 1 satisfied preference -> ranked FIRST ahead of 101 and 106!
            assertEquals(List.of(102L, 101L, 106L),
                    result.allMatched().stream().map(VerifiedSearchV2Result.VerifiedCandidateEntry::candidateId).toList());
        }
    }

    @Test
    void deadlineBoundsSequentialAndSingleCandidateConcurrentVerification() {
        for (int concurrency : List.of(1, 2)) {
            var entry = shortlistEntry(501L, 1, 0.032);
            var evidence = Map.of(501L, loadedEv(501L, "Synthetic timeout"));
            CountDownLatch interrupted = new CountDownLatch(1);
            CandidateVerifierV2Provider provider = req -> {
                try {
                    Thread.sleep(5000);
                } catch (InterruptedException ex) {
                    interrupted.countDown();
                    Thread.currentThread().interrupt();
                }
                return buildSimpleResponse(501L, goldenPlan, "completed", "matched",
                        true, false, 0, 0, 0, false, null);
            };
            long start = System.nanoTime();
            var result = new VerificationExecutor(provider, mapper).execute(
                    List.of(entry), evidence, goldenPlan, AS_OF,
                    VerificationV2Request.defaults().withBudget(10, 0, concurrency, false),
                    start + TimeUnit.SECONDS.toNanos(1));
            assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(4));
            var response = result.responses().get(501L);
            assertNotNull(response);
            assertEquals("technical_error", response.operationalStatus());
            assertEquals("provider_timeout", response.errorCategory());
            assertNull(response.finalStatus());
            assertFalse(response.assessmentComplete());
            try {
                assertTrue(interrupted.await(1, TimeUnit.SECONDS),
                        "Timed-out local verification task must be interrupted");
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                fail(ex);
            }
        }
    }

    @Test
    void concurrentDeadlineKeepsCompletedLaterRankedResponse() {
        var entries = List.of(shortlistEntry(501L, 1, 0.032), shortlistEntry(502L, 2, 0.031));
        var evidence = Map.of(501L, loadedEv(501L, "Slow"), 502L, loadedEv(502L, "Fast"));
        CandidateVerifierV2Provider provider = req -> {
            if (req.candidateId() == 501L) {
                try {
                    Thread.sleep(5000);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
            return buildSimpleResponse(req.candidateId(), goldenPlan, "completed", "matched",
                    true, false, 0, 0, 0, false, null);
        };
        long start = System.nanoTime();
        var result = new VerificationExecutor(provider, mapper).execute(
                entries, evidence, goldenPlan, AS_OF,
                VerificationV2Request.defaults().withBudget(10, 0, 2, false),
                start + TimeUnit.SECONDS.toNanos(1));
        assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(4));
        assertEquals("provider_timeout", result.responses().get(501L).errorCategory());
        assertNull(result.responses().get(501L).finalStatus());
        assertEquals("matched", result.responses().get(502L).finalStatus());
    }

    @Test
    void deadlineBoundsAiPassInsteadOfReturningBudgetDeferral() {
        var entry = shortlistEntry(501L, 1, 0.032);
        var evidence = Map.of(501L, loadedEv(501L, "Synthetic timeout"));
        CandidateVerifierV2Provider provider = req -> {
            if (!req.allowAi()) {
                return buildSimpleResponse(501L, goldenPlan, "deferred_budget", null,
                        false, true, 0, 0, 0, false, null);
            }
            try {
                Thread.sleep(5000);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            return buildSimpleResponse(501L, goldenPlan, "completed", "matched",
                    true, false, 0, 1, 0, false, null);
        };
        long start = System.nanoTime();
        var result = new VerificationExecutor(provider, mapper).execute(
                List.of(entry), evidence, goldenPlan, AS_OF,
                VerificationV2Request.defaults().withBudget(10, 1, 2, false),
                start + TimeUnit.SECONDS.toNanos(1));
        assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(4));
        var response = result.responses().get(501L);
        assertEquals("technical_error", response.operationalStatus());
        assertEquals("provider_timeout", response.errorCategory());
        assertNull(response.finalStatus());
    }

    @Test
    void v01ClarificationAndV38BoundedTruncatedShortlistAndV39PaginationAndV35CorrectionCap() throws Exception {
        HybridRetrievalCoordinator hybridMock = mock(HybridRetrievalCoordinator.class);
        VerificationEvidenceLoader loaderMock = mock(VerificationEvidenceLoader.class);
        AtomicInteger providerCalls = new AtomicInteger(0);
        CandidateVerifierV2Provider provider = req -> {
            providerCalls.incrementAndGet();
            if (req.candidateId() == 301L) {
                return buildSimpleResponse(301L, goldenPlan, "completed", "matched", true, false, 0, 0, 0, false, null);
            }
            if (req.candidateId() == 302L) {
                return buildSimpleResponse(302L, goldenPlan, "completed", "matched", true, false, 0, 0, 0, false, null);
            }
            if (req.candidateId() == 303L) {
                return buildSimpleResponse(303L, goldenPlan, "completed", "matched", true, false, 1, 0, 0, false, null);
            }
            if (req.candidateId() == 350L) {
                if (!req.allowAi() || req.maxPaidAttempts() == 0) {
                    return buildSimpleResponse(350L, goldenPlan, "deferred_budget", null, false, true, 0, 0, 0, false, null);
                }
                // V35: fails citation validation on attempt 1 with retryable=true
                return buildSimpleResponse(350L, goldenPlan, "technical_error", null, false, true, 0, 1, 0, true,
                        "budget_exhausted_before_correction");
            }
            return buildSimpleResponse(req.candidateId(), goldenPlan, "completed", "not_matched", true, false, 0, 0, 0, false, null);
        };
        VerifiedSearchV2Coordinator coordinator = new VerifiedSearchV2Coordinator(
                hybridMock, loaderMock, provider, mapper);

        // V01: Clarification returns immediately with 0 DB reads and 0 provider calls
        SearchPlanV2 clarPlan = mapper.readValue(
                readResource("fixtures/search_v2/plan_q31_ambiguous_duration_clarify.json"),
                SearchPlanV2.class);
        HybridRetrievalResult clarShortlist = new HybridRetrievalResult(
                SearchPlanV2.EXPECTED_SCHEMA_VERSION, AS_OF, HybridRetrievalResult.Status.CLARIFICATION_REQUIRED,
                HybridRetrievalResult.SourceMode.NONE, clarPlan, clarPlan.clarification(), null,
                HybridRetrievalResult.FusedPage.empty(0, 20), List.of(), SqlRetrievalResult.BucketPage.empty(0, 20),
                HybridRetrievalResult.CoverageInfo.empty(100, 100, 60),
                new HybridRetrievalResult.Telemetry(1, 0, 0, 0, 0, 0));
        VerifiedSearchV2Result clarResult = coordinator.verifyShortlist(clarShortlist, VerificationV2Request.defaults());
        assertEquals(VerifiedSearchV2Result.OverallStatus.CLARIFICATION_REQUIRED, clarResult.overallStatus());
        assertNotNull(clarResult.clarification());
        verifyNoInteractions(loaderMock);
        assertEquals(0, providerCalls.get());

        // V39: Stable ranking (prefs DESC, fused pos ASC, id ASC) + zero-call withPage re-slicing
        List<HybridRetrievalResult.HybridCandidateEntry> rankItems = List.of(
                shortlistEntry(302L, 1, 0.032),
                shortlistEntry(301L, 2, 0.031),
                shortlistEntry(303L, 3, 0.030));
        when(loaderMock.loadBatch(any(), any(), any())).thenReturn(new VerificationEvidenceLoader.BatchLoadResult(
                Map.of(301L, loadedEv(301L, "A"), 302L, loadedEv(302L, "B"), 303L, loadedEv(303L, "C")), 1));
        HybridRetrievalResult rankShortlist = new HybridRetrievalResult(
                SearchPlanV2.EXPECTED_SCHEMA_VERSION, AS_OF, HybridRetrievalResult.Status.EXECUTED,
                HybridRetrievalResult.SourceMode.HYBRID, goldenPlan, null, null,
                HybridRetrievalResult.FusedPage.fromAll(rankItems, 0, 20), rankItems,
                SqlRetrievalResult.BucketPage.empty(0, 20),
                new HybridRetrievalResult.CoverageInfo(3, 100, 3, false, 3, 100, 3, false, 0, 3, 60),
                new HybridRetrievalResult.Telemetry(0, 0, 2, 1, 1, 1));

        VerifiedSearchV2Result p0 = coordinator.verifyShortlist(rankShortlist, VerificationV2Request.defaults().withPage(0, 2));
        // 303 has 1 preference -> first; then 302 (fused pos 1) before 301 (fused pos 2)
        assertEquals(List.of(303L, 302L, 301L),
                p0.allMatched().stream().map(VerifiedSearchV2Result.VerifiedCandidateEntry::candidateId).toList());
        assertEquals(List.of(303L, 302L),
                p0.matchedPage().items().stream().map(VerifiedSearchV2Result.VerifiedCandidateEntry::candidateId).toList());
        int callsBeforeSlice = providerCalls.get();
        VerifiedSearchV2Result p1 = p0.withPage(1, 2);
        assertEquals(List.of(301L),
                p1.matchedPage().items().stream().map(VerifiedSearchV2Result.VerifiedCandidateEntry::candidateId).toList());
        assertEquals(callsBeforeSlice, providerCalls.get(), "withPage must make zero provider calls");

        // V38: Bounded truncated shortlist with all candidates failing -> NO_VERIFIED_MATCH_IN_WINDOW preserving truncation
        List<HybridRetrievalResult.HybridCandidateEntry> failItems = List.of(shortlistEntry(401L, 1, 0.03));
        when(loaderMock.loadBatch(any(), any(), any())).thenReturn(new VerificationEvidenceLoader.BatchLoadResult(
                Map.of(401L, loadedEv(401L, "Fail")), 1));
        HybridRetrievalResult truncShortlist = new HybridRetrievalResult(
                SearchPlanV2.EXPECTED_SCHEMA_VERSION, AS_OF, HybridRetrievalResult.Status.EXECUTED,
                HybridRetrievalResult.SourceMode.HYBRID, goldenPlan, null, null,
                HybridRetrievalResult.FusedPage.fromAll(failItems, 0, 20), failItems,
                SqlRetrievalResult.BucketPage.empty(0, 20),
                new HybridRetrievalResult.CoverageInfo(250, 100, 100, true, 180, 100, 100, true, 0, 1, 60),
                new HybridRetrievalResult.Telemetry(0, 0, 2, 1, 1, 1));
        VerifiedSearchV2Result noMatch = coordinator.verifyShortlist(truncShortlist, VerificationV2Request.defaults());
        assertEquals(VerifiedSearchV2Result.OverallStatus.NO_VERIFIED_MATCH_IN_WINDOW, noMatch.overallStatus());
        assertTrue(noMatch.retrievalCoverage().sqlTruncated());
        assertTrue(noMatch.retrievalCoverage().semanticTruncated());

        // V35: With cap=1 and allowCorrectionRetry=true, never overspend on correction attempt!
        List<HybridRetrievalResult.HybridCandidateEntry> v35Items = List.of(shortlistEntry(350L, 1, 0.03));
        when(loaderMock.loadBatch(any(), any(), any())).thenReturn(new VerificationEvidenceLoader.BatchLoadResult(
                Map.of(350L, loadedEv(350L, "RetryCap")), 1));
        HybridRetrievalResult v35Shortlist = new HybridRetrievalResult(
                SearchPlanV2.EXPECTED_SCHEMA_VERSION, AS_OF, HybridRetrievalResult.Status.EXECUTED,
                HybridRetrievalResult.SourceMode.HYBRID, goldenPlan, null, null,
                HybridRetrievalResult.FusedPage.fromAll(v35Items, 0, 20), v35Items,
                SqlRetrievalResult.BucketPage.empty(0, 20),
                new HybridRetrievalResult.CoverageInfo(1, 100, 1, false, 1, 100, 1, false, 0, 1, 60),
                new HybridRetrievalResult.Telemetry(0, 0, 2, 1, 1, 1));
        VerifiedSearchV2Result v35Res = coordinator.verifyShortlist(
                v35Shortlist, VerificationV2Request.defaults().withBudget(10, 1, 2, true));
        assertEquals(1, v35Res.telemetry().paidVerificationAttempts());
        assertEquals(0, v35Res.telemetry().correctionAttempts());
        assertEquals(1, v35Res.verificationCoverage().failedCount());
    }
}
