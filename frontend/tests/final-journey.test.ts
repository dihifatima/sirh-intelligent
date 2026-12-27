import assert from "node:assert/strict";
import { test } from "node:test";
import { textPDF } from "./helpers/pdf-fixtures";
import { readPDFText } from "../src/services/pdf-text";
import { structureCV, readPeriod } from "../src/services/cv-structure";
import { withoutPeriod } from "../src/services/cv-dates";
import {
  compareCareerStarts,
  newCareerEvent,
  orderCareerEvents,
} from "../src/services/career";
import { careerLayout } from "../src/services/career-layout";

// Expected values independently annotated for the synthetic one-page replacement fixture.
export const expectedTen = [
  [
    "Baccalaureat sciences mathématiques",
    "education",
    "Lycée Ibn Tofail - Agadir",
    "2021-06",
    "",
  ],
  [
    "Licence en informatique",
    "education",
    "Université Cadi Ayyad - Marrakech",
    "2021-09",
    "2024-06",
  ],
  [
    "Stagiaire Data Analyst",
    "internship",
    "Maghreb Data Studio - Agadir",
    "2023-07",
    "2023-08",
  ],
  [
    "DataViz Ventes - Analyse commerciale",
    "project",
    "Université Cadi Ayyad",
    "2024-03",
    "2024-06",
  ],
  [
    "Scrum Fundamentals Certified",
    "certification",
    "SCRUMstudy",
    "2024-04",
    "",
  ],
  [
    "Cycle ingénieur informatique",
    "education",
    "EMSI - Marrakech",
    "2024-09",
    "2027-06",
  ],
  [
    "Développeuse Full Stack (temps partiel)",
    "employment",
    "NovaWorks Studio - Marrakech",
    "2024-09",
    "2025-06",
  ],
  [
    "MedTrack - Gestion de rendez-vous",
    "project",
    "EMSI Marrakech",
    "2025-02",
    "2025-06",
  ],
  [
    "AWS Certified Cloud Practitioner",
    "certification",
    "AWS Training",
    "2025-11",
    "",
  ],
  [
    "Stagiaire DevOps et automatisation",
    "internship",
    "Atlas Cloud Lab - Casablanca",
    "2026-06",
    "2026-08",
  ],
];
test("PDF synthétique : les dix événements annotés, sans parasites ni perte des mentions", async () => {
  const bytes = await textPDF([
    "Profil Fictif Référence",
    "FORMATION",
    "2021-06 | Baccalaureat sciences mathématiques | Lycée Ibn Tofail - Agadir",
    "Mention Très Bien",
    "2021-09 - 2024-06 | Licence en informatique | Université Cadi Ayyad - Marrakech",
    "STAGES",
    "2023-07 - 2023-08 | Stagiaire Data Analyst | Maghreb Data Studio - Agadir",
    "PROJETS",
    "2024-03 - 2024-06 | DataViz Ventes - Analyse commerciale | Université Cadi Ayyad",
    "CERTIFICATIONS",
    "2024-04 | Scrum Fundamentals Certified | SCRUMstudy",
    "FORMATION",
    "2024-09 - 2027-06 | Cycle ingénieur informatique | EMSI - Marrakech",
    "Option Développement et Systèmes d'Information",
    "EXPÉRIENCES PROFESSIONNELLES",
    "2024-09 - 2025-06 | Développeuse Full Stack (temps partiel) | NovaWorks Studio - Marrakech",
    "Développement Java et intégration continue.",
    "PROJETS",
    "2025-02 - 2025-06 | MedTrack - Gestion de rendez-vous | EMSI Marrakech",
    "CERTIFICATIONS",
    "2025-11 | AWS Certified Cloud Practitioner | AWS Training",
    "STAGES",
    "2026-06 - 2026-08 | Stagiaire DevOps et automatisation | Atlas Cloud Lab - Casablanca",
    "Automatisation et déploiements Kubernetes.",
  ], { lineHeight: 22 });
  const pdf = await readPDFText(bytes),
    result = structureCV(pdf);
  const actual = result.draft.events;
  assert.equal(actual.length, 10);
  for (const [i, expected] of expectedTen.entries()) {
    const e = actual[i];
    assert.deepEqual(
      [e.title, e.kind, e.organization, e.start, e.end],
      expected,
      `Étape ${i + 1}`,
    );
    assert.ok(e.evidence?.text.includes(e.title));
    assert.equal(e.evidence?.page, 1);
    assert.ok(e.evidence?.positions?.length);
    assert.equal(e.ongoing, false);
  }
  assert.match(actual[0].description, /Mention Très Bien/);
  assert.match(
    actual[5].description,
    /Option Développement et Systèmes d'Information/,
  );
  assert.match(actual[6].description, /intégration continue/);
  assert.match(actual[9].description, /déploiements Kubernetes/);
  assert.ok(actual[9].skills.includes("Kubernetes"));
  assert.deepEqual(
    orderCareerEvents(JSON.parse(JSON.stringify(actual))).dated.map(
      (r) => r.event.id,
    ),
    actual.map((e) => e.id),
  );
  // Changing identity does not change the event structure; no candidate-specific rule.
  const renamed = {
    ...pdf,
    lines: pdf.lines.map((l) => ({
      ...l,
      text: l.text.replace(/Profil Fictif Référence/g, "NOM FICTIF DIFFÉRENT"),
    })),
  };
  assert.deepEqual(
    structureCV(renamed).draft.events.map((e) => [e.title, e.start, e.end]),
    actual.map((e) => [e.title, e.start, e.end]),
  );
});

test("Métadonnées sans section dédiée, diplôme avec option et deux événements distincts de même organisme/année", () => {
  const texts = [
    "FORMATION",
    "2024",
    "Licence informatique",
    "Université Exemple",
    "Option Systèmes d'information",
    "Mention Très Bien",
    "2024",
    "Master informatique",
    "Université Exemple",
    "Mobilité : Rabat",
    "Disponibilité : septembre 2026",
    "Téléphone : 0600000000",
    "Adresse : 12 rue fictive",
    "Portfolio : https://example.com",
  ];
  const pdf = {
    pageCount: 1,
    warnings: [],
    lines: texts.map((text, i) => ({
      text,
      page: 1,
      x: 40,
      y: 800 - i * 20,
      fontSize: 11,
    })),
  };
  const { draft } = structureCV(pdf);
  assert.deepEqual(
    draft.events.map((e) => [e.title, e.start, e.organization]),
    [
      ["Licence informatique", "2024", "Université Exemple"],
      ["Master informatique", "2024", "Université Exemple"],
    ],
  );
  assert.match(draft.events[0].description, /Option.*\nMention/s);
  assert.equal(draft.events[1].description, "");
});

test("Dates prévues, parenthèses et dates ambiguës restent fidèles au document", () => {
  assert.equal(readPeriod("Septembre 2024 - Juin 2027 (prévu)").onlyDate, true);
  assert.equal(
    withoutPeriod("Développeuse (temps partiel)"),
    "Développeuse (temps partiel)",
  );
  const { draft } = structureCV({
    pageCount: 1,
    warnings: [],
    lines: [
      "EXPÉRIENCES",
      "Ingénieur logiciel | Entreprise Exemple",
      "2022 / 2023 / 2024",
    ].map((text, i) => ({ text, page: 1, x: 20, y: 700 - i * 20 })),
  });
  assert.equal(draft.events.length, 1);
  assert.equal(draft.events[0].start, "");
  assert.ok(
    draft.events[0].warnings?.some((w) => w.includes("Plusieurs dates")),
  );
});

test("Comparateur chronologique indépendant : mélange de précisions, stabilité, inconnues et périodes en cours", () => {
  const event = (id: string, start: string, end = "", ongoing = false) => ({
    ...newCareerEvent("project"),
    id,
    title: id,
    start,
    end,
    ongoing,
  });
  const events = [
    event("stage26", "2026-06", "2026-08"),
    event("unknown", ""),
    event("study24", "2024", "2027"),
    event("job25", "2025", "", true),
    event("study21", "2021", "2024"),
    event("stage23", "2023-07", "2023-08"),
    event("sameYear", "2024"),
    event("day", "2024-02-09"),
    event("month", "2024-02"),
    event("invalid", "2024-13"),
  ];
  const ordered = orderCareerEvents(events);
  assert.deepEqual(
    ordered.dated.map((r) => r.event.id),
    [
      "study21",
      "stage23",
      "study24",
      "sameYear",
      "month",
      "day",
      "job25",
      "stage26",
    ],
  );
  assert.deepEqual(
    ordered.undated.map((e) => e.id),
    ["unknown", "invalid"],
  );
  assert.ok(ordered.dated.find((r) => r.event.id === "sameYear")?.uncertain);
  assert.ok(ordered.dated.find((r) => r.event.id === "stage23")?.overlaps);
  assert.equal(compareCareerStarts(events[2], events[6]), 0);
  for (const a of events)
    for (const b of events)
      for (const c of events) {
        if (compareCareerStarts(a, b) <= 0 && compareCareerStarts(b, c) <= 0)
          assert.ok(compareCareerStarts(a, c) <= 0);
      }
  assert.deepEqual(
    orderCareerEvents(JSON.parse(JSON.stringify(events))),
    ordered,
  );
});

test("Tracé : ordre des points, rangées alternées et connexions continues pour 1/3/5/10/15 étapes", () => {
  for (const width of [240, 316, 674, 1094])
    for (const count of [0, 1, 3, 5, 10, 15, 100]) {
      const layout = careerLayout(count, width);
      assert.equal(layout.points.length, count);
      assert.deepEqual(
        layout.points.map((p) => p.index),
        Array.from({ length: count }, (_, i) => i),
      );
      assert.equal(layout.segments.length, Math.max(0, count - 1));
      for (const p of layout.points) {
        assert.ok(p.x >= 0 && p.x <= width);
        assert.ok(p.y > 0 && p.y < layout.height);
      }
      for (const s of layout.segments) {
        assert.equal(s.to.index, s.from.index + 1);
        assert.ok(
          s.turn ||
            layout.path.includes(
              ` C ${s.c1.x} ${s.c1.y} ${s.c2.x} ${s.c2.y} ${s.to.x} ${s.to.y}`,
            ),
        );
        if (s.turn) {
          assert.equal(s.from.x, s.to.x);
          assert.ok(s.to.y > s.from.y);
        } else
          assert.ok(s.from.row % 2 ? s.to.x < s.from.x : s.to.x > s.from.x);
        for (const c of [s.c1, s.c2]) assert.ok(c.x >= 0 && c.x <= width);
      }
      // Label boxes stay disjoint; each is above its own visible node.
      for (const a of layout.points)
        for (const b of layout.points) {
          if (a.index >= b.index) continue;
          const horizontal =
            Math.abs(a.x - b.x) >= (a.labelWidth + b.labelWidth) / 2;
          const vertical = Math.abs(a.y - b.y) >= 110;
          assert.ok(horizontal || vertical);
        }
    }
});
