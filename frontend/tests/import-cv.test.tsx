import "./setup-dom";
import { afterEach, beforeEach, test } from "node:test";
import assert from "node:assert/strict";
import {
  act,
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import type { ReactElement } from "react";
import { DemoProvider } from "../src/components/demo-provider";
import { CareerPath } from "../src/components/career-path";
import { ImportCVPage } from "../src/features/import-cv";
import { TalentPage, TalentsPage, CVViewer } from "../src/features/talents";
import { BusinessDashboard } from "../src/features/business-dashboard";
import { AppRouterContext } from "next/dist/shared/lib/app-router-context.shared-runtime";
import { createSeed } from "../src/lib/seed";
import type { DemoState } from "../src/lib/types";
import { STORAGE_KEY, restoreState } from "../src/services/storage";
import { readCV } from "../src/services/cv-storage";
import { POST } from "../src/app/api/cv/analyze/route";
import {
  cvAlice,
  cvBilal,
  imageOnlyPDF,
  modernCVPDF,
  textPDF,
} from "./helpers/pdf-fixtures";
import { demoImportDraft } from "./helpers/import-draft";
import { navigation } from "../src/components/app-shell";

const originalFetch = globalThis.fetch;
// Only transport is replaced: the actual route, PDF.js and structurer run for every analysis.
beforeEach(() => {
  globalThis.fetch = async (input, init) => {
    assert.equal(input, "/api/cv/analyze");
    const bytes = await (init!.body as File).arrayBuffer();
    return POST(
      new Request("http://localhost:3000/api/cv/analyze", {
        method: "POST",
        headers: init!.headers,
        body: bytes,
      }),
    );
  };
});
afterEach(() => {
  cleanup();
  globalThis.fetch = originalFetch;
});
function stored(): DemoState {
  return JSON.parse(localStorage.getItem(STORAGE_KEY)!);
}
function load(data: DemoState) {
  act(() => {
    const raw = JSON.stringify(data);
    localStorage.setItem(STORAGE_KEY, raw);
    window.dispatchEvent(
      new StorageEvent("storage", { key: STORAGE_KEY, newValue: raw }),
    );
  });
}
function mount(component: ReactElement = <ImportCVPage />) {
  const app = render(<DemoProvider>{component}</DemoProvider>);
  load(createSeed());
  return {
    ...app,
    navigate: (next: ReactElement) =>
      app.rerender(<DemoProvider>{next}</DemoProvider>),
  };
}
async function pdfFile(lines = cvAlice, name = "alice-fictive.pdf") {
  return new File([Buffer.from(await textPDF(lines))], name, {
    type: "application/pdf",
  });
}
async function upload(file: File) {
  fireEvent.change(
    screen.getByLabelText(/Choisir un CV PDF|Remplacer le CV PDF/),
    { target: { files: [file] } },
  );
  await screen.findByTitle("Aperçu du CV PDF importé");
  await waitFor(() =>
    assert.equal(
      screen
        .getByRole("button", { name: "Analyser le CV" })
        .hasAttribute("disabled"),
      false,
    ),
  );
}
async function analyze() {
  fireEvent.click(screen.getByRole("button", { name: "Analyser le CV" }));
  await screen.findByRole(
    "heading",
    { name: "Parcours extrait du CV" },
    { timeout: 10000 },
  );
}
function field(label: string, value: string) {
  fireEvent.change(screen.getByLabelText(label), { target: { value } });
}
async function save() {
  fireEvent.click(
    screen.getByRole("button", { name: "Enregistrer le profil" }),
  );
  await screen.findByRole(
    "heading",
    { name: "Le profil a été enregistré" },
    { timeout: 3000 },
  );
}

test("Import réel : PDF valide, glisser-déposer, aperçu, remplacement et rejets de format/taille", async () => {
  assert.ok(navigation.recruteur.some((item) => item.path === "importer-cv"));
  mount();
  for (const [file, message] of [
    [new File(["texte"], "test.txt"), /format PDF/],
    [new File([new Uint8Array(5 * 1024 * 1024 + 1)], "trop-grand.pdf"), /5 Mo/],
  ] as const) {
    fireEvent.change(screen.getByLabelText("Choisir un CV PDF"), {
      target: { files: [file] },
    });
    await waitFor(() =>
      assert.match(screen.getByRole("alert").textContent!, message),
    );
    assert.equal(screen.queryByTitle("Aperçu du CV PDF importé"), null);
  }
  fireEvent.drop(document.querySelector(".import-upload")!, {
    dataTransfer: { files: [await pdfFile()] },
  });
  await screen.findByTitle("Aperçu du CV PDF importé");
  await upload(await pdfFile(cvBilal, "bilal-fictif.pdf"));
  await analyze();
  assert.ok(screen.getByRole("heading", { name: "Bilal Mansouri" }));
  assert.equal(screen.queryByText("Alice Martin"), null);
  assert.equal(screen.queryByRole("textbox"), null);
  assert.equal(document.querySelectorAll(".career-event").length, 5);
  assert.ok(screen.getByText(/Années d’expérience déclarées/));
});

test("Import réel : schéma sans saisie, stockage, dashboard, base, fiche et PDF", async () => {
  const app = mount(),
    original = structuredClone(stored().candidates);
  const file = await pdfFile();
  await upload(file);
  await analyze();
  assert.ok(screen.getByRole("heading", { name: "Alice Martin" }));
  assert.equal(screen.queryByRole("textbox"), null);
  assert.ok(
    document
      .querySelector(".career-rail path")
      ?.getAttribute("d")
      ?.includes(" C "),
  );
  assert.equal(
    screen.queryByRole("button", { name: /Charger un exemple/ }),
    null,
  );
  await save(); // No form input and no mandatory verification checkbox.
  const candidate = stored().candidates.at(-1)!;
  assert.equal(candidate.name, "Alice Martin");
  assert.equal(candidate.importMode, "pdf-text");
  assert.equal(candidate.cvValidated, false);
  assert.deepEqual(stored().candidates.slice(0, -1), original);
  assert.equal((await readCV(candidate.id))?.name, "alice-fictive.pdf");
  const savedFile = await readCV(candidate.id);
  assert.ok(savedFile instanceof File);
  assert.equal(savedFile.type, file.type);
  assert.equal(savedFile.lastModified, file.lastModified);
  assert.deepEqual(await savedFile.arrayBuffer(), await file.arrayBuffer());
  const restored = restoreState(localStorage.getItem(STORAGE_KEY));
  assert.equal(restored.error, null);
  load(restored.data);
  app.navigate(
    <AppRouterContext.Provider
      value={{
        back() {},
        forward() {},
        refresh() {},
        bfcacheId: "pdf-test",
        push() {},
        replace() {},
        prefetch() {},
      }}
    >
      <BusinessDashboard />
    </AppRouterContext.Provider>,
  );
  const stat = (label: string) =>
    screen.getByText(label).closest(".stat-card")?.querySelector(".stat-value")
      ?.textContent;
  assert.equal(stat("Profils disponibles"), String(original.length + 1));
  assert.equal(
    stat("CV importés"),
    String(original.filter((c) => c.source === "CV déposé").length + 1),
  );
  app.navigate(<TalentsPage role="recruteur" />);
  field("Rechercher dans les talents", "Alice Martin");
  assert.ok(screen.getByRole("heading", { name: "Alice Martin" }));
  app.navigate(
    <TalentPage
      role="recruteur"
      id={candidate.id}
      initialQuery="React TypeScript"
    />,
  );
  assert.ok(screen.getByRole("tab", { name: "Matching explicable" }));
  fireEvent.click(screen.getByRole("tab", { name: "Parcours professionnel" }));
  assert.equal(document.querySelectorAll(".career-event").length, 5);
  fireEvent.click(
    screen.getByRole("button", { name: /Voir Licence Informatique/ }),
  );
  assert.ok(screen.getByRole("heading", { name: "Licence Informatique" }));
  assert.ok(screen.getByText(/Texte source du PDF/));
  fireEvent.click(screen.getByRole("button", { name: "Fermer les détails" }));
  app.navigate(<CVViewer candidate={candidate} onClose={() => {}} />);
  await waitFor(() =>
    assert.ok(document.querySelector("iframe[src^='blob:']")),
  );
});

test("Import réel : corrections facultatives, dates invalides, ajout et suppression", async () => {
  mount();
  await upload(await pdfFile());
  await analyze();
  fireEvent.click(
    screen.getByRole("button", {
      name: "Corriger les informations (facultatif)",
    }),
  );
  assert.equal(
    (screen.getByLabelText("Nom et prénom") as HTMLInputElement).value,
    "Alice Martin",
  );
  field("Nom et prénom", "Alice Martin Corrigée");
  const formation = screen.getByRole("group", { name: "Formation 1" });
  fireEvent.change(within(formation).getByLabelText("Date de fin"), {
    target: { value: "2010" },
  });
  fireEvent.click(
    screen.getByRole("button", { name: "Actualiser le parcours" }),
  );
  assert.match(screen.getByRole("alert").textContent!, /date de fin/);
  fireEvent.change(within(formation).getByLabelText("Date de fin"), {
    target: { value: "2020" },
  });
  fireEvent.click(screen.getByRole("button", { name: "Ajouter : Projet" }));
  const project = screen.getByRole("group", { name: "Projet 2" });
  fireEvent.change(within(project).getByLabelText("Nom du projet"), {
    target: { value: "Projet corrigé sans date" },
  });
  const stage = screen.getByRole("group", { name: "Stage 1" });
  fireEvent.click(
    within(stage).getByRole("button", { name: "Supprimer cette étape" }),
  );
  fireEvent.click(
    screen.getByRole("button", { name: "Actualiser le parcours" }),
  );
  assert.ok(screen.getByRole("heading", { name: "Alice Martin Corrigée" }));
  assert.ok(
    screen.getByRole("button", { name: /Voir Projet corrigé sans date/ }),
  );
  fireEvent.click(screen.getByRole("checkbox", { name: /J’ai vérifié/ }));
  await save();
  assert.equal(stored().candidates.at(-1)?.cvValidated, true);
});

test("Import réel : OCR nécessaire et PDF corrompu ne donnent aucun schéma inventé", async () => {
  mount();
  const before = localStorage.getItem(STORAGE_KEY);
  for (const [bytes, message] of [
    [await imageOnlyPDF(), /OCR/],
    [new TextEncoder().encode("%PDF-1.4\nfichier corrompu"), /corrompu/],
  ] as const) {
    await upload(
      new File([Buffer.from(bytes)], "illisible.pdf", {
        type: "application/pdf",
      }),
    );
    fireEvent.click(screen.getByRole("button", { name: "Analyser le CV" }));
    await waitFor(
      () => assert.match(screen.getByRole("alert").textContent!, message),
      { timeout: 5000 },
    );
    assert.equal(document.querySelector(".career-route"), null);
    assert.equal(
      screen.queryByRole("button", { name: "Enregistrer le profil" }),
      null,
    );
  }
  assert.equal(localStorage.getItem(STORAGE_KEY), before);
});

test("Import réel : doublon signalé et création distincte après revue", async () => {
  mount();
  const seed = stored();
  seed.candidates[0] = {
    ...seed.candidates[0],
    name: "Alice Martin",
    email: "alice.martin@example.test",
  };
  load(seed);
  const previous = structuredClone(seed.candidates[0]);
  await upload(await pdfFile());
  await analyze();
  fireEvent.click(
    screen.getByRole("button", { name: "Enregistrer le profil" }),
  );
  assert.ok(
    screen.getByRole("dialog", { name: "Vérifier les doublons probables" }),
  );
  assert.equal(stored().candidates.length, seed.candidates.length);
  fireEvent.click(
    screen.getByRole("button", { name: "Revenir à la vérification" }),
  );
  fireEvent.click(
    screen.getByRole("button", { name: "Enregistrer le profil" }),
  );
  fireEvent.click(
    screen.getByRole("button", {
      name: "Créer un profil distinct après vérification",
    }),
  );
  await screen.findByRole("heading", { name: "Le profil a été enregistré" });
  assert.deepEqual(stored().candidates[0], previous);
  assert.equal(stored().candidates.length, seed.candidates.length + 1);
});

test("Parcours : clavier, détails et état sans dates", async () => {
  const user = userEvent.setup(),
    events = demoImportDraft().events;
  const app = render(<CareerPath events={events} />);
  const first = screen.getByRole("button", {
    name: /Voir Master informatique/,
  });
  first.focus();
  await user.keyboard("{Enter}");
  assert.ok(screen.getByRole("heading", { name: "Master informatique" }));
  assert.ok(first.classList.contains("is-selected"));
  fireEvent.click(screen.getByRole("button", { name: "Fermer les détails" }));
  assert.match(
    document.activeElement?.getAttribute("aria-label") ?? "",
    /Étape 1/,
  );
  app.rerender(<CareerPath events={[]} />);
  assert.ok(screen.getByText("Un parcours à compléter"));
  app.rerender(<CareerPath events={[events.at(-1)!]} />);
  assert.equal(document.querySelector(".career-rail"), null);
});

test("Chemin ondulé : 1, 3, 5, 10 et 15 étapes, clavier et dates à préciser", async () => {
  const seed = demoImportDraft().events[0];
  const user = userEvent.setup();
  const app = render(<CareerPath events={[]} />);
  for (const count of [1, 3, 5, 10, 15]) {
    const events = Array.from({ length: count }, (_, i) => ({
      ...seed,
      id: `visual-${i}`,
      title: `Formation ${i + 1}`,
      start: String(2010 + i),
      end: "",
      description: "Description de référence.\nMission détaillée.",
    }));
    app.rerender(<CareerPath events={events} />);
    assert.equal(document.querySelectorAll(".career-event").length, count);
    assert.equal(document.querySelectorAll(".career-node").length, count);
    assert.equal(
      document.querySelector(".career-rail")?.getAttribute("viewBox"),
      `0 0 800 ${Math.ceil(count / 3) * 210}`,
    );
    const node = screen.getByRole("button", { name: "Étape 1 : Formation 1" });
    node.focus();
    await user.keyboard("{Enter}");
    assert.ok(screen.getByRole("heading", { name: "Formation 1" }));
    assert.ok(
      within(
        screen.getByRole("region", { name: "Détails de l’étape sélectionnée" }),
      ).getByText(/Mission détaillée/),
    );
    assert.equal(node.getAttribute("aria-pressed"), "true");
    await user.keyboard("{End}");
    assert.match(
      document.activeElement?.getAttribute("aria-label") ?? "",
      new RegExp(`Étape ${count} :`),
    );
    await user.keyboard("{Home}");
    assert.equal(document.activeElement, node);
    fireEvent.click(screen.getByRole("button", { name: "Fermer les détails" }));
  }
  app.rerender(
    <CareerPath events={[{ ...seed, id: "unknown", start: "", end: "" }]} />,
  );
  assert.ok(screen.getByRole("heading", { name: "Dates à préciser" }));
  assert.equal(document.querySelector(".career-rail"), null);
});

test("Import réel : échec IndexedDB et reprise sans ajout fantôme", async () => {
  mount();
  await upload(await pdfFile());
  await analyze();
  const before = localStorage.getItem(STORAGE_KEY),
    open = indexedDB.open;
  try {
    indexedDB.open = () => {
      throw new Error("Stockage PDF indisponible pour le test");
    };
    fireEvent.click(
      screen.getByRole("button", { name: "Enregistrer le profil" }),
    );
    await waitFor(() =>
      assert.match(
        screen.getByRole("alert").textContent!,
        /Stockage PDF indisponible/,
      ),
    );
    assert.equal(localStorage.getItem(STORAGE_KEY), before);
  } finally {
    indexedDB.open = open;
  }
  await save();
});

test("Import réel : quota localStorage et reprise sans duplication", async () => {
  mount();
  await upload(await pdfFile());
  await analyze();
  const before = localStorage.getItem(STORAGE_KEY),
    prototype = Object.getPrototypeOf(localStorage),
    setItem = prototype.setItem;
  try {
    prototype.setItem = function (key: string, value: string) {
      if (key === STORAGE_KEY) throw new Error("Quota de test");
      return setItem.call(this, key, value);
    };
    fireEvent.click(
      screen.getByRole("button", { name: "Enregistrer le profil" }),
    );
    await screen.findByRole("heading", {
      name: "Le profil reste dans cet onglet",
    });
    assert.equal(localStorage.getItem(STORAGE_KEY), before);
  } finally {
    prototype.setItem = setItem;
  }
  fireEvent.click(
    screen.getByRole("button", { name: "Réessayer la sauvegarde locale" }),
  );
  await screen.findByRole("heading", { name: "Le profil a été enregistré" });
  assert.equal(stored().candidates.length, createSeed().candidates.length + 1);
});

test("CV moderne : courbe automatique, persistance et réanalyse du même profil", async () => {
  const app = mount();
  const originals = structuredClone(stored().candidates);
  await upload(
    new File([Buffer.from(await modernCVPDF())], "nora-fictive.pdf", {
      type: "application/pdf",
    }),
  );
  await analyze();
  assert.equal(document.querySelectorAll(".career-event").length, 9);
  assert.ok(
    document
      .querySelector(".career-rail path")
      ?.getAttribute("d")
      ?.includes(" C "),
  );
  assert.equal(screen.queryByRole("textbox"), null);
  await save();
  const candidate = stored().candidates.at(-1)!;
  const count = stored().candidates.length;
  const restored = restoreState(localStorage.getItem(STORAGE_KEY));
  assert.equal(restored.error, null);
  load(restored.data);
  app.navigate(<TalentPage role="recruteur" id={candidate.id} />);
  fireEvent.click(screen.getByRole("tab", { name: "Parcours professionnel" }));
  assert.equal(document.querySelectorAll(".career-event").length, 9);
  assert.equal(
    screen.getByRole("link", { name: "Réanalyser le CV" }).getAttribute("href"),
    `/app/importer-cv?reanalyze=${candidate.id}`,
  );
  app.navigate(<ImportCVPage candidateId={candidate.id} />);
  await screen.findByTitle("Aperçu du CV PDF importé");
  await analyze();
  assert.equal(document.querySelectorAll(".career-event").length, 9);
  fireEvent.click(
    screen.getByRole("button", { name: "Mettre à jour ce profil" }),
  );
  await screen.findByRole("heading", { name: "Le profil a été enregistré" });
  assert.equal(stored().candidates.length, count);
  assert.equal(stored().candidates.at(-1)?.id, candidate.id);
  assert.equal(stored().candidates.at(-1)?.ingestedAt, candidate.ingestedAt);
  assert.deepEqual(stored().candidates.slice(0, -1), originals);
  assert.equal((await readCV(candidate.id))?.name, "nora-fictive.pdf");
});

test("Extraction vide : statut Brut, nouvel essai en échec et données conservées", async () => {
  mount();
  await upload(
    await pdfFile([
      "Nora El Amrani",
      "COMPÉTENCES TECHNIQUES",
      "Python, SQL",
      "EXPÉRIENCES PROFESSIONNELLES",
    ]),
  );
  fireEvent.click(screen.getByRole("button", { name: "Analyser le CV" }));
  await screen.findByRole("heading", {
    name: "Extraction du parcours incomplète",
  });
  assert.equal(document.querySelector(".career-rail"), null);
  const transport = globalThis.fetch;
  globalThis.fetch = async () => {
    throw new Error("Échec de réanalyse de test");
  };
  fireEvent.click(screen.getByRole("button", { name: "Réanalyser le CV" }));
  await waitFor(() =>
    assert.match(screen.getByRole("alert").textContent!, /Échec de réanalyse/),
  );
  globalThis.fetch = transport;
  assert.ok(screen.getByRole("heading", { name: "Nora El Amrani" }));
  await save();
  const candidate = stored().candidates.at(-1)!;
  assert.equal(candidate.processingStatus, "Brut");
  assert.equal(candidate.cvValidated, false);
  assert.deepEqual(candidate.skills, ["Python", "SQL"]);
  assert.equal(candidate.careerEvents?.length, 0);
  assert.ok(await readCV(candidate.id));
});
