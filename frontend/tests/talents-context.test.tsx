import "./setup-dom";
import test from "node:test";
import assert from "node:assert/strict";
import { render, screen, fireEvent, waitFor, cleanup } from "@testing-library/react";
import { ApiTalentsPage } from "../src/features/talents-api";
test("le contexte de la base survit aux retours depuis une fiche", async () => {
  const originalFetch = globalThis.fetch;
  window.sessionStorage.clear();
  globalThis.fetch = (async (input: RequestInfo | URL) => {
    const url = new URL(String(input), "http://localhost");
    if (!url.searchParams.has("page")) return new Response(null, { status: 404 });
    const page = Number(url.searchParams.get("page"));
    return Response.json({ content: [{ id: 7, name: "Salma", city: "Rabat", eventCount: 2 }], page, size: 20, totalElements: 21, totalPages: 2 });
  }) as typeof fetch;
  try {
    let app = render(<ApiTalentsPage />);
    await screen.findByText("Page 1 / 2");
    fireEvent.click(screen.getByRole("button", { name: "Suivant" }));
    await screen.findByText("Page 2 / 2");
    fireEvent.change(screen.getByLabelText("Filtrer les talents sur cette page"), { target: { value: "Salma" } });
    fireEvent.change(screen.getByLabelText("Filtrer par ville sur cette page"), { target: { value: "Rabat" } });
    await waitFor(() => assert.deepEqual(JSON.parse(window.sessionStorage.getItem("talents-context")!), { page: 1, query: "Salma", city: "Rabat" }));
    assert.equal(screen.getByRole("link", { name: /Voir/ }).getAttribute("href"), "/app/talents/7");
    for (const retour of ["base", "navigateur"]) {
      app.unmount();
      app = render(<ApiTalentsPage />);
      await screen.findByText("Page 2 / 2");
      assert.equal((screen.getByLabelText("Filtrer les talents sur cette page") as HTMLInputElement).value, "Salma", retour);
      await waitFor(() => assert.equal((screen.getByLabelText("Filtrer par ville sur cette page") as HTMLSelectElement).value, "Rabat", retour));
      assert.equal(screen.getByRole("link", { name: /Voir/ }).getAttribute("href"), "/app/talents/7", retour);
    }
  } finally {
    cleanup();
    globalThis.fetch = originalFetch;
    window.sessionStorage.clear();
  }
});
