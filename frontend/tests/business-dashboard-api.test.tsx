import "./setup-dom";
import assert from "node:assert/strict";
import { test } from "node:test";
import { render, screen } from "@testing-library/react";
import { AppRouterContext } from "next/dist/shared/lib/app-router-context.shared-runtime";

test("dashboard API : comptes réels et aucun libellé de démonstration", async () => {
  process.env.NEXT_PUBLIC_CANDIDATES_MODE = "api";
  const { BusinessDashboard } = await import("../src/features/business-dashboard");
  const originalFetch = globalThis.fetch;
  globalThis.fetch = (async (url: string) => {
    assert.equal(url, "/api/candidates?page=0&size=5");
    return Response.json({ content: [{ id: 7, name: "Profil test", city: "Fès", eventCount: 2 }],
      page: 0, size: 5, totalElements: 5, totalPages: 1 });
  }) as typeof fetch;
  try {
    render(<AppRouterContext.Provider value={{ back() {}, forward() {}, refresh() {}, bfcacheId: "dashboard-api",
      push() {}, replace() {}, prefetch() {} }}><BusinessDashboard /></AppRouterContext.Provider>);
    await screen.findByText("Profil test");
    assert.match(document.body.textContent || "", /Profils dans la base/);
    assert.doesNotMatch(document.body.textContent || "", /Données de démonstration|scores simulés/);
  } finally { globalThis.fetch = originalFetch; delete process.env.NEXT_PUBLIC_CANDIDATES_MODE; }
});
