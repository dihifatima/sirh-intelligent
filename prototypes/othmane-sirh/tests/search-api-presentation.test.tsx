import "./setup-dom";
import assert from "node:assert/strict";
import { afterEach, test } from "node:test";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { ApiSearchPage, technologyEvidence } from "../src/features/search-api";
import type { CandidateMatchResult } from "../src/services/candidates-match-api";

const originalFetch = globalThis.fetch;
afterEach(() => { cleanup(); globalThis.fetch = originalFetch; });
const result = (id: number, score: number, matched: string[], explanations: string[], technical = true): CandidateMatchResult => ({
  id, name: `Profil ${id}`, city: "Fès", score, matchingSkills: matched, missingPreferredSkills: [], documentedExperienceMonths: 0,
  subScores: technical ? { technologies: matched.length / 2, projects: .5, experience: .5, semantic: .8 }
    : { semantic: .71 },
  appliedWeights: technical ? { technologies: .5, projects: .25, experience: .15, semantic: .1 } : { semantic: 1 },
  explanations,
});

test("technologies attestées et absentes : badges distincts sans doublon", () => {
  const item = result(1, .469, ["spring boot"], [
    "spring boot : API (page 2, bloc 4).", "react : aucune preuve attestée ; 0 point.",
    "spring boot : API (page 2, bloc 4).",
  ]);
  assert.deepEqual(technologyEvidence(item), [
    { name: "spring boot", attested: true }, { name: "react", attested: false },
  ]);
});

test("cartes techniques : deux technologies, partielle, zéro, preuves et titre réel", async () => {
  const items = [
    result(1, .938, ["spring boot", "react"], ["spring boot : API (page 1, bloc 2).", "react : UI (page 2, bloc 3)."]),
    result(2, .469, ["spring boot"], ["spring boot : API (page 1, bloc 2).", "react : aucune preuve attestée ; 0 point."]),
    result(3, 0, [], ["spring boot : aucune preuve attestée ; 0 point.", "react : aucune preuve attestée ; 0 point."]),
  ];
  globalThis.fetch = (async (url: string) => String(url) === "/api/candidates/match"
    ? Response.json({ content: items, page: 0, size: 20, totalElements: 3, totalPages: 1 })
    : Response.json({ id: Number(String(url).split("/").at(-1)), events: [{ type: "EXPERIENCE", title: "Développeuse Full Stack" }] })) as typeof fetch;
  render(<ApiSearchPage />);
  fireEvent.change(screen.getByLabelText("Décrivez votre candidat idéal"), { target: { value: "Spring Boot et React" } });
  fireEvent.submit(screen.getByLabelText("Décrivez votre candidat idéal").closest("form")!);
  const cards = await screen.findAllByRole("article");
  assert.equal(cards.length, 3);
  await waitFor(() => assert.match(cards[0].textContent || "", /Développeuse Full Stack/));
  assert.match(cards[0].textContent || "", /93,8 %/);
  assert.ok(cards[0].querySelector(".api-match-head .avatar"));
  assert.equal(cards[0].querySelector(".api-match-head")?.children.length, 3);
  assert.ok(cards[0].querySelector(".api-match-content"));
  assert.equal(within(cards[0]).getByRole("img", { name: "Score de correspondance : 93,8 %" }).className, "api-match-score");
  assert.equal(cards[0].querySelectorAll(".api-match-bars .api-match-bar").length, 4);
  assert.match(cards[1].textContent || "", /46,9 %/);
  assert.match(cards[2].textContent || "", /0 %/);
  assert.equal(within(cards[1]).getAllByText(/react · sans preuve dans le CV/i).length, 1);
  assert.equal(within(cards[0]).getAllByRole("progressbar").length, 4);
  const footer = cards[0].querySelector(".api-match-footer");
  assert.ok(footer);
  assert.ok(footer.querySelector("details"));
  assert.equal(footer.querySelector('a[href="/app/talents/1"]')?.textContent, "Voir le profil");
  assert.doesNotMatch(cards[0].textContent || "", /0\.938|cosinus/i);
  fireEvent.click(within(cards[0]).getByText("Voir les preuves et explications"));
  assert.match(cards[0].textContent || "", /page 1, bloc 2/);
});

test("recherche générale et données incomplètes : seules les pondérations reçues sont affichées", async () => {
  globalThis.fetch = (async (url: string) => String(url) === "/api/candidates/match"
    ? Response.json({ content: [result(4, .711, [], ["Similarité cosinus brute : 0.42"], false)], page: 0, size: 20, totalElements: 1, totalPages: 1 })
    : Response.json({}, { status: 503 })) as typeof fetch;
  render(<ApiSearchPage />);
  fireEvent.change(screen.getByLabelText("Décrivez votre candidat idéal"), { target: { value: "Architecte logiciel" } });
  fireEvent.submit(screen.getByLabelText("Décrivez votre candidat idéal").closest("form")!);
  const card = (await screen.findAllByRole("article"))[0];
  assert.match(card.textContent || "", /71,1 %/);
  assert.match(card.textContent || "", /Intitulé professionnel non renseigné/);
  assert.equal(within(card).getAllByRole("progressbar").length, 1);
  assert.doesNotMatch(card.textContent || "", /Technologies attestées/);
});

test("états chargement, erreur et résultat vide", async () => {
  let resolve!: (value: Response) => void;
  globalThis.fetch = (async () => new Promise<Response>((done) => { resolve = done; })) as typeof fetch;
  render(<ApiSearchPage />);
  fireEvent.change(screen.getByLabelText("Décrivez votre candidat idéal"), { target: { value: "React" } });
  fireEvent.submit(screen.getByLabelText("Décrivez votre candidat idéal").closest("form")!);
  assert.ok(screen.getByText("Recherche des candidats…"));
  resolve(Response.json({ content: [], page: 0, size: 20, totalElements: 0, totalPages: 0 }));
  await screen.findByText("Aucun profil pour cette recherche");
  globalThis.fetch = (async () => Response.json({ error: "Service indisponible" }, { status: 503 })) as typeof fetch;
  fireEvent.submit(screen.getByLabelText("Décrivez votre candidat idéal").closest("form")!);
  await waitFor(() => assert.match(screen.getByRole("alert").textContent || "", /Service indisponible/));
});
