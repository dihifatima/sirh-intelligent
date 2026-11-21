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
  within,
} from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import type { ReactElement } from "react";
import { DemoProvider, useDemo } from "../src/components/demo-provider";
import { createSeed } from "../src/lib/seed";
import type { DemoState } from "../src/lib/types";
import { STORAGE_KEY, RECOVERY_KEY } from "../src/services/storage";
import { clearCVs, readCV } from "../src/services/cv-storage";
import { SearchPage, SearchesPage } from "../src/features/search";
import { JobPage, JobsPage } from "../src/features/jobs";
import {
  ApplicationsPage,
  IntroductionsPage,
} from "../src/features/applications";
import { CVPage, ProfilePage } from "../src/features/candidate";
import {
  CollectionsPage,
  RolesPage,
  SourcesPage,
  UsersPage,
} from "../src/features/admin";
import { TalentPage } from "../src/features/talents";
import { AppShell } from "../src/components/app-shell";
import {
  AppRouterContext,
  type AppRouterInstance,
} from "next/dist/shared/lib/app-router-context.shared-runtime";
import { PathnameContext } from "next/dist/shared/lib/hooks-client-context.shared-runtime";

afterEach(() => cleanup());
function renderApp(component: ReactElement) {
  const result = render(<DemoProvider>{component}</DemoProvider>);
  act(() => {
    const raw = JSON.stringify(createSeed());
    localStorage.setItem(STORAGE_KEY, raw);
    window.dispatchEvent(
      new StorageEvent("storage", { key: STORAGE_KEY, newValue: raw }),
    );
  });
  return {
    ...result,
    navigate: (page: ReactElement) =>
      result.rerender(<DemoProvider>{page}</DemoProvider>),
  };
}
function stored(): DemoState {
  return JSON.parse(localStorage.getItem(STORAGE_KEY) ?? "{}");
}

test("Recherche : chargement, filtres, fiche, explications et recherche sauvegardée", async () => {
  const user = userEvent.setup();
  const app = renderApp(<SearchPage role="recruteur" />);
  await user.click(
    screen.getByRole("button", { name: "Rechercher des talents" }),
  );
  assert.ok(screen.getByRole("status").textContent?.includes("analysons"));
  await waitFor(
    () =>
      assert.equal(
        (
          screen.getByRole("button", {
            name: "Enregistrer",
          }) as HTMLButtonElement
        ).disabled,
        false,
      ),
    { timeout: 2500 },
  );
  await user.selectOptions(screen.getByLabelText("Localisation"), "Marrakech");
  await user.selectOptions(screen.getByLabelText("Expérience minimale"), "3");
  await user.selectOptions(screen.getByLabelText("Disponibilité"), "Immédiate");
  assert.ok(screen.getByRole("heading", { name: /1 talent trouvé/ }));
  await user.click(screen.getByRole("tab", { name: "Matching explicable" }));
  assert.ok(screen.getByText("60 / 60 points obtenus"));
  assert.ok(screen.getByText("20 / 20 points obtenus"));
  const fullLink = screen.getByRole("link", {
    name: /Ouvrir la fiche complète/,
  });
  assert.ok(fullLink.getAttribute("href")?.includes("?q="));
  await user.click(screen.getByRole("button", { name: "Enregistrer" }));
  const saved = stored().searches.find((s) => s.saved);
  assert.ok(saved);
  assert.equal(saved.filters.city, "Marrakech");
  app.navigate(<SearchesPage role="recruteur" />);
  assert.ok(
    screen
      .getByRole("link", { name: "Relancer" })
      .getAttribute("href")
      ?.includes(saved.id),
  );
  app.navigate(<SearchPage key="replay" role="recruteur" savedId={saved.id} />);
  assert.equal(
    (screen.getByLabelText("Disponibilité") as HTMLSelectElement).value,
    "Immédiate",
  );
});

test("Recherche inconnue : l’état vide remplace les résultats", async () => {
  const user = userEvent.setup();
  renderApp(<SearchPage role="recruteur" />);
  const input = screen.getByRole("textbox", {
    name: "Décrivez votre candidat idéal",
  });
  await user.clear(input);
  await user.type(input, "astronaute quantique");
  await user.click(
    screen.getByRole("button", { name: "Rechercher des talents" }),
  );
  await screen.findByRole(
    "heading",
    { name: "Aucun profil pour cette recherche" },
    { timeout: 2500 },
  );
  assert.equal(
    screen.queryByRole("button", { name: /Voir le profil de/ }),
    null,
  );
});

test("Offre : création, affichage candidat, candidature, doublon et mise à jour recruteur", async () => {
  const user = userEvent.setup();
  const app = renderApp(<JobsPage role="recruteur" />);
  await user.click(screen.getByRole("button", { name: "Créer une offre" }));
  const dialog = within(screen.getByRole("dialog"));
  await user.type(
    dialog.getByLabelText("Intitulé du poste *"),
    "Frontend QA démonstration",
  );
  await user.type(
    dialog.getByLabelText("Compétences recherchées *"),
    "React, TypeScript",
  );
  await user.type(
    dialog.getByLabelText("Présentation du poste *"),
    "Un poste de test pour vérifier le parcours multi-acteurs.",
  );
  await user.type(
    dialog.getByLabelText("Missions principales *"),
    "Créer des interfaces accessibles.",
  );
  await user.click(dialog.getByRole("button", { name: "Enregistrer l’offre" }));
  const job = stored().jobs.find(
    (j) => j.title === "Frontend QA démonstration",
  );
  assert.ok(job);
  assert.equal(job.status, "Publiée");
  app.navigate(<JobPage role="candidat" id={job.id} />);
  await user.click(
    screen.getByRole("button", { name: "Postuler à cette offre" }),
  );
  await user.type(
    screen.getByLabelText("Quelques mots pour présenter votre candidature"),
    "Je souhaite rejoindre votre équipe.",
  );
  await user.click(
    screen.getByRole("button", { name: "Confirmer ma candidature" }),
  );
  assert.ok(screen.getByRole("heading", { name: "Vous avez déjà postulé" }));
  assert.equal(
    stored().applications.filter((a) => a.jobId === job.id).length,
    1,
  );
  app.navigate(<ApplicationsPage role="recruteur" jobId={job.id} />);
  await user.selectOptions(
    screen.getByLabelText("Statut de la candidature de Salma Boussoufa"),
    "Entretien",
  );
  app.navigate(
    <ApplicationsPage
      key="candidate-applications"
      role="candidat"
      jobId={job.id}
    />,
  );
  assert.ok(screen.getByText("Entretien", { selector: ".badge" }));
  await user.click(screen.getByRole("button", { name: "Retirer" }));
  await user.click(
    screen.getByRole("button", { name: "Retirer ma candidature" }),
  );
  assert.equal(
    stored().applications.find((a) => a.jobId === job.id)?.status,
    "Retirée",
  );
});

test("Offre : modification persistée et brouillon masqué au candidat", async () => {
  const user = userEvent.setup();
  const app = renderApp(<JobPage role="recruteur" id="offre-1" />);
  await user.click(screen.getByRole("button", { name: "Modifier l’offre" }));
  const title = screen.getByLabelText("Intitulé du poste *");
  await user.clear(title);
  await user.type(title, "Poste révisé");
  await user.selectOptions(
    screen.getByLabelText("Statut de l’offre"),
    "Brouillon",
  );
  await user.click(screen.getByRole("button", { name: "Enregistrer l’offre" }));
  assert.equal(
    stored().jobs.find((j) => j.id === "offre-1")?.title,
    "Poste révisé",
  );
  app.navigate(<JobPage key="candidate" role="candidat" id="offre-1" />);
  assert.ok(screen.getByRole("heading", { name: "Offre indisponible" }));
});

test("Profil : sauvegarde partagée et contexte de matching conservé", async () => {
  const user = userEvent.setup();
  const app = renderApp(<ProfilePage />);
  const skills = screen.getByLabelText("Compétences *");
  await user.clear(skills);
  await user.type(skills, "Python, SQL, Power BI");
  await user.click(
    screen.getByRole("button", { name: "Enregistrer mon profil" }),
  );
  assert.deepEqual(stored().candidates[0].skills, [
    "Python",
    "SQL",
    "Power BI",
  ]);
  app.navigate(
    <TalentPage
      role="recruteur"
      id="talent-1"
      initialQuery="Python SQL à Casablanca"
    />,
  );
  assert.ok(
    screen.getByText("Contexte de recherche : Python SQL à Casablanca"),
  );
  await user.click(screen.getByRole("tab", { name: "Matching explicable" }));
  assert.ok(screen.getByText("60 / 60 points obtenus"));
});

test("CV : rejet du format, simulation, correction, validation et conservation du fichier", async () => {
  await clearCVs();
  const user = userEvent.setup();
  renderApp(<CVPage />);
  const input = screen.getByLabelText("Choisir un CV PDF");
  fireEvent.change(input, {
    target: {
      files: [new File(["faux"], "cv.pdf", { type: "application/pdf" })],
    },
  });
  await screen.findByRole("alert");
  assert.match(screen.getByRole("alert").textContent ?? "", /PDF valide/);
  fireEvent.change(input, {
    target: {
      files: [
        new File(["%PDF-1.4\nDocument fictif de test"], "cv-test.pdf", {
          type: "application/pdf",
        }),
      ],
    },
  });
  await screen.findByRole(
    "heading",
    { name: "Vérifiez et corrigez les informations" },
    { timeout: 2500 },
  );
  const name = screen.getByLabelText("Nom complet *");
  await user.clear(name);
  await user.type(name, "Salma Profil Validé");
  await user.click(
    screen.getByRole("checkbox", { name: /J’ai vérifié et corrigé/ }),
  );
  await user.click(
    screen.getByRole("button", { name: "Valider et enregistrer mon CV" }),
  );
  await screen.findByRole("heading", {
    name: "Votre CV est enregistré et votre profil est à jour.",
  });
  assert.equal(stored().candidates[0].name, "Salma Profil Validé");
  assert.equal(stored().candidates[0].cvValidated, true);
  assert.equal(stored().candidates[0].source, "CV déposé");
  const savedFile = await readCV("talent-1");
  assert.ok(savedFile);
  assert.match(await savedFile.text(), /^%PDF/);
});

test("Conseiller : création et suivi d’un rapprochement", async () => {
  const user = userEvent.setup();
  renderApp(<IntroductionsPage />);
  await user.click(
    screen.getByRole("button", { name: "Proposer un rapprochement" }),
  );
  await user.selectOptions(screen.getByLabelText("Candidat *"), "talent-1");
  await user.selectOptions(
    screen.getByLabelText("Offre d’emploi *"),
    "offre-1",
  );
  await user.type(
    screen.getByLabelText("Note de suivi"),
    "Profil pertinent pour ce poste.",
  );
  await user.click(
    screen.getByRole("button", { name: "Enregistrer le rapprochement" }),
  );
  await user.selectOptions(
    screen.getByLabelText("Suivi du rapprochement de Salma Boussoufa"),
    "En cours",
  );
  assert.equal(
    stored().introductions.find((i) => i.candidateId === "talent-1")?.status,
    "En cours",
  );
  const history = stored().introductions.find(
    (i) => i.candidateId === "talent-1",
  )?.history;
  assert.deepEqual(
    history?.map((entry) => entry.status),
    ["Proposé", "En cours"],
  );
  assert.ok(history?.every((entry) => Number.isFinite(Date.parse(entry.date))));
});

test("V2 : correction complète du profil, dépôt CV prérempli et identité partagée avec l’administrateur", async () => {
  await clearCVs();
  const user = userEvent.setup();
  const app = renderApp(<ProfilePage />);
  for (const [label, value] of [
    ["Nom complet *", "Profil V2"],
    ["Titre professionnel *", "Ingénieur DevOps"],
    ["Compétences *", "Docker, Kubernetes, AWS"],
    ["Années d’expérience *", "6"],
  ]) {
    await user.clear(screen.getByLabelText(label));
    await user.type(screen.getByLabelText(label), value);
  }
  await user.selectOptions(screen.getByLabelText("Ville *"), "Rabat");
  const skills = screen.getByLabelText("Compétences *");
  assert.equal(
    document.getElementById(skills.getAttribute("aria-describedby")!)
      ?.textContent,
    "Séparez les compétences par des virgules.",
  );
  await user.click(
    screen.getByRole("button", { name: "Enregistrer mon profil" }),
  );
  app.navigate(<CVPage />);
  fireEvent.change(screen.getByLabelText("Choisir un CV PDF"), {
    target: {
      files: [
        new File(["%PDF-1.4\nCV V2"], "cv-v2.pdf", { type: "application/pdf" }),
      ],
    },
  });
  await screen.findByRole("heading", {
    name: "Vérifiez et corrigez les informations",
  });
  assert.equal(
    (screen.getByLabelText("Titre professionnel *") as HTMLInputElement).value,
    "Ingénieur DevOps",
  );
  assert.equal(
    (screen.getByLabelText("Années d’expérience *") as HTMLInputElement).value,
    "6",
  );
  assert.equal(
    (screen.getByLabelText("Compétences *") as HTMLInputElement).value,
    "Docker, Kubernetes, AWS",
  );
  assert.equal(
    (screen.getByLabelText("Ville *") as HTMLSelectElement).value,
    "Rabat",
  );
  assert.match(
    screen.getByText(/Les informations proposées/).textContent ?? "",
    /ne sont pas encore extraites automatiquement/,
  );
  await user.click(screen.getByRole("checkbox", { name: /J’ai vérifié/ }));
  await user.click(
    screen.getByRole("button", { name: "Valider et enregistrer mon CV" }),
  );
  await screen.findByRole("heading", {
    name: "Votre CV est enregistré et votre profil est à jour.",
  });
  const raw = localStorage.getItem(STORAGE_KEY)!;
  act(() =>
    window.dispatchEvent(
      new StorageEvent("storage", { key: STORAGE_KEY, newValue: raw }),
    ),
  );
  app.navigate(<UsersPage />);
  assert.ok(screen.getByText("Profil V2"));
  app.navigate(
    <TalentPage
      role="conseiller"
      id="talent-1"
      initialQuery="Docker Kubernetes AWS, quatre ans minimum"
    />,
  );
  const overview = screen.getByRole("tab", { name: "Vue d’ensemble" });
  overview.focus();
  await user.keyboard("{ArrowRight}");
  assert.equal(
    document.activeElement,
    screen.getByRole("tab", { name: "Matching explicable" }),
  );
  assert.ok(screen.getByText("80 / 80 points sur les critères évalués"));
  assert.equal(screen.getAllByText("10 points neutres").length, 2);
});

test("V2 : annulation de modale au clavier et retour du focus", async () => {
  const user = userEvent.setup();
  renderApp(<UsersPage />);
  const opener = screen.getByRole("button", { name: "Ajouter un utilisateur" });
  await user.click(opener);
  const dialog = screen.getByRole("dialog");
  assert.ok(dialog.getAttribute("aria-labelledby"));
  fireEvent(dialog, new Event("cancel", { bubbles: false, cancelable: true }));
  assert.equal(screen.queryByRole("dialog"), null);
  assert.equal(document.activeElement, opener);
});

function StorageProbe() {
  const { data, update, storageError } = useDemo();
  return (
    <>
      <p>{data.settings.organization}</p>
      <p role="alert">{storageError}</p>
      <button
        onClick={() =>
          update((state) => ({
            ...state,
            settings: { ...state.settings, organization: "Après récupération" },
          }))
        }
      >
        Modifier le stockage isolé
      </button>
    </>
  );
}

test("V2 : les données incompatibles sont sauvegardées avant une nouvelle écriture", async () => {
  const user = userEvent.setup();
  renderApp(<StorageProbe />);
  localStorage.removeItem(RECOVERY_KEY);
  const invalid = '{"saisieOriginale": "à récupérer"';
  act(() => {
    localStorage.setItem(STORAGE_KEY, invalid);
    window.dispatchEvent(
      new StorageEvent("storage", { key: STORAGE_KEY, newValue: invalid }),
    );
  });
  assert.equal(localStorage.getItem(RECOVERY_KEY), invalid);
  assert.equal(localStorage.getItem(STORAGE_KEY), invalid);
  await user.click(
    screen.getByRole("button", { name: "Modifier le stockage isolé" }),
  );
  assert.equal(localStorage.getItem(RECOVERY_KEY), invalid);
  assert.equal(stored().settings.organization, "Après récupération");
});

test("V2 : un quota empêche tout écrasement des données incompatibles", async () => {
  const user = userEvent.setup();
  renderApp(<StorageProbe />);
  const invalid = "{données originales incomplètes";
  localStorage.setItem(STORAGE_KEY, invalid);
  const proto = Object.getPrototypeOf(localStorage);
  const original = proto.setItem;
  proto.setItem = () => {
    throw new Error("QuotaExceededError");
  };
  try {
    act(() =>
      window.dispatchEvent(
        new StorageEvent("storage", { key: STORAGE_KEY, newValue: invalid }),
      ),
    );
    await user.click(
      screen.getByRole("button", { name: "Modifier le stockage isolé" }),
    );
    assert.equal(localStorage.getItem(STORAGE_KEY), invalid);
    assert.match(
      screen.getByRole("alert").textContent ?? "",
      /données d’origine restent intactes/,
    );
  } finally {
    proto.setItem = original;
  }
});

test("V2 : menu mobile, notifications, compte et recherche globale utilisables au clavier", async () => {
  const user = userEvent.setup();
  const destinations: string[] = [];
  const router: AppRouterInstance = {
    back() {},
    forward() {},
    refresh() {},
    bfcacheId: "isolated-test",
    push(href) {
      destinations.push(href);
    },
    replace() {},
    prefetch() {},
  };
  renderApp(
    <AppRouterContext.Provider value={router}>
      <PathnameContext.Provider value="/app">
        <AppShell role="recruteur">
          <h1>Contenu de test</h1>
        </AppShell>
      </PathnameContext.Provider>
    </AppRouterContext.Provider>,
  );
  const opener = screen.getByRole("button", { name: "Ouvrir le menu" });
  assert.equal(screen.queryByText("Le bon talent."), null);
  assert.equal(
    screen.queryByRole("button", { name: /Découvrir le prototype/ }),
    null,
  );
  assert.equal(screen.getAllByText("Espace Conseiller").length, 2);
  await user.click(opener);
  assert.ok(screen.getByRole("dialog", { name: "Menu de navigation" }));
  assert.equal(
    screen
      .getByText("Contenu de test")
      .closest(".workspace-main")
      ?.getAttribute("inert"),
    "",
  );
  assert.equal(document.body.style.overflow, "hidden");
  const last = screen.getByRole("button", { name: "Aide & démonstration" });
  last.focus();
  await user.tab();
  assert.equal(
    document.activeElement,
    within(screen.getByRole("dialog")).getByRole("link", {
      name: "SIRH Intelligent, accueil",
    }),
  );
  await user.keyboard("{Escape}");
  assert.equal(screen.queryByRole("dialog"), null);
  assert.equal(document.activeElement, opener);
  const activity = screen.getByRole("button", {
    name: "Voir l’activité récente",
  });
  await user.click(activity);
  assert.ok(screen.getByRole("heading", { name: "Activité récente" }));
  await user.keyboard("{Escape}");
  assert.equal(document.activeElement, activity);
  await user.click(
    screen.getByRole("button", { name: "Menu de la session Conseiller" }),
  );
  assert.equal(
    screen
      .getByRole("link", { name: "Paramètres de session" })
      .getAttribute("href"),
    "/app/parametres",
  );
  await user.keyboard("{Escape}");
  await user.type(screen.getByLabelText("Recherche globale"), "Docker{Enter}");
  assert.deepEqual(destinations, ["/app/recherche?q=Docker"]);
});

test("Administration : ajout utilisateur, changement de rôle et désactivation", async () => {
  const user = userEvent.setup();
  const app = renderApp(<UsersPage />);
  await user.click(
    screen.getByRole("button", { name: "Ajouter un utilisateur" }),
  );
  await user.type(screen.getByLabelText("Nom complet *"), "Utilisateur QA");
  await user.type(screen.getByLabelText("Adresse e-mail *"), "qa@example.com");
  await user.selectOptions(screen.getByLabelText("Rôle"), "conseiller");
  await user.click(screen.getByLabelText("Compte actif (simulation)"));
  await user.click(
    screen.getByRole("button", { name: "Enregistrer l’utilisateur" }),
  );
  assert.equal(
    stored().users.find((u) => u.email === "qa@example.com")?.active,
    false,
  );
  app.navigate(<RolesPage />);
  await user.selectOptions(
    screen.getByLabelText("Rôle de Utilisateur QA"),
    "recruteur",
  );
  assert.equal(
    stored().users.find((u) => u.email === "qa@example.com")?.role,
    "recruteur",
  );
});

test("Administration : collecte, déduplication, nouvelle tentative et normalisation", async () => {
  const user = userEvent.setup();
  const app = renderApp(<SourcesPage />);
  await user.click(
    screen.getAllByRole("button", { name: "Simuler une collecte" })[0],
  );
  await waitFor(
    () =>
      assert.equal(
        stored().candidates.length,
        createSeed().candidates.length + 1,
      ),
    {
      timeout: 2500,
    },
  );
  await user.click(
    screen.getAllByRole("button", { name: "Simuler une collecte" })[0],
  );
  await waitFor(() => assert.equal(stored().collections.length, 10), {
    timeout: 2500,
  });
  assert.equal(stored().candidates.length, createSeed().candidates.length + 1);
  app.navigate(<CollectionsPage />);
  await user.selectOptions(
    screen.getByLabelText("Statut de traitement"),
    "Erreur",
  );
  await user.click(screen.getAllByRole("button", { name: "Réessayer" })[0]);
  await user.selectOptions(
    screen.getByLabelText("Statut de traitement"),
    "Brut",
  );
  await user.click(screen.getAllByRole("button", { name: "Normaliser" })[0]);
  assert.equal(stored().candidates.length, createSeed().candidates.length + 2);
});
