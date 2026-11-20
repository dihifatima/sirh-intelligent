import { demoImportDraft } from "./helpers/import-draft";
import { test } from "node:test";
import assert from "node:assert/strict";
import { createSeed } from "../src/lib/seed";
import {
  dateBounds,
  displayCareerDate,
  eventError,
  eventPeriod,
  newCareerEvent,
  orderCareerEvents,
  careerCurve,
} from "../src/services/career";
import {
  appendImportedCandidate,
  candidateFromImport,
  probableDuplicates,
} from "../src/services/cv-extraction";
import { isDemoState, restoreState } from "../src/services/storage";
import {
  parseQuery,
  scoreCandidate,
  searchCandidates,
} from "../src/services/matching";

test("Parcours : dates partielles, années bissextiles et périodes impossibles", () => {
  assert.deepEqual(dateBounds("2024"), [20240101, 20241231]);
  assert.deepEqual(dateBounds("2024-02"), [20240201, 20240229]);
  assert.deepEqual(dateBounds("2024-02-29"), [20240229, 20240229]);
  for (const value of [
    "",
    "2023-02-29",
    "2024-13",
    "2024-04-31",
    "mars 2024",
    "2024-1",
    "0000",
  ])
    assert.equal(dateBounds(value), null);
  assert.equal(displayCareerDate("2024"), "2024");
  assert.equal(displayCareerDate("2024-02"), "févr. 2024");
  const event = {
    ...newCareerEvent("employment"),
    title: "Poste",
    organization: "Entreprise",
    start: "2024",
    end: "2023",
  };
  assert.match(eventError(event)!, /date de fin/);
  assert.equal(eventError({ ...event, start: "2024", end: "2024-01" }), null);
  assert.equal(eventError({ ...event, end: "", ongoing: true }), null);
  assert.match(
    eventPeriod({ ...event, end: "", ongoing: true }),
    /2024 → En cours/,
  );
  assert.match(eventError({ ...event, ongoing: true })!, /en cours/);
});
test("Parcours : chronologie, chevauchements, même année et absence de début", () => {
  const event = (id: string, start: string, end = "") => ({
    ...newCareerEvent("project"),
    id,
    title: id,
    start,
    end,
  });
  const events = [
    event("later", "2024"),
    event("undated", "", "2021"),
    event("month", "2022-06"),
    event("year", "2022"),
    event("earliest", "2018", "2024"),
    event("same", "2022-06"),
  ];
  const snapshot = structuredClone(events);
  const ordered = orderCareerEvents(events);
  assert.deepEqual(
    ordered.dated.map((row) => row.event.id),
    ["earliest", "year", "month", "same", "later"],
  );
  assert.deepEqual(
    ordered.dated.map((row) => row.uncertain),
    [false, true, true, true, false],
  );
  assert.deepEqual(
    ordered.undated.map((row) => row.id),
    ["undated"],
  );
  assert.equal(eventPeriod(ordered.undated[0]), "Début non renseigné → 2021");
  assert.deepEqual(events, snapshot);
});
test("Parcours : courbe ouverte dynamique pour un à cent événements", () => {
  assert.equal(careerCurve(0), "");
  for (const count of [1, 3, 7, 15, 100]) {
    const path = careerCurve(count);
    assert.ok(path.startsWith("M "));
    assert.ok(path.includes(" C "));
    assert.ok((path.match(/ C /g) ?? []).length >= count);
    assert.equal(/[Zz]/.test(path), false);
    assert.equal(/NaN|Infinity/.test(path), false);
  }
});

test("Import : création additive, doublons explicites et scoring inchangé", () => {
  const seed = createSeed(),
    original = structuredClone(seed);
  const candidate = candidateFromImport(
    demoImportDraft(),
    "import-test",
    "fictif.pdf",
    "demonstration",
  );
  const next = appendImportedCandidate(seed, candidate);
  assert.deepEqual(seed, original);
  assert.deepEqual(next.candidates.slice(0, -1), seed.candidates);
  assert.equal(next.candidates.length, seed.candidates.length + 1);
  assert.equal(candidate.source, "CV importé par le Conseiller");
  const query = parseQuery("React TypeScript 3 ans Marrakech");
  assert.ok(
    searchCandidates(
      next.candidates,
      parseQuery("React TypeScript 3 ans Marrakech"),
    ).some((m) => m.candidate.id === candidate.id),
  );
  const legacy = { ...candidate, careerEvents: undefined };
  assert.equal(
    scoreCandidate(candidate, query).score,
    scoreCandidate(legacy, query).score,
  );
  assert.throws(
    () => appendImportedCandidate(next, candidate),
    /déjà été créé/,
  );
  const other = { ...candidate, id: "import-distinct" };
  assert.throws(() => appendImportedCandidate(next, other), /doublon probable/);
  const confirmed = appendImportedCandidate(next, other, [candidate.id]);
  assert.equal(confirmed.candidates.length, next.candidates.length + 1);
  assert.deepEqual(
    confirmed.candidates[confirmed.candidates.length - 2],
    candidate,
  );
  assert.equal(
    probableDuplicates(next.candidates, { name: "", email: "", contact: "" })
      .length,
    0,
  );
});
test("Import : restauration V1 additive, parcours et précision conservés", () => {
  const seed = createSeed(),
    original = structuredClone(seed.candidates);
  assert.equal(restoreState(JSON.stringify(seed)).error, null);
  const candidate = candidateFromImport(
    demoImportDraft(),
    "restore-import",
    "test.pdf",
    "manual",
  );
  const next = appendImportedCandidate(seed, candidate);
  const restored = restoreState(JSON.stringify(next));
  assert.equal(restored.error, null);
  assert.deepEqual(restored.data.candidates.slice(0, -1), original);
  assert.deepEqual(restored.data.candidates.at(-1), candidate);
  assert.equal(
    isDemoState({
      ...next,
      candidates: [
        ...original,
        { ...candidate, careerEvents: [{ bad: "shape" }] },
      ],
    }),
    false,
  );
  assert.equal(
    isDemoState({
      ...next,
      candidates: [
        ...original,
        {
          ...candidate,
          careerEvents: [
            candidate.careerEvents![0],
            candidate.careerEvents![0],
          ],
        },
      ],
    }),
    false,
  );
});
