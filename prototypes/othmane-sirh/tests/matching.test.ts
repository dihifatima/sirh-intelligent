import { test } from "node:test";
import assert from "node:assert/strict";
import { createSeed } from "../src/lib/seed";
import {
  defaultQuery,
  emptyFilters,
  jobCriteria,
  parseQuery,
  scoreCandidate,
  searchCandidates,
} from "../src/services/matching";
import { isDemoState, restoreState } from "../src/services/storage";
import { simulateCollection } from "../src/services/mock";
import { validatePDF } from "../src/services/cv-storage";

test("La requête du cahier des charges identifie les critères attendus", () => {
  const c = parseQuery(defaultQuery);
  assert.deepEqual(c.skills, ["React", "TypeScript"]);
  assert.equal(c.city, "Marrakech");
  assert.equal(c.minYears, 3);
  assert.equal(c.profession, "frontend");
});
test("Les nombres écrits en lettres et les variantes sans accents sont reconnus", () => {
  const c = parseQuery(
    "React.js TypeScript, au moins trois ans d'experience a Marrakech, disponible immédiatement",
  );
  assert.deepEqual(c.skills, ["React", "TypeScript"]);
  assert.equal(c.minYears, 3);
  assert.equal(c.availability, "Immédiate");
});
test("JavaScript ne déclenche pas Java et PostgreSQL ne déclenche pas SQL", () => {
  assert.deepEqual(parseQuery("JavaScript PostgreSQL").skills, [
    "JavaScript",
    "PostgreSQL",
  ]);
});
test("Le score 60/20/10/10 est déterministe et additionne exactement ses explications", () => {
  const data = createSeed();
  const criteria = parseQuery(defaultQuery);
  const result = searchCandidates(data.candidates, criteria);
  assert.equal(result[0].candidate.id, "talent-1");
  assert.equal(result[0].score, 100);
  assert.deepEqual(result, searchCandidates(data.candidates, criteria));
  for (const match of result) {
    assert.equal(
      match.score,
      match.breakdown.reduce((sum, p) => sum + p.points, 0),
    );
    assert.ok(match.score >= 0 && match.score <= 100);
  }
  assert.ok(result.every((m, i) => !i || result[i - 1].score >= m.score));
});
test("Les écarts de compétences, expérience et ville sont explicites", () => {
  const data = createSeed();
  const result = scoreCandidate(data.candidates[3], parseQuery(defaultQuery));
  assert.deepEqual(result.matched, ["React"]);
  assert.deepEqual(result.missing, ["TypeScript"]);
  assert.equal(result.score, 63);
  assert.equal(
    scoreCandidate(data.candidates[1], parseQuery(defaultQuery)).breakdown[2]
      .points,
    0,
  );
});
test("Tous les filtres avancés sont appliqués aux résultats", () => {
  const data = createSeed();
  const result = searchCandidates(data.candidates, parseQuery(defaultQuery), {
    city: "Marrakech",
    minYears: 3,
    skill: "TypeScript",
    availability: "Immédiate",
  });
  assert.deepEqual(
    result.map((m) => m.candidate.id),
    ["talent-1"],
  );
  assert.equal(
    searchCandidates(data.candidates, parseQuery(defaultQuery), {
      ...emptyFilters,
      minYears: 40,
    }).length,
    0,
  );
});
test("Une recherche inconnue donne un état vide et le nom exact retrouve le profil", () => {
  const data = createSeed();
  assert.equal(
    searchCandidates(data.candidates, parseQuery("astronaute quantique"))
      .length,
    0,
  );
  assert.deepEqual(
    searchCandidates(data.candidates, parseQuery("Salma Boussoufa")).map(
      (m) => m.candidate.id,
    ),
    ["talent-1"],
  );
});
test("Le matching d’une offre utilise les compétences éditées", () => {
  const data = createSeed();
  const profile = data.candidates[0];
  assert.equal(scoreCandidate(profile, jobCriteria(data.jobs[0])).score, 100);
  assert.equal(
    scoreCandidate(
      profile,
      jobCriteria({ ...data.jobs[0], skills: ["Python", "SQL"] }),
    ).score,
    40,
  );
});
test("Les données locales valides sont restaurées sans perdre les changements", () => {
  const data = createSeed();
  data.settings.organization = "Organisation modifiée";
  const result = restoreState(JSON.stringify(data));
  assert.equal(result.error, null);
  assert.equal(result.data.settings.organization, "Organisation modifiée");
  assert.ok(isDemoState(result.data));
});
test("Un stockage corrompu ou partiellement incompatible est réparé", () => {
  for (const raw of [
    "{oops",
    "{}",
    JSON.stringify({
      ...createSeed(),
      candidates: [{ id: "talent-1", skills: null }],
    }),
    JSON.stringify({ ...createSeed(), jobs: [{ id: 42 }] }),
  ]) {
    const result = restoreState(raw);
    assert.ok(result.error);
    assert.equal(result.data.candidates.length, createSeed().candidates.length);
  }
  assert.equal(restoreState(null).error, null);
});
test("La collecte conserve sa provenance et ne réimporte pas un doublon", () => {
  const data = createSeed();
  const first = simulateCollection(data.sources[0], data.candidates);
  assert.equal(first.candidates.length, 1);
  assert.equal(first.candidates[0].source, "Collecte démo");
  assert.ok(first.candidates[0].sourceUrl?.startsWith(data.sources[0].url));
  const second = simulateCollection(data.sources[0], [
    ...data.candidates,
    ...first.candidates,
  ]);
  assert.equal(second.candidates.length, 0);
  assert.equal(second.records[0].status, "Doublon potentiel");
});
test("Le dépôt refuse les faux PDF et les fichiers de plus de 5 Mo", async () => {
  assert.equal(
    await validatePDF(
      new File(["%PDF-1.4\nexemple"], "cv.pdf", { type: "application/pdf" }),
    ),
    null,
  );
  assert.ok(
    await validatePDF(new File(["texte"], "cv.txt", { type: "text/plain" })),
  );
  assert.ok(
    await validatePDF(
      new File(["pas un pdf"], "cv.pdf", { type: "application/pdf" }),
    ),
  );
  assert.ok(
    await validatePDF(
      new File(["%PDF-", new Uint8Array(5 * 1024 * 1024)], "cv.pdf", {
        type: "application/pdf",
      }),
    ),
  );
});
