import "./setup-dom";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { afterEach, test } from "node:test";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { ApiTalentPage, ApiTalentsPage, displaySkills, professionalTitle, toDisplayCandidate } from "../src/features/talents-api";
import type { CandidateEvent, CandidateEventType, CandidateProfile } from "../src/services/candidates-api";

const originalFetch = globalThis.fetch;
afterEach(() => { cleanup(); globalThis.fetch = originalFetch; });

test("le titre professionnel provient du parcours, sinon reste neutre", () => {
  const base: CandidateProfile = { id: 1, name: null, email: null, phone: null, city: null,
    identitySources: [], skills: [], events: [] };
  assert.equal(professionalTitle(base), null);
  assert.equal(professionalTitle({ ...base, events: [{ type: "EXPERIENCE", title: "Développeuse Java",
    organization: null, startDate: null, endDate: null, description: null, evidence: "preuve", sourcePage: 1, sourceBlock: 1 }] }), "Développeuse Java");
  assert.equal(toDisplayCandidate(base).title, "");
  assert.equal(toDisplayCandidate({ ...base, events: [{ type: "INTERNSHIP", title: "Stage développement",
    organization: null, startDate: null, endDate: null, description: null, evidence: "preuve", sourcePage: 1, sourceBlock: 1 }] }).title, "Stage développement");
});

test("base API : métier, ville et badges de compétences sans doublon", async () => {
  const profile: CandidateProfile = { id: 21, name: "Profil fictif", city: "Fès", email: null, phone: null,
    identitySources: [], skills: ["FastAPI", " fastapi ", "Spring Boot"].map((name) => ({ name, evidence: name, sourcePage: 1, sourceBlock: 2 })),
    events: [{ type: "EXPERIENCE", title: "Développeuse Backend", organization: null, startDate: null,
      endDate: null, description: null, evidence: "Développeuse Backend", sourcePage: 1, sourceBlock: 3 }] };
  assert.deepEqual(displaySkills(profile), ["FastAPI", "Spring Boot"]);
  globalThis.fetch = (async (url: string) => String(url).startsWith("/api/candidates?")
    ? Response.json({ content: [{ id: 21, name: profile.name, city: profile.city, eventCount: 1 }], page: 0, size: 20, totalElements: 1, totalPages: 1 })
    : Response.json(profile)) as typeof fetch;
  render(<ApiTalentsPage />);
  const card = await screen.findByRole("article");
  await waitFor(() => assert.match(card.textContent || "", /Développeuse Backend/));
  assert.match(card.textContent || "", /Fès/);
  assert.equal(within(card).getAllByText("FastAPI").length, 1);
  assert.match(card.textContent || "", /1 emploi documenté/);
});

test("base API : filtre rapide accentué, ville et pagination conservée", async () => {
  const profiles = [
    { id: 31, name: "Inès", city: "Fès", title: "Développeuse React", skill: "React" },
    { id: 32, name: "Nora", city: "Rabat", title: "Développeuse Java", skill: "Java" },
  ];
  globalThis.fetch = (async (url: string) => String(url).startsWith("/api/candidates?")
    ? Response.json({ content: profiles.map(({ id, name, city }) => ({ id, name, city, eventCount: 1 })), page: 0, size: 20, totalElements: 24, totalPages: 2 })
    : Response.json((() => { const match = profiles.find(({ id }) => String(url).endsWith(`/${id}`))!;
      return { id: match.id, name: match.name, city: match.city, email: null, phone: null, identitySources: [],
        skills: [{ name: match.skill, evidence: match.skill, sourcePage: 1, sourceBlock: 1 }],
        events: [{ type: "EXPERIENCE", title: match.title, organization: null, startDate: null, endDate: null,
          description: null, evidence: match.title, sourcePage: 1, sourceBlock: 2 }] }; })())) as typeof fetch;
  render(<ApiTalentsPage />);
  await waitFor(() => assert.match(screen.getAllByRole("article")[0].textContent || "", /Développeuse React/));
  assert.match(screen.getByText("24").textContent || "", /24/);
  fireEvent.change(screen.getByRole("textbox", { name: "Filtrer les talents sur cette page" }), { target: { value: "INES" } });
  assert.equal(screen.getAllByRole("article").length, 1);
  assert.match(screen.getByRole("article").textContent || "", /Inès/);
  fireEvent.change(screen.getByRole("textbox", { name: "Filtrer les talents sur cette page" }), { target: { value: "" } });
  fireEvent.change(screen.getByRole("combobox", { name: "Filtrer par ville sur cette page" }), { target: { value: "Rabat" } });
  assert.equal(screen.getAllByRole("article").length, 1);
  assert.match(screen.getByRole("article").textContent || "", /Nora/);
  assert.ok(screen.getByRole("button", { name: "Suivant" }));
});

test("fiche API Salma : courbe ondulée et détails des 13 événements", async () => {
  const saved = JSON.parse(readFileSync("ai-service/tests/extract_pdf_salma_hybrid_real.json", "utf8")).response;
  const categories: [string, CandidateEventType][] = [
    ["education", "EDUCATION"], ["internships", "INTERNSHIP"], ["experience", "EXPERIENCE"],
    ["projects", "PROJECT"], ["certifications", "CERTIFICATION"],
  ];
  const events: CandidateEvent[] = categories.flatMap(([key, type]) =>
    saved.extraction[key].map((entry: Record<string, string | null>, index: number) => ({
      type, title: entry.title!, organization: entry.organization, startDate: entry.start_date,
      endDate: entry.end_date, description: entry.description,
      evidence: saved.event_sources[key][index].evidence,
      sourcePage: saved.event_sources[key][index].page, sourceBlock: saved.event_sources[key][index].block,
    })));
  const profile: CandidateProfile = { id: 17, name: "Salma El Fassi", email: null, phone: null, city: "Rabat",
    identitySources: [], skills: saved.extraction.skills.map((name: string) => ({ name, evidence: name, sourcePage: 1, sourceBlock: 1 })), events };
  globalThis.fetch = (async (url: string) => {
    assert.equal(url, "/api/candidates/17");
    return Response.json(profile);
  }) as typeof fetch;
  render(<ApiTalentPage id="17" role="recruteur" />);
  const route = await screen.findByTestId("career-route");
  assert.ok(route.querySelector("svg.career-rail path"));
  assert.equal(route.querySelectorAll("ol.career-events > li").length, 13);
  const legend = screen.getByLabelText("Résumé du parcours");
  for (const count of ["Formation · 4", "Stage · 3", "Expérience professionnelle · 2", "Projet · 2", "Certification · 2"])
    assert.ok(legend.textContent?.includes(count));
  const target = events.find((event) => event.title.includes("Développeuse Full Stack"))!;
  fireEvent.click(within(route).getByRole("button", { name: `Étape ${Array.from(route.querySelectorAll("ol.career-events > li")).findIndex((li) => li.textContent?.includes(target.title)) + 1} : ${target.title}` }));
  const detail = screen.getByRole("region", { name: "Détails de l’étape sélectionnée" });
  await waitFor(() => assert.ok(detail.textContent?.includes(target.title)));
  assert.ok(detail.textContent?.includes(target.organization!));
  assert.ok(detail.textContent?.includes(target.description || "Description non renseignée"));
  assert.ok(detail.textContent?.includes(`page ${target.sourcePage} · bloc ${target.sourceBlock}`));
  assert.ok(detail.textContent?.includes(target.evidence));
  assert.ok(document.querySelector(".candidate-detail-page .career-rail path"));
  fireEvent.click(screen.getByRole("tab", { name: "Vue d’ensemble" }));
  assert.ok(screen.getByText("Expériences et stages"));
  assert.ok(screen.queryByText("Expérience non extraite") === null);
  assert.ok(screen.queryByText("À propos") === null);
  fireEvent.click(screen.getByRole("tab", { name: "Parcours", exact: true }));
  const compactRoute = screen.getByRole("region", { name: "Parcours du candidat" });
  assert.equal(compactRoute.querySelectorAll(".candidate-step").length, 13);
  assert.ok(compactRoute.textContent?.includes(`page ${target.sourcePage} · bloc ${target.sourceBlock}`));
});
