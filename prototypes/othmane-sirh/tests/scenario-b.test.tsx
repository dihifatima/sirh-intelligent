import "./setup-dom";
import { afterEach, test } from "node:test";
import assert from "node:assert/strict";
import {
  act,
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
} from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import type { ReactElement } from "react";
import {
  AppRouterContext,
  type AppRouterInstance,
} from "next/dist/shared/lib/app-router-context.shared-runtime";
import { DemoProvider } from "../src/components/demo-provider";
import { BusinessWorkspace } from "../src/components/business-workspace";
import { CVPage } from "../src/features/candidate";
import { DepositConfirmation } from "../src/features/public-deposit";
import { TalentsPage, TalentPage } from "../src/features/talents";
import { SearchPage } from "../src/features/search";
import { BusinessDashboard } from "../src/features/business-dashboard";
import { AuthPage, LandingPage } from "../src/features/public";
import { createSeed } from "../src/lib/seed";
import type { DemoState } from "../src/lib/types";
import { STORAGE_KEY, restoreState } from "../src/services/storage";
import { readCV, clearCVs } from "../src/services/cv-storage";
import { parseQuery, searchCandidates } from "../src/services/matching";
import {
  createPublicDraft,
  upsertPublicProfile,
} from "../src/services/profiles";
import {
  readSearchFilters,
  searchContext,
} from "../src/services/search-context";
afterEach(() => cleanup());
function stored(): DemoState {
  return JSON.parse(localStorage.getItem(STORAGE_KEY)!);
}
function mount(component: ReactElement) {
  const app = render(<DemoProvider>{component}</DemoProvider>);
  act(() => {
    const raw = JSON.stringify(createSeed());
    localStorage.setItem(STORAGE_KEY, raw);
    window.dispatchEvent(
      new StorageEvent("storage", { key: STORAGE_KEY, newValue: raw }),
    );
  });
  return {
    ...app,
    navigate: (next: ReactElement) =>
      app.rerender(<DemoProvider>{next}</DemoProvider>),
  };
}
function router(destinations: string[]): AppRouterInstance {
  return {
    back() {},
    forward() {},
    refresh() {},
    bfcacheId: "scenario-b",
    push(href) {
      destinations.push(href);
    },
    replace(href) {
      destinations.push(href);
    },
    prefetch() {},
  };
}

test("B : dépôt sans session, correction, PDF associé, confirmation, persistance et recherche", async () => {
  await clearCVs();
  const user = userEvent.setup();
  let reference = "";
  const app = mount(
    <CVPage publicDeposit onValidated={(id) => (reference = id)} />,
  );
  const original = structuredClone(
    stored().candidates.find((c) => c.id === "talent-1"),
  );
  assert.equal(stored().session, null);
  assert.match(
    screen.getByText(/Les informations proposées/).textContent!,
    /exemples modifiables/,
  );
  fireEvent.change(screen.getByLabelText("Choisir un CV PDF"), {
    target: {
      files: [
        new File(["%PDF-1.4\nFichier fictif"], "cv-public-test.pdf", {
          type: "application/pdf",
        }),
      ],
    },
  });
  await screen.findByRole(
    "heading",
    {
      name: "Vérifiez et corrigez les informations",
    },
    { timeout: 3000 },
  );
  assert.equal(
    (screen.getByLabelText("Nom complet *") as HTMLInputElement).value,
    "",
  );
  assert.ok(screen.getByTitle("Aperçu du CV PDF déposé"));
  await user.type(screen.getByLabelText("Nom complet *"), "Talent Public QA");
  await user.type(
    screen.getByLabelText("Adresse e-mail *"),
    "public.qa@example.com",
  );
  await user.clear(screen.getByLabelText("Années d’expérience *"));
  await user.type(screen.getByLabelText("Années d’expérience *"), "7");
  await user.type(
    screen.getByLabelText("Formation"),
    "Diplôme de démonstration",
  );
  await user.click(screen.getByRole("checkbox", { name: /J’ai vérifié/ }));
  await user.click(
    screen.getByRole("button", { name: "Valider et enregistrer mon CV" }),
  );
  await waitFor(() => assert.ok(reference));
  const data = stored();
  const profile = data.candidates.find((c) => c.id === reference)!;
  assert.equal(data.candidates.length, createSeed().candidates.length + 1);
  assert.deepEqual(
    data.candidates.find((c) => c.id === "talent-1"),
    original,
  );
  assert.equal(data.session, null);
  assert.equal(profile.source, "CV déposé");
  assert.equal(profile.processingStatus, "Normalisé");
  assert.ok(profile.ingestedAt);
  assert.equal(profile.years, 7);
  assert.ok(await readCV(reference));
  const restored = restoreState(JSON.stringify(data));
  assert.equal(restored.error, null);
  assert.equal(
    restored.data.candidates.find((c) => c.id === reference)?.education,
    "Diplôme de démonstration",
  );
  assert.ok(
    searchCandidates(
      restored.data.candidates,
      parseQuery("React TypeScript, 3 ans à Marrakech"),
    ).some((m) => m.candidate.id === reference),
  );
  app.navigate(<DepositConfirmation id={reference} />);
  assert.ok(screen.getByRole("heading", { name: "Votre CV a bien été reçu." }));
  assert.ok(screen.getByText(`CV-${reference}`));
  app.navigate(
    <TalentsPage role="recruteur" initialQuery="Talent Public QA" />,
  );
  assert.ok(screen.getByRole("heading", { name: "Talent Public QA" }));
});

test("B : doublon e-mail signalé, identifiant stable et mise à jour du même dépôt", () => {
  const state = createSeed();
  const profile = {
    ...createPublicDraft(),
    name: "QA",
    email: "qa.unique@example.com",
  };
  const next = upsertPublicProfile(state, profile);
  const updated = upsertPublicProfile(next, { ...profile, years: 9 });
  assert.equal(updated.candidates.length, state.candidates.length + 1);
  assert.equal(updated.candidates.find((c) => c.id === profile.id)?.years, 9);
  assert.throws(
    () =>
      upsertPublicProfile(next, {
        ...profile,
        id: "another",
        email: "QA.UNIQUE@EXAMPLE.COM",
      }),
    /déjà cette adresse/,
  );
  assert.equal(next.candidates.length, state.candidates.length + 1);
});

test("B : filtres combinés dans la base et réinitialisation de l’état vide", async () => {
  const user = userEvent.setup();
  mount(<TalentsPage role="recruteur" />);
  await user.selectOptions(
    screen.getByLabelText("Filtrer les talents par compétence"),
    "React",
  );
  await user.selectOptions(
    screen.getByLabelText("Filtrer les talents par ville"),
    "Marrakech",
  );
  await user.selectOptions(
    screen.getByLabelText("Filtrer les talents par expérience"),
    "3",
  );
  await user.selectOptions(
    screen.getByLabelText("Filtrer par provenance"),
    "Collecte démo",
  );
  assert.ok(screen.getByRole("heading", { name: "Nassim Lazaar" }));
  assert.equal(
    screen.queryByRole("heading", { name: "Nadia Ait Taleb" }),
    null,
  );
  await user.selectOptions(
    screen.getByLabelText("Filtrer les talents par statut"),
    "CV vérifié",
  );
  assert.ok(screen.getByRole("button", { name: "Réinitialiser les filtres" }));
  await user.click(
    screen.getByRole("button", { name: "Réinitialiser les filtres" }),
  );
  assert.equal(
    screen.getAllByRole("link", { name: "Voir le profil" }).length,
    createSeed().candidates.length,
  );
});

test("B : contexte de recherche et filtres conservés dans la fiche et le retour", () => {
  const filters = {
    city: "Marrakech",
    skill: "React",
    minYears: 3,
    availability: "Immédiate",
  };
  const q = "React TypeScript 3 ans à Marrakech";
  const app = mount(
    <SearchPage role="recruteur" initialQuery={q} initialFilters={filters} />,
  );
  const link = screen
    .getByRole("link", { name: /Ouvrir la fiche complète/ })
    .getAttribute("href")!;
  assert.ok(link.includes("city=Marrakech"));
  assert.ok(link.includes("minYears=3"));
  assert.deepEqual(
    readSearchFilters(
      Object.fromEntries(new URLSearchParams(searchContext(q, filters))),
    ),
    filters,
  );
  app.navigate(
    <TalentPage
      role="recruteur"
      id="talent-1"
      initialQuery={q}
      searchFilters={filters}
    />,
  );
  assert.ok(
    screen
      .getByRole("link", { name: "Retour aux résultats" })
      .getAttribute("href")!
      .includes("minYears=3"),
  );
  app.navigate(<TalentPage role="recruteur" id="talent-1" />);
  assert.equal(
    screen.queryByRole("tab", { name: "Matching explicable" }),
    null,
  );
  assert.equal(screen.queryByLabelText(/Score de correspondance/), null);
});

test("B : migration additive V1 sans perte et invalidation des anciennes sessions multi-acteurs", () => {
  const state = createSeed();
  state.candidates = state.candidates.slice(0, 14);
  state.candidates[0].name = "Correction conservée";
  state.session = { role: "administrateur", name: "Ancienne session" };
  const loaded = restoreState(JSON.stringify(state));
  assert.equal(loaded.data.candidates.length, 17);
  assert.equal(loaded.data.candidates[0].name, "Correction conservée");
  assert.equal(loaded.data.session, null);
  assert.deepEqual(loaded.data.jobs, state.jobs);
  assert.deepEqual(restoreState(JSON.stringify(loaded.data)).data, loaded.data);
});

test("B : accueil à deux parcours, connexion RH validée et garde de session", async () => {
  const user = userEvent.setup();
  const app = mount(<LandingPage />);
  assert.equal(
    screen.getAllByRole("link", { name: /Espace Conseiller/ }).length,
    2,
  );
  assert.ok(screen.getByRole("link", { name: /^Déposer mon CV$/ }));
  assert.equal(
    screen.queryByRole("link", {
      name: /Administrateur|Espace Candidat/,
    }),
    null,
  );
  const destinations: string[] = [];
  const rt = router(destinations);
  app.navigate(
    <AppRouterContext.Provider value={rt}>
      <AuthPage />
    </AppRouterContext.Provider>,
  );
  await user.click(
    screen.getByRole("button", { name: /Se connecter à la démo/ }),
  );
  assert.ok(screen.getByRole("alert"));
  assert.equal(stored().session, null);
  await user.type(
    screen.getByLabelText("Adresse e-mail"),
    "rh.test@example.com",
  );
  await user.type(
    screen.getByLabelText("Mot de passe de démonstration"),
    "mot-fictif-123",
  );
  await user.click(
    screen.getByRole("button", { name: /Se connecter à la démo/ }),
  );
  assert.equal(stored().session?.role, "recruteur");
  assert.equal(destinations.at(-1), "/app");
  assert.ok(!localStorage.getItem(STORAGE_KEY)!.includes("mot-fictif-123"));
  act(() => {
    const data = { ...stored(), session: null };
    const raw = JSON.stringify(data);
    localStorage.setItem(STORAGE_KEY, raw);
    window.dispatchEvent(
      new StorageEvent("storage", { key: STORAGE_KEY, newValue: raw }),
    );
  });
  app.navigate(
    <AppRouterContext.Provider value={rt}>
      <BusinessWorkspace>
        <h1>Privé</h1>
      </BusinessWorkspace>
    </AppRouterContext.Provider>,
  );
  assert.equal(screen.queryByText("Privé"), null);
  await waitFor(() => assert.equal(destinations.at(-1), "/connexion"));
});

test("B : le dashboard reflète un nouveau profil sans compter une sauvegarde comme une exécution", () => {
  // JSDOM has no layout; only state-driven counters are verified here.
  const OriginalObserver = globalThis.ResizeObserver;
  globalThis.ResizeObserver = class {
    observe() {}
    unobserve() {}
    disconnect() {}
  } as typeof ResizeObserver;
  try {
    mount(
      <AppRouterContext.Provider value={router([])}>
        <BusinessDashboard />
      </AppRouterContext.Provider>,
    );
    const count = (label: string) =>
      screen
        .getByText(label)
        .closest(".stat-card")!
        .querySelector(".stat-value")!.textContent;
    const initial = stored();
    assert.equal(
      count("Profils disponibles"),
      String(initial.candidates.length),
    );
    const profile = {
      ...createPublicDraft(),
      name: "Dashboard QA",
      email: "dashboard.qa@example.com",
    };
    const next = {
      ...upsertPublicProfile(initial, profile),
      searches: [
        ...initial.searches,
        {
          id: "saved-counter-test",
          query: "React",
          filters: { city: "", minYears: 0, skill: "", availability: "" },
          date: new Date().toISOString(),
          count: 1,
          saved: true,
        },
      ],
    };
    const searchesBefore = count("Recherches réalisées");
    act(() => {
      const raw = JSON.stringify(next);
      localStorage.setItem(STORAGE_KEY, raw);
      window.dispatchEvent(
        new StorageEvent("storage", { key: STORAGE_KEY, newValue: raw }),
      );
    });
    assert.equal(
      count("Profils disponibles"),
      String(initial.candidates.length + 1),
    );
    assert.equal(
      count("CV importés"),
      String(
        initial.candidates.filter((c) => c.source === "CV déposé").length + 1,
      ),
    );
    assert.equal(count("Recherches réalisées"), searchesBefore);
  } finally {
    globalThis.ResizeObserver = OriginalObserver;
  }
});

test("Dashboard Conseiller : recherche, import direct et liens sans modification du store", async () => {
  const user = userEvent.setup();
  const destinations: string[] = [];
  const app = mount(
    <AppRouterContext.Provider value={router(destinations)}>
      <BusinessDashboard />
    </AppRouterContext.Provider>,
  );
  const before = localStorage.getItem(STORAGE_KEY);
  assert.equal(app.container.querySelectorAll(".stat-card").length, 3);
  assert.equal(app.container.querySelector(".recharts-wrapper"), null);
  assert.equal(screen.queryByText("Meilleurs matchs récents"), null);
  assert.equal(
    screen
      .getByRole("link", { name: "Voir tous les profils" })
      .getAttribute("href"),
    "/app/talents",
  );
  assert.equal(
    screen.getByRole("link", { name: "Importer un CV" }).getAttribute("href"),
    "/app/importer-cv",
  );
  assert.equal(screen.queryByRole("dialog"), null);
  await user.type(
    screen.getByLabelText("Besoin transmis par le recruteur"),
    "React & TypeScript à Rabat{Enter}",
  );
  assert.deepEqual(destinations, [
    `/app/recherche?q=${encodeURIComponent("React & TypeScript à Rabat")}`,
  ]);
  assert.equal(localStorage.getItem(STORAGE_KEY), before);
});

test("Dashboard Conseiller : derniers imports triés par date d’entrée, limités à quatre et état vide", () => {
  const app = mount(
    <AppRouterContext.Provider value={router([])}>
      <BusinessDashboard />
    </AppRouterContext.Provider>,
  );
  const initial = stored();
  const candidates = Array.from({ length: 6 }, (_, index) => ({
    ...initial.candidates[0],
    id: `import-${index}`,
    name: `Import ${index}`,
    source: "CV déposé" as const,
    ingestedAt: `2026-10-${10 + index}T12:00:00Z`,
    updatedAt: `2026-10-${20 - index}T12:00:00Z`,
  }));
  function load(profiles: DemoState["candidates"]) {
    act(() => {
      const raw = JSON.stringify({
        ...initial,
        candidates: [...initial.candidates, ...profiles],
      });
      localStorage.setItem(STORAGE_KEY, raw);
      window.dispatchEvent(
        new StorageEvent("storage", { key: STORAGE_KEY, newValue: raw }),
      );
    });
  }
  // Use later ingestion dates than the seed while keeping modification order reversed.
  candidates.forEach((candidate, index) => {
    candidate.ingestedAt = `2099-01-0${index + 1}T12:00:00Z`;
  });
  load(candidates);
  const links = Array.from(
    app.container.querySelectorAll(".recent-imports .text-link"),
  );
  assert.deepEqual(
    links.map((link) => link.textContent),
    ["Import 5", "Import 4", "Import 3", "Import 2"],
  );
  assert.equal(links[0].getAttribute("href"), "/app/talents/import-5");
  act(() => {
    const raw = JSON.stringify({
      ...initial,
      candidates: initial.candidates.map((candidate) => ({
        ...candidate,
        source: "Profil direct",
      })),
    });
    localStorage.setItem(STORAGE_KEY, raw);
    window.dispatchEvent(
      new StorageEvent("storage", { key: STORAGE_KEY, newValue: raw }),
    );
  });
  assert.ok(
    screen.getByRole("heading", {
      name: "Aucun profil importé pour le moment",
    }),
  );
});
