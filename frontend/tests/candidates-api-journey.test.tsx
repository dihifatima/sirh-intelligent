import "./setup-dom";
import assert from "node:assert/strict";
import { afterEach, test } from "node:test";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import {
  ApiTalentPage,
  ApiTalentsPage,
  displaySkills,
  professionalTitle,
  toDisplayCandidate,
} from "../src/features/talents-api";
import type { CandidateEvent, CandidateProfile } from "../src/services/candidates-api";
import type { ExtractionV2 } from "../src/services/extraction-v2-types";

const originalFetch = globalThis.fetch;
afterEach(() => {
  cleanup();
  globalThis.fetch = originalFetch;
});

const sampleV2Analysis: ExtractionV2 = {
  schema_version: "cv_v2.1",
  model: "deepseek/deepseek-v4.1-flash-1214",
  prompt_version: "2026-12-25.v1",
  draft: {
    name: { text: "Profil fictif", block_id: 1 },
    email: { text: "profil@example.com", block_id: 2 },
    phone: null,
    residence_city: { text: "Marrakech", block_id: 3 },
    residence_country: { text: "Maroc", block_id: 3 },
    declared_titles: [{ text: "Ingénieure Full Stack", block_id: 4 }],
    identity_block_ids: [1, 2, 3, 4],
    sections: [
      {
        kind: "project",
        block_ids: [12],
        experience: null,
        project: {
          name: { text: "Plateforme de réservation", block_id: 12 },
          project_type_raw: { text: "Projet académique", block_id: 12 },
          start_raw: null,
          end_raw: null,
          technologies: [{ text: "Next.js", block_id: 12 }],
          activities: [{ text: "Développement d'une plateforme de réservation avec Next.js.", block_id: 12 }],
        },
        declared_skills: [],
        languages: [],
        education_entries: [],
        certifications: [],
      },
    ],
  },
  normalized: {
    normalization_version: "1",
    rules_version: "1",
    residence: {
      city_key: "marrakech",
      city_display: "Marrakech",
      country_key: "maroc",
      country_display: "Maroc",
      city_ref: { json_pointer: "/residence_city", block_id: 3 },
      country_ref: { json_pointer: "/residence_country", block_id: 3 },
    },
    experiences: [],
    projects: [
      {
        id: "proj_s0",
        section_index: 0,
        name_ref: { json_pointer: "/sections/0/project/name", block_id: 12 },
        category: "academic",
        project_type_ref: null,
        date_range: {
          start: { raw_ref: null, precision: "unknown", value: null },
          end: { raw_ref: null, state: "unknown", precision: "unknown", value: null },
          status: "undated",
          issues: [],
        },
        block_ids: [12],
      },
    ],
    skills: [
      {
        canonical_key: "nextjs",
        display_name: "Next.js",
        known_alias: true,
        contexts: ["project"],
        occurrences: [
          {
            canonical_key: "nextjs",
            display_name: "Next.js",
            known_alias: true,
            context: "project",
            activity_id: "proj_s0",
            claim_flag: "none",
            evidence_ref: { json_pointer: "/sections/0/project/technologies/0", block_id: 12 },
          },
        ],
        needs_review: false,
      },
    ],
    languages: [
      {
        code: "fr",
        display_name: "Français",
        cefr_levels: ["C1"],
        descriptive_levels: [],
        has_conflict: false,
        occurrences: [],
      },
    ],
    education: [],
    certifications: [],
    issues: [],
  },
};

test("le titre professionnel provient du parcours ou de extraction_v2, sinon reste neutre", () => {
  const base: CandidateProfile = {
    id: 1,
    name: null,
    email: null,
    phone: null,
    city: null,
    identitySources: [],
    skills: [],
    events: [],
  };
  assert.equal(professionalTitle(base), null);
  assert.equal(professionalTitle({ ...base, analysis: sampleV2Analysis }), "Ingénieure Full Stack");
  assert.equal(
    professionalTitle({
      ...base,
      events: [
        {
          type: "EXPERIENCE",
          title: "Développeuse Java",
          organization: null,
          startDate: null,
          endDate: null,
          description: null,
          evidence: "preuve",
          sourcePage: 1,
          sourceBlock: 1,
        },
      ],
    }),
    "Développeuse Java",
  );
  assert.equal(toDisplayCandidate(base).title, "");
});

test("profil V2 : la fiche affiche résidence approuvée, projets, compétences canoniques et langues", async () => {
  const profile: CandidateProfile = {
    id: 22,
    name: "Profil fictif",
    email: null,
    phone: null,
    city: "Marrakech",
    identitySources: [],
    skills: [],
    events: [],
    analysis: sampleV2Analysis,
  };
  globalThis.fetch = (async () => Response.json(profile)) as typeof fetch;
  render(<ApiTalentPage id="22" role="recruteur" />);
  await screen.findByText(/plateforme de réservation/);
  assert.ok(screen.getByText(/Marrakech, Maroc/));
  assert.ok(screen.getByText("Ingénieure Full Stack"));
  assert.ok(screen.getByText("Projet académique"));
  assert.ok(screen.getByText("Français"));
  assert.ok(screen.getByText("C1"));
  assert.equal(screen.queryByTestId("career-route"), null);
});

test("base API : métier, ville et badges de compétences sans doublon", async () => {
  const profile: CandidateProfile = {
    id: 21,
    name: "Profil fictif",
    city: "Fès",
    email: null,
    phone: null,
    identitySources: [],
    skills: ["FastAPI", " fastapi ", "Spring Boot"].map((name) => ({
      name,
      evidence: name,
      sourcePage: 1,
      sourceBlock: 2,
    })),
    events: [
      {
        type: "EXPERIENCE",
        title: "Développeuse Backend",
        organization: null,
        startDate: null,
        endDate: null,
        description: null,
        evidence: "Développeuse Backend",
        sourcePage: 1,
        sourceBlock: 3,
      },
    ],
  };
  assert.deepEqual(displaySkills(profile), ["FastAPI", "Spring Boot"]);
  globalThis.fetch = (async (url: string) =>
    String(url).startsWith("/api/candidates?")
      ? Response.json({
          content: [{ id: 21, name: profile.name, city: profile.city, eventCount: 1 }],
          page: 0,
          size: 20,
          totalElements: 1,
          totalPages: 1,
        })
      : Response.json(profile)) as typeof fetch;
  render(<ApiTalentsPage />);
  const card = await screen.findByRole("article");
  await waitFor(() => assert.match(card.textContent || "", /Développeuse Backend/));
  assert.match(card.textContent || "", /Fès/);
  assert.equal(within(card).getAllByText("FastAPI").length, 1);
  assert.match(card.textContent || "", /1 exp\. · 0 projet/);
});

test("base API : filtre rapide accentué, ville et pagination conservée", async () => {
  const profiles = [
    { id: 31, name: "Inès", city: "Fès", title: "Développeuse React", skill: "React" },
    { id: 32, name: "Nora", city: "Rabat", title: "Développeuse Java", skill: "Java" },
  ];
  globalThis.fetch = (async (url: string) =>
    String(url).startsWith("/api/candidates?")
      ? Response.json({
          content: profiles.map(({ id, name, city }) => ({ id, name, city, eventCount: 1 })),
          page: 0,
          size: 20,
          totalElements: 24,
          totalPages: 2,
        })
      : Response.json(
          (() => {
            const match = profiles.find(({ id }) => String(url).endsWith(`/${id}`))!;
            return {
              id: match.id,
              name: match.name,
              city: match.city,
              email: null,
              phone: null,
              identitySources: [],
              skills: [{ name: match.skill, evidence: match.skill, sourcePage: 1, sourceBlock: 1 }],
              events: [
                {
                  type: "EXPERIENCE",
                  title: match.title,
                  organization: null,
                  startDate: null,
                  endDate: null,
                  description: null,
                  evidence: match.title,
                  sourcePage: 1,
                  sourceBlock: 2,
                },
              ],
            };
          })(),
        )) as typeof fetch;
  render(<ApiTalentsPage />);
  await waitFor(() =>
    assert.match(screen.getAllByRole("article")[0].textContent || "", /Développeuse React/),
  );
  assert.match(screen.getByText("24").textContent || "", /24/);
  fireEvent.change(screen.getByRole("textbox", { name: "Filtrer les talents sur cette page" }), {
    target: { value: "INES" },
  });
  assert.equal(screen.getAllByRole("article").length, 1);
  assert.match(screen.getByRole("article").textContent || "", /Inès/);
  fireEvent.change(screen.getByRole("textbox", { name: "Filtrer les talents sur cette page" }), {
    target: { value: "" },
  });
  fireEvent.change(screen.getByRole("combobox", { name: "Filtrer par ville sur cette page" }), {
    target: { value: "Rabat" },
  });
  assert.equal(screen.getAllByRole("article").length, 1);
  assert.match(screen.getByRole("article").textContent || "", /Nora/);
  assert.ok(screen.getByRole("button", { name: "Suivant" }));
});

test("fiche API historique : le parcours daté conserve ses preuves", async () => {
  const events: CandidateEvent[] = [
    {
      type: "EDUCATION",
      title: "Formation informatique",
      organization: "École fictive",
      startDate: "2020-09",
      endDate: "2022-06",
      description: "Formation",
      evidence: "Formation informatique",
      sourcePage: 1,
      sourceBlock: 1,
    },
    {
      type: "EXPERIENCE",
      title: "Développeuse Full Stack",
      organization: "Entreprise fictive",
      startDate: "2022-07",
      endDate: "2024-08",
      description: "Développement d'applications",
      evidence: "Développeuse Full Stack",
      sourcePage: 2,
      sourceBlock: 3,
    },
  ];
  const profile: CandidateProfile = {
    id: 17,
    name: "Salma El Fassi",
    email: null,
    phone: null,
    city: "Rabat",
    identitySources: [],
    skills: [],
    events,
  };
  globalThis.fetch = (async (url: string) => {
    assert.equal(url, "/api/candidates/17");
    return Response.json(profile);
  }) as typeof fetch;
  render(<ApiTalentPage id="17" role="recruteur" />);
  const route = await screen.findByTestId("career-route");
  assert.ok(route.querySelector("svg.career-rail path"));
  assert.equal(route.querySelectorAll("ol.career-events > li").length, 2);
  const legend = screen.getByLabelText("Résumé du parcours");
  for (const count of ["Formation · 1", "Expérience professionnelle · 1"])
    assert.ok(legend.textContent?.includes(count));
  const target = events.find((event) => event.title.includes("Développeuse Full Stack"))!;
  fireEvent.click(
    within(route).getByRole("button", {
      name: `Étape ${
        Array.from(route.querySelectorAll("ol.career-events > li")).findIndex((li) =>
          li.textContent?.includes(target.title),
        ) + 1
      } : ${target.title}`,
    }),
  );
  const detail = screen.getByRole("region", { name: "Détails de l’étape sélectionnée" });
  await waitFor(() => assert.ok(detail.textContent?.includes(target.title)));
  assert.ok(detail.textContent?.includes(target.organization!));
  assert.ok(detail.textContent?.includes(target.description || "Description non renseignée"));
  assert.ok(detail.textContent?.includes(`page ${target.sourcePage} · bloc ${target.sourceBlock}`));
  assert.ok(detail.textContent?.includes(target.evidence));
});
