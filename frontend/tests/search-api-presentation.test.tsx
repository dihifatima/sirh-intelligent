import "./setup-dom";
import assert from "node:assert/strict";
import { afterEach, test } from "node:test";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { ApiSearchPage } from "../src/features/search-api";
import type { VerifiedCandidate, VerifiedSearchPage } from "../src/services/verified-search-api";

const originalFetch = globalThis.fetch;
afterEach(() => { cleanup(); globalThis.fetch = originalFetch; });

const requirements = [{ id: "r1", source_text: "web developer", criterion: "Développement web", importance: "mandatory" as const }];
const candidate = (status: "satisfied" | "not_established", reason: string): VerifiedCandidate => ({
  id: 7, name: "Profil fictif", city: null, semanticSimilarity: 0.497,
  finalStatus: status === "satisfied" ? "matched" : "not_matched",
  requirements: [{ requirement_id: "r1", status, reason, computed_duration_months: null,
    supporting_passages: status === "satisfied" ? [{ evidence_id: "s2", section: "project",
      quote: "Développement d'une plateforme de réservation", page_refs: [{ block_ids: [4], pages: [1] }] }] : [] }],
});
const page = (overrides: Partial<VerifiedSearchPage> = {}): VerifiedSearchPage => ({
  query: "web developer", requirements, searchStatus: "matches_found", clarification: null,
  noMatch: false, page: 0, size: 20, totalElements: 1, totalPages: 1,
  content: [candidate("satisfied", "Projet web documenté")], excludedCandidates: [], ...overrides,
});

function submit(query = "web developer") {
  fireEvent.change(screen.getByLabelText("Décrivez votre candidat idéal"), { target: { value: query } });
  fireEvent.submit(screen.getByLabelText("Décrivez votre candidat idéal").closest("form")!);
}

test("verified result shows mandatory evidence and raw similarity, without match percentage", async () => {
  let sent: unknown;
  globalThis.fetch = (async (url: string, init?: RequestInit) => {
    assert.equal(url, "/api/candidates/search/verified");
    sent = JSON.parse(String(init?.body));
    return Response.json(page());
  }) as typeof fetch;
  render(<ApiSearchPage />);
  submit();
  const card = await screen.findByRole("article");
  assert.deepEqual(sent, { query: "web developer", page: 0, size: 20 });
  assert.match(card.textContent || "", /Profil fictif/);
  assert.match(card.textContent || "", /Établi/);
  assert.match(card.textContent || "", /Développement d'une plateforme de réservation/);
  assert.match(card.textContent || "", /page 1/);
  assert.match(card.textContent || "", /Similarité sémantique : 0\.497/);
  assert.doesNotMatch(card.textContent || "", /% match|Score de correspondance/i);
  assert.equal(within(card).getByRole("link", { name: "Voir le profil" }).getAttribute("href"), "/app/talents/7");
});

test("no match shows excluded candidate and the unmet requirement", async () => {
  globalThis.fetch = (async () => Response.json(page({
    searchStatus: "no_verified_match", noMatch: true, totalElements: 0, totalPages: 0, content: [],
    excludedCandidates: [candidate("not_established", "Aucune activité web citée.")],
  }))) as typeof fetch;
  render(<ApiSearchPage />);
  submit();
  await screen.findByText("Aucun profil vérifié pour cette recherche");
  const excluded = screen.getByText(/1 profil écarté · voir pourquoi/);
  fireEvent.click(excluded);
  assert.match(screen.getByRole("article").textContent || "", /Aucune activité web citée/);
  assert.match(screen.getByRole("article").textContent || "", /Non établi/);
});

test("failed extraction is shown as an analysis error, not a recruiter clarification", async () => {
  globalThis.fetch = (async () => Response.json(page({
    searchStatus: "needs_clarification", requirements: [],
    clarification: "L’analyse de cette recherche a échoué. Réessayez la même recherche.",
    noMatch: null, totalElements: 0, totalPages: 0, content: [], excludedCandidates: [],
  }))) as typeof fetch;
  render(<ApiSearchPage />);
  submit("développeur frontend React TypeScript");
  const alert = await screen.findByRole("alert");
  assert.match(alert.textContent || "", /Analyse impossible/);
  assert.match(alert.textContent || "", /Réessayez/);
  assert.doesNotMatch(alert.textContent || "", /Précision nécessaire/);
});
test("clarification and service errors are shown without inventing candidates", async () => {
  globalThis.fetch = (async () => Response.json(page({
    searchStatus: "needs_clarification", clarification: "Quel type de développement ?",
    noMatch: null, totalElements: 0, totalPages: 0, content: [], excludedCandidates: [],
  }))) as typeof fetch;
  render(<ApiSearchPage />);
  submit("développeur");
  await screen.findByText(/Quel type de développement/);
  assert.equal(screen.queryByRole("article"), null);
  globalThis.fetch = (async () => Response.json({ error: "Service indisponible" }, { status: 503 })) as typeof fetch;
  submit("Java");
  await waitFor(() => assert.match(screen.getByRole("alert").textContent || "", /Service indisponible/));
});
