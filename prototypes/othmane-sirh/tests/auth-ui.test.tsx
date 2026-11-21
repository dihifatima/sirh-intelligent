import "./setup-dom";
import assert from "node:assert/strict";
import { afterEach, test } from "node:test";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { AppRouterContext } from "next/dist/shared/lib/app-router-context.shared-runtime";
import { PathnameContext } from "next/dist/shared/lib/hooks-client-context.shared-runtime";
import { ApiAuthPage } from "../src/features/auth-api";
import { BusinessWorkspace } from "../src/components/business-workspace";
import { AppShell } from "../src/components/app-shell";
import { DemoProvider } from "../src/components/demo-provider";

const originalFetch = globalThis.fetch;
const originalMode = process.env.NEXT_PUBLIC_CANDIDATES_MODE;
afterEach(() => { cleanup(); globalThis.fetch = originalFetch; process.env.NEXT_PUBLIC_CANDIDATES_MODE = originalMode; });
function router(replace: (path: string) => void) {
  return { back() {}, forward() {}, refresh() {}, bfcacheId: "auth-ui-test", push() {}, replace, prefetch() {} };
}
test("connexion Conseiller réussie redirige vers le tableau de bord sans JWT navigateur", async () => {
  process.env.NEXT_PUBLIC_CANDIDATES_MODE = "api";
  const destinations: string[] = [];
  globalThis.fetch = (async (path: string, init?: RequestInit) => {
    assert.equal(path, "/api/auth/login");
    assert.deepEqual(JSON.parse(String(init?.body)), { username: "conseiller", password: "mot-de-passe" });
    return Response.json({ authenticated: true, expiresIn: 3600 });
  }) as typeof fetch;
  render(<AppRouterContext.Provider value={router((path) => destinations.push(path))}><ApiAuthPage /></AppRouterContext.Provider>);
  fireEvent.change(screen.getByLabelText("Identifiant Conseiller"), { target: { value: "conseiller" } });
  fireEvent.change(screen.getByLabelText("Mot de passe"), { target: { value: "mot-de-passe" } });
  fireEvent.click(screen.getByRole("button", { name: /^Se connecter$/ }));
  await waitFor(() => assert.deepEqual(destinations, ["/app"]));
  assert.equal(screen.queryByText("Mode démonstration"), null);
});
test("identifiants refusés et erreur réseau gardent la page de connexion", async () => {
  process.env.NEXT_PUBLIC_CANDIDATES_MODE = "api";
  const destinations: string[] = [];
  globalThis.fetch = (async () => Response.json({ error: "Identifiants invalides." }, { status: 401 })) as typeof fetch;
  render(<AppRouterContext.Provider value={router((path) => destinations.push(path))}><ApiAuthPage /></AppRouterContext.Provider>);
  fireEvent.change(screen.getByLabelText("Identifiant Conseiller"), { target: { value: "conseiller" } });
  fireEvent.change(screen.getByLabelText("Mot de passe"), { target: { value: "incorrect" } });
  fireEvent.click(screen.getByRole("button", { name: /^Se connecter$/ }));
  assert.ok(await screen.findByRole("alert"));
  assert.deepEqual(destinations, []);
  globalThis.fetch = (async () => { throw new Error("offline"); }) as typeof fetch;
  fireEvent.click(screen.getByRole("button", { name: /^Se connecter$/ }));
  await waitFor(() => assert.match(screen.getByRole("alert").textContent || "", /offline/));
});
test("espace API sans session redirige vers connexion", async () => {
  process.env.NEXT_PUBLIC_CANDIDATES_MODE = "api";
  const destinations: string[] = [];
  globalThis.fetch = (async () => Response.json({ authenticated: false }, { status: 401 })) as typeof fetch;
  render(<AppRouterContext.Provider value={router((path) => destinations.push(path))}>
    <BusinessWorkspace><div>Profil privé</div></BusinessWorkspace>
  </AppRouterContext.Provider>);
  await waitFor(() => assert.deepEqual(destinations, ["/connexion"]));
  assert.equal(screen.queryByText("Profil privé"), null);
});
test("menu Conseiller API déconnecte sans toucher à la session démo", async () => {
  process.env.NEXT_PUBLIC_CANDIDATES_MODE = "api";
  const destinations: string[] = [];
  let logoutCalls = 0;
  globalThis.fetch = (async (path: string) => {
    assert.equal(path, "/api/auth/logout");
    logoutCalls++;
    return Response.json({ authenticated: false });
  }) as typeof fetch;
  render(<AppRouterContext.Provider value={router((path) => destinations.push(path))}>
    <PathnameContext.Provider value="/app">
    <DemoProvider><AppShell role="recruteur"><div>Contenu</div></AppShell></DemoProvider>
    </PathnameContext.Provider>
  </AppRouterContext.Provider>);
  fireEvent.click(screen.getByRole("button", { name: "Menu de la session Conseiller" }));
  fireEvent.click(screen.getByRole("link", { name: "Se déconnecter" }));
  await waitFor(() => assert.deepEqual(destinations, ["/connexion"]));
  assert.equal(logoutCalls, 1);
  assert.equal(screen.queryByText("Mode démonstration"), null);
});
