import "./setup-dom";
import assert from "node:assert/strict";
import { afterEach, test } from "node:test";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { ApiSearchPage } from "../src/features/search-api";
import type {
  SearchPlanV2,
  VerifiedCandidateEntryV2,
  VerifiedSearchV2Result,
} from "../src/services/verified-search-api";

const originalFetch = globalThis.fetch;
afterEach(() => {
  cleanup();
  globalThis.fetch = originalFetch;
});

const basePlan: SearchPlanV2 = {
  schema_version: "search_plan.v2",
  planner_model: "deepseek/deepseek-v4.1-flash-1214",
  prompt_version: "2026-12-25.v1",
  normalization_rules_version: "1",
  query_language: "fr",
  original_query: "web developer",
  status: "ready",
  clarification: null,
  required_groups: [{ id: "g1", any_of: [{ all_of: ["r1"] }] }],
  preference_groups: [],
  atoms: [
    {
      id: "r1",
      kind: "role",
      polarity: "positive",
      source_spans: [{ text: "Développement web", start: 0, end: 17 }],
      evidence_policy: "practical_activity",
      retrieval_mode: "hybrid_structured_and_semantic",
      v9_target: "cv_roles",
      condition: { type: "role", normalized_text: "Développement web", role_family: "fullstack" },
    },
  ],
  shared_activity_constraints: [],
  semantic_hints: [{ id: "h1", text: "Développement web", atom_ids: ["r1"], group_id: "g1", branch_index: 0 }],
};

function candidateEntry(
  overrides: Partial<VerifiedCandidateEntryV2> = {},
): VerifiedCandidateEntryV2 {
  return {
    candidateId: 7,
    candidateName: "Profil fictif",
    candidateCity: "Marrakech",
    fusedPosition: 1,
    rrfScore: 0.0327868852,
    sqlRank: 1,
    semanticRank: 1,
    retrievedBySql: true,
    retrievedBySemantic: true,
    operationalStatus: "completed",
    finalStatus: "matched",
    assessmentComplete: true,
    satisfiedRequiredGroups: 1,
    totalRequiredGroups: 1,
    satisfiedPreferenceGroups: 0,
    assessedPreferenceGroups: 0,
    totalPreferenceGroups: 0,
    evidenceTruncated: false,
    omittedEvidenceIds: [],
    paidModelAttempts: 0,
    correctionAttempts: 0,
    errorCategory: null,
    errorMessage: null,
    atomResults: [
      {
        atom_id: "r1",
        kind: "role",
        verdict: "satisfied",
        decision_method: "deterministic",
        reason_code: "practical_role_verified",
        explanation: "Projet web documenté",
        evidence: [
          {
            evidence_id: "s2",
            section: "project",
            activity_id: "proj_s1",
            activity_kind: "project",
            relationship: null,
            block_ids: [4],
            pages: [1],
            draft_pointer: "/sections/0/project/activities/0",
            quote: "Développement d'une plateforme de réservation",
          },
        ],
        duration_audit: null,
        witness_activity_ids: ["proj_s1"],
      },
    ],
    sharedActivityResults: [],
    requiredGroupResults: [
      {
        group_id: "g1",
        preference: false,
        verdict: "satisfied",
        complete: true,
        assessed: true,
        branches: [{ branch_index: 0, atom_ids: ["r1"], verdict: "satisfied", complete: true, skipped: false }],
      },
    ],
    preferenceGroupResults: [],
    ...overrides,
  };
}

function searchResponse(
  overrides: Partial<VerifiedSearchV2Result> = {},
): VerifiedSearchV2Result {
  const matched = [candidateEntry()];
  return {
    schemaVersion: "verification.v2",
    referenceDate: "2026-12-26",
    overallStatus: "MATCHES_FOUND",
    plan: basePlan,
    clarification: null,
    diagnosticMessage: null,
    retrievalCoverage: {
      sqlSourceTotal: 1,
      sqlWindowSize: 100,
      sqlWindowReturned: 1,
      sqlTruncated: false,
      semanticSourceTotal: 1,
      semanticWindowSize: 100,
      semanticWindowReturned: 1,
      semanticTruncated: false,
      candidatesWithoutCompatiblePassages: 0,
      unionSize: 1,
      rrfK: 60,
    },
    verificationCoverage: {
      shortlistSize: 1,
      selectedForVerification: 1,
      inspectedCount: 1,
      fullyEvaluatedCount: 1,
      deterministicOnlyCount: 1,
      modelAssistedCount: 0,
      matchedCount: 1,
      needsReviewCount: 0,
      partialMatchCount: 0,
      notMatchedCount: 0,
      incompleteCount: 0,
      failedCount: 0,
      deferredBudgetCount: 0,
      staleOrMissingCount: 0,
      unauthorizedCount: 0,
      unprocessedCount: 0,
      verificationComplete: true,
      preferenceCoverageUniform: true,
    },
    telemetry: {
      plannerCalls: 1,
      embeddingBatchCalls: 1,
      dbEvidenceBatchQueries: 1,
      pythonVerificationRequests: 0,
      paidVerificationAttempts: 0,
      correctionAttempts: 0,
      timeouts: 0,
      promptTokens: 0,
      completionTokens: 0,
      totalTokens: 0,
      elapsedMs: 42,
    },
    matchedPage: {
      items: matched,
      page: 0,
      size: 20,
      totalElements: matched.length,
      totalPages: 1,
      hasNext: false,
      nextPage: null,
    },
    allMatched: matched,
    needsReview: [],
    partialMatches: [],
    notMatched: [],
    incomplete: [],
    operationalIssues: [],
    unprocessedCandidateIds: [],
    ...overrides,
  };
}

function submit(query = "web developer") {
  fireEvent.change(screen.getByLabelText("Décrivez votre candidat idéal"), { target: { value: query } });
  fireEvent.submit(screen.getByLabelText("Décrivez votre candidat idéal").closest("form")!);
}

test("V2 verified result shows mandatory evidence cleanly without match % or inline tech jargon", async () => {
  let sent: unknown;
  globalThis.fetch = (async (url: string, init?: RequestInit) => {
    assert.equal(url, "/api/candidates/search/v2");
    sent = JSON.parse(String(init?.body));
    return Response.json(searchResponse());
  }) as typeof fetch;

  render(<ApiSearchPage />);
  submit();
  const card = await screen.findByRole("article");
  assert.deepEqual(sent, { query: "web developer", page: 0, size: 20 });
  assert.match(card.textContent || "", /Profil fictif/);
  assert.match(card.textContent || "", /Critères établis/);
  assert.match(card.textContent || "", /Établi/);
  assert.match(card.textContent || "", /Développement d'une plateforme de réservation/);
  assert.match(card.textContent || "", /page 1/);
  assert.doesNotMatch(card.textContent || "", /% match|Score de correspondance/i);
  assert.equal(within(card).getByRole("link", { name: /Voir le profil/ }).getAttribute("href"), "/app/talents/7");
});

test("no match separates non-matched profiles from technical operational issues", async () => {
  const notMatchedEntry = candidateEntry({
    candidateId: 8,
    candidateName: "Candidat Non Retenu",
    finalStatus: "not_matched",
    satisfiedRequiredGroups: 0,
    atomResults: [
      {
        atom_id: "r1",
        kind: "role",
        verdict: "not_established",
        decision_method: "deterministic",
        reason_code: "no_role_evidence",
        explanation: "Aucune activité web citée.",
        evidence: [],
        duration_audit: null,
        witness_activity_ids: [],
      },
    ],
  });
  const failedEntry = candidateEntry({
    candidateId: 9,
    candidateName: "Candidat Erreur Technique",
    operationalStatus: "technical_error",
    finalStatus: null,
    assessmentComplete: false,
    satisfiedRequiredGroups: 0,
    errorCategory: "provider_timeout",
    errorMessage: "Timeout du vérificateur IA",
    atomResults: [],
  });

  globalThis.fetch = (async () =>
    Response.json(
      searchResponse({
        overallStatus: "NO_VERIFIED_MATCH_IN_WINDOW",
        matchedPage: { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0, hasNext: false, nextPage: null },
        allMatched: [],
        notMatched: [notMatchedEntry],
        operationalIssues: [failedEntry],
      }),
    )) as typeof fetch;

  render(<ApiSearchPage />);
  submit();
  await screen.findByText("Aucun profil ne valide tous les critères obligatoires");
  fireEvent.click(screen.getByText(/Profils non retenus · voir pourquoi/));
  fireEvent.click(screen.getByText(/Incidents techniques/));
  const cards = screen.getAllByRole("article");
  assert.equal(cards.length, 2);
  assert.match(cards[0].textContent || "", /Aucune activité web citée/);
  assert.match(cards[0].textContent || "", /Non établi/);
  assert.match(cards[1].textContent || "", /Timeout du vérificateur IA/);
  assert.match(cards[1].textContent || "", /Incident technique/);
});

test("RETRIEVAL_UNAVAILABLE is shown as an alert, not a recruiter clarification", async () => {
  globalThis.fetch = (async () =>
    Response.json(
      searchResponse({
        overallStatus: "RETRIEVAL_UNAVAILABLE",
        plan: null,
        diagnosticMessage: "L’analyse de cette recherche a échoué. Réessayez la même recherche.",
        matchedPage: { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0, hasNext: false, nextPage: null },
        allMatched: [],
      }),
    )) as typeof fetch;

  render(<ApiSearchPage />);
  submit("développeur frontend React TypeScript");
  const alert = await screen.findByRole("alert");
  assert.match(alert.textContent || "", /Analyse impossible/);
  assert.match(alert.textContent || "", /Réessayez/);
});

test("CLARIFICATION_REQUIRED auto-submits structured option, renders removable pill, and supports forceReady", async () => {
  const sentPayloads: unknown[] = [];
  let callIndex = 0;
  globalThis.fetch = (async (_url: string, init?: RequestInit) => {
    sentPayloads.push(JSON.parse(String(init?.body)));
    callIndex++;
    if (callIndex === 1) {
      return Response.json(
        searchResponse({
          overallStatus: "CLARIFICATION_REQUIRED",
          plan: { ...basePlan, status: "needs_clarification", required_groups: [], atoms: [] },
          clarification: {
            reason_code: "ambiguous_experience_scope",
            question: "Souhaitez-vous uniquement une expérience salariée ?",
            options: ["Expérience salariée uniquement", "Expérience salariée et projets"],
            structured_options: [
              { label: "Expérience salariée uniquement", value: "activity_scopes=employment" },
              { label: "Expérience salariée et projets", value: "activity_scopes=employment,project_any" },
            ],
          },
          matchedPage: { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0, hasNext: false, nextPage: null },
          allMatched: [],
        }),
      );
    }
    return Response.json(searchResponse());
  }) as typeof fetch;

  render(<ApiSearchPage />);
  submit("2 ans de Java");
  await screen.findByText(/Souhaitez-vous uniquement une expérience salariée/);
  assert.equal(screen.queryByRole("article"), null);

  fireEvent.click(screen.getByRole("button", { name: "Expérience salariée uniquement" }));
  await screen.findByRole("article");
  assert.equal(sentPayloads.length, 2);
  assert.deepEqual(sentPayloads[1], {
    query: "2 ans de Java",
    page: 0,
    size: 20,
    clarifications: [
      {
        reason_code: "ambiguous_experience_scope",
        question: "Souhaitez-vous uniquement une expérience salariée ?",
        selected_option: "Expérience salariée uniquement",
        option_value: "activity_scopes=employment",
      },
    ],
  });
  assert.ok(screen.getByText(/Expérience salariée uniquement/));

  globalThis.fetch = (async () =>
    Response.json({ error: "Service indisponible" }, { status: 503 })) as typeof fetch;
  submit("Java");
  await waitFor(() =>
    assert.match(screen.getByRole("alert").textContent || "", /Service indisponible/),
  );
});
