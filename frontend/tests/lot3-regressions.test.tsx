import "./setup-dom";
import assert from "node:assert/strict";
import { afterEach, test } from "node:test";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { AppRouterContext } from "next/dist/shared/lib/app-router-context.shared-runtime";
import { EnrichmentPage } from "../src/features/enrichment";
import { ApiImportCVPage } from "../src/features/import-cv-api";
import { getEnrichmentLimits, type EnrichmentRun } from "../src/services/enrichment-api";

const originalFetch = globalThis.fetch;
const originalMode = process.env.NEXT_PUBLIC_CANDIDATES_MODE;
afterEach(() => {
  cleanup();
  globalThis.fetch = originalFetch;
  if (originalMode === undefined) delete process.env.NEXT_PUBLIC_CANDIDATES_MODE;
  else process.env.NEXT_PUBLIC_CANDIDATES_MODE = originalMode;
});
const router = { back() {}, forward() {}, refresh() {}, bfcacheId: "lot3",
  push() {}, replace() {}, prefetch() {} };

test("Apify : limite configurée et détail des profils ignorés", async () => {
  const run: EnrichmentRun = {
    id: 7, status: "SUCCEEDED", provider: "APIFY", query: "Java", location: null,
    requestedProfiles: 10, foundProfiles: 10, importedProfiles: 4, duplicateProfiles: 1,
    skippedProfiles: 4, missingIdentityProfiles: 1, missingEmailProfiles: 2, invalidProfiles: 1,
    failedProfiles: 1, notProcessedProfiles: 0, costUsd: 0.178, apifyRunId: "test-run",
    error: null, startedAt: "2026-12-27T00:00:00Z", finishedAt: "2026-12-27T00:01:00Z",
  };
  globalThis.fetch = (async (url: string) => {
    if (url === "/api/enrichment/limits") return Response.json({ maxProfiles: 20 });
    assert.equal(url, "/api/enrichment/runs");
    return Response.json([run]);
  }) as typeof fetch;
  render(<AppRouterContext.Provider value={router}><EnrichmentPage /></AppRouterContext.Provider>);
  const profiles = await screen.findByRole("spinbutton", { name: "Profils (1 à 20)" }) as HTMLInputElement;
  assert.equal(profiles.max, "20");
  fireEvent.change(screen.getByLabelText("Mots-clés de recherche"), { target: { value: "Java" } });
  fireEvent.change(profiles, { target: { value: "21" } });
  assert.equal((screen.getByRole("button", { name: /Lancer la collecte/ }) as HTMLButtonElement).disabled, true);
  fireEvent.change(profiles, { target: { value: "10" } });
  assert.equal((screen.getByRole("button", { name: /Lancer la collecte/ }) as HTMLButtonElement).disabled, false);
  assert.ok(screen.getByText("0.20 $"));
  assert.ok(await screen.findByText(/1 sans identifiant · 2 sans e-mail requis · 1 sans contenu exploitable/));
  assert.ok(screen.getByText(/Coût réel Apify : 0.178 \$/));
});

test("Apify : refuse une limite API invalide", async () => {
  await assert.rejects(getEnrichmentLimits((async () => Response.json({ maxProfiles: 351 })) as typeof fetch));
});

test("CV : une analyse en cours ne prétend pas être indexée", async () => {
  const id = "123e4567-e89b-42d3-a456-426614174000";
  globalThis.fetch = (async (url: string) => {
    if (url === "/api/cv/jobs") return Response.json({ jobId: id }, { status: 202 });
    assert.equal(url, `/api/cv/jobs/${id}`);
    return Response.json({ jobId: id, status: "RUNNING", candidateId: null, result: null, error: null });
  }) as typeof fetch;
  render(<AppRouterContext.Provider value={router}><ApiImportCVPage /></AppRouterContext.Provider>);
  fireEvent.change(screen.getByLabelText("Choisir un CV PDF"), {
    target: { files: [new window.File(["%PDF-1.4 test"], "cv.pdf", { type: "application/pdf" })] },
  });
  fireEvent.click(screen.getByRole("button", { name: /Importer le CV/ }));
  await screen.findByText("Analyse en cours");
  const progress = screen.getByRole("progressbar");
  assert.equal(progress.hasAttribute("value"), false);
  assert.equal(screen.queryByText("Indexé"), null);
  assert.equal(screen.queryByText("Index prêt"), null);
});

test("CV : après disparition du job, nouvelle soumission uniquement sur action utilisateur", async () => {
  const id = "123e4567-e89b-42d3-a456-426614174000";
  let submissions = 0;
  globalThis.fetch = (async (url: string) => {
    if (url === "/api/cv/jobs") {
      submissions++;
      return Response.json({ jobId: id }, { status: 202 });
    }
    return Response.json({ error: "Job introuvable" }, { status: 404 });
  }) as typeof fetch;
  render(<AppRouterContext.Provider value={router}><ApiImportCVPage /></AppRouterContext.Provider>);
  fireEvent.change(screen.getByLabelText("Choisir un CV PDF"), {
    target: { files: [new window.File(["%PDF-1.4 test"], "cv.pdf", { type: "application/pdf" })] },
  });
  fireEvent.click(screen.getByRole("button", { name: /Importer le CV/ }));
  assert.ok(await screen.findByText(/Ce suivi n’est plus disponible/));
  assert.equal(screen.queryByRole("progressbar"), null);
  fireEvent.click(screen.getByRole("button", { name: "Importer un autre CV" }));
  await waitFor(() => assert.ok(screen.getByLabelText("Choisir un CV PDF")));
  assert.equal(submissions, 1);
});

test("Mode API : les routes démo redirigent et saved est ignoré sans perdre q", async () => {
  process.env.NEXT_PUBLIC_CANDIDATES_MODE = "api";
  const { default: Page } = await import("../src/app/(workspace)/[role]/[[...path]]/page");
  for (const [section, query, target] of [
    ["recherches", {}, "/app/recherche"],
    ["collectes", {}, "/app/enrichir"],
    ["recherche", { saved: "demo", q: "Java" }, "/app/recherche?q=Java"],
  ] as const) {
    await assert.rejects(
      Page({ params: Promise.resolve({ role: "app", path: [section] }), searchParams: Promise.resolve(query) }),
      (error: unknown) => typeof (error as { digest?: string }).digest === "string" &&
        (error as { digest: string }).digest.includes(`;${target};`),
    );
  }
  process.env.NEXT_PUBLIC_CANDIDATES_MODE = "demo";
  assert.ok(await Page({ params: Promise.resolve({ role: "app", path: ["recherches"] }),
    searchParams: Promise.resolve({}) }));
});

test("Apify : reprise du suivi existant sans déclencher de collecte", async () => {
  let polls = 0;
  const run: EnrichmentRun = {
    id: 8, status: "RUNNING", provider: "APIFY", query: "Java", location: null,
    requestedProfiles: 10, foundProfiles: null, importedProfiles: null,
    duplicateProfiles: null, skippedProfiles: null, costUsd: null,
    apifyRunId: "test-run", error: null, startedAt: "2026-12-27T00:00:00Z", finishedAt: null,
  };
  globalThis.fetch = (async (url: string, init?: RequestInit) => {
    assert.notEqual(init?.method, "POST");
    if (url === "/api/enrichment/limits") return Response.json({ maxProfiles: 350 });
    if (url === "/api/enrichment/runs") return Response.json([run]);
    assert.equal(url, "/api/enrichment/runs/8");
    polls++;
    if (polls === 1) throw new Error("network unavailable");
    return Response.json({ ...run, status: "SUCCEEDED", foundProfiles: 0, importedProfiles: 0,
      duplicateProfiles: 0, skippedProfiles: 0, costUsd: 0.1 });
  }) as typeof fetch;
  render(<AppRouterContext.Provider value={router}><EnrichmentPage /></AppRouterContext.Provider>);
  fireEvent.click(await screen.findByRole("button", { name: "Suivre" }));
  fireEvent.click(await screen.findByRole("button", { name: "Reprendre le suivi" }));
  assert.ok(await screen.findByText(/Coût réel Apify : 0.100 \$/));
  assert.equal(polls, 2);
});
