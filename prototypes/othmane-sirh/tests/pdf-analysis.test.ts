import { test } from "node:test";
import assert from "node:assert/strict";
import { readPDFText, PDFReadError } from "../src/services/pdf-text";
import { readPeriod, structureCV } from "../src/services/cv-structure";
import { POST } from "../src/app/api/cv/analyze/route";

test("analyse locale inaccessible en mode API avant lecture du PDF", async () => {
  const original = process.env.NEXT_PUBLIC_CANDIDATES_MODE;
  process.env.NEXT_PUBLIC_CANDIDATES_MODE = "api";
  try {
    const request = new Request("http://localhost/api/cv/analyze", { method: "POST", body: "%PDF-1.4",
      headers: { "Content-Type": "application/pdf" } });
    assert.equal((await POST(request)).status, 404);
    assert.equal(request.bodyUsed, false);
  } finally {
    if (original === undefined) delete process.env.NEXT_PUBLIC_CANDIDATES_MODE;
    else process.env.NEXT_PUBLIC_CANDIDATES_MODE = original;
  }
});
import {
  cvAlice,
  cvBilal,
  textPDF,
  imageOnlyPDF,
  modernCVPDF,
} from "./helpers/pdf-fixtures";
import {
  candidateFromImport,
  appendImportedCandidate,
  reanalyzedCandidate,
} from "../src/services/cv-extraction";
import { createSeed } from "../src/lib/seed";
import { restoreState } from "../src/services/storage";
import { parseQuery, searchCandidates } from "../src/services/matching";
import { careerCurve } from "../src/services/career";

test("PDF compact : sections bilingues et compétences en ligne sans absorption du titre suivant", async () => {
  const result = structureCV(
    await readPDFText(
      await textPDF(
        [
          "Samira El Fassi",
          "Technical Skills: Python, SQL, Git",
          "EDUCATION",
          "2022 - 2025 | Bachelor Computer Science | Atlas University",
          "STAGES / INTERNSHIPS",
          "Intern Developer | Sigma Labs",
          "06/2026 - 08/2026",
          "Developed Python services.",
          "PROJECTS",
          "2025 | Weather Portal",
          "Built SQL dashboards.",
        ],
        { lineHeight: 16 },
      ),
    ),
  );
  assert.deepEqual(
    result.draft.events.map((e) => e.kind),
    ["education", "project", "internship"],
  );
  assert.deepEqual(
    result.draft.events.map((e) => e.start),
    ["2022", "2025", "2026-06"],
  );
  assert.deepEqual(result.draft.skills, ["Python", "SQL", "Git"]);
});

test("CV moderne : colonnes décalées, titres stylisés et neuf événements justifiés", async () => {
  const result = structureCV(await readPDFText(await modernCVPDF()));
  assert.equal(result.draft.name, "Nora El Amrani");
  assert.equal(result.draft.events.length, 9);
  const byTitle = new Map(
    result.draft.events.map((event) => [event.title, event]),
  );
  for (const [title, kind, start, end] of [
    ["Master Informatique", "education", "2025", "2026"],
    ["Licence Informatique", "education", "2022", "2025"],
    ["AWS Cloud Practitioner", "certification", "2024", ""],
    ["Certification Python", "certification", "2025", ""],
    ["Développeuse web", "employment", "2025", ""],
    ["Stage développement", "internship", "2026-06", "2026-08"],
    ["Stage Data", "internship", "2024-06", "2024-08"],
    ["Portail étudiant", "project", "2024-09", ""],
    ["Observatoire météo", "project", "2023", ""],
  ]) {
    const event = byTitle.get(title);
    assert.ok(event, title);
    assert.deepEqual(
      [event.kind, event.start, event.end],
      [kind, start, end],
      title,
    );
    assert.equal(event.evidence?.page, 1);
    assert.ok(event.evidence?.text.includes(title));
  }
  assert.equal(byTitle.get("Développeuse web")?.ongoing, true);
  assert.equal(byTitle.get("Portail étudiant")?.ongoing, true);
  assert.equal(
    byTitle.get("Stage développement")?.organization,
    "Entreprise Azur",
  );
  assert.deepEqual(
    [...result.draft.skills].sort(),
    ["AWS", "Docker", "Git", "Java", "Python", "React", "SQL"].sort(),
  );
  assert.ok(byTitle.get("Stage développement")?.skills.includes("React"));
  assert.ok(!byTitle.get("Stage développement")?.skills.includes("AWS"));
});

test("PDF réel : deux CV distincts donnent des noms, dates, compétences et parcours distincts", async () => {
  const a = structureCV(await readPDFText(await textPDF(cvAlice)));
  const b = structureCV(await readPDFText(await textPDF(cvBilal)));
  assert.equal(a.draft.name, "Alice Martin");
  assert.equal(b.draft.name, "Bilal Mansouri");
  assert.equal(a.draft.email, "alice.martin@example.test");
  assert.equal(b.draft.city, "Rabat");
  assert.equal(a.draft.years, "3");
  assert.equal(b.draft.years, "");
  assert.equal(a.draft.events.length, 5);
  assert.equal(b.draft.events.length, 5);
  assert.deepEqual(
    a.draft.events.map((e) => e.kind),
    ["education", "internship", "employment", "certification", "project"],
  );
  assert.deepEqual(
    a.draft.events.map((e) => e.start),
    ["2017", "2021-06", "2022-03", "2023", "2024-02"],
  );
  assert.deepEqual(
    b.draft.events.map((e) => e.start),
    ["2015", "2018-04", "2020-01", "2023", "2024-05"],
  );
  assert.equal(a.draft.events[0].organization, "Université Atlas");
  assert.equal(a.draft.events[2].organization, "Atlas Logiciels");
  assert.equal(a.draft.events[2].ongoing, true);
  assert.ok(a.draft.skills.includes("React"));
  assert.equal(b.draft.skills.includes("React"), false);
  assert.ok(b.draft.skills.includes("Python"));
  for (const result of [a, b])
    for (const event of result.draft.events) {
      assert.ok(event.evidence);
      assert.ok(result.text.includes(event.evidence.text.split("\n")[0]));
    }
  assert.notDeepEqual(a.draft.events, b.draft.events);
  assert.ok(careerCurve(a.draft.events.length).includes(" C "));
});
test("PDF réel : pages multiples et ordre de lecture en deux colonnes", async () => {
  const lines = [
    "Alice Martin",
    "Développeuse Frontend",
    "FORMATION",
    "2017 - 2020 | Licence Informatique",
    "Université Atlas",
    "COMPÉTENCES",
    "React, TypeScript",
    "EXPÉRIENCES",
    "2022 - Présent | Développeuse Frontend",
    "Atlas Logiciels",
    "Développement React.",
    "PROJETS",
    "2024 | Portail RH",
    "Application SQL.",
  ];
  const read = await readPDFText(await textPDF(lines, { columns: true }));
  const result = structureCV(read);
  assert.equal(result.draft.name, "Alice Martin");
  assert.equal(result.draft.events.length, 3);
  assert.equal(result.draft.events[0].organization, "Université Atlas");
  assert.ok(result.draft.events.some((e) => e.title === "Portail RH"));
  const multipage = await readPDFText(
    await textPDF(["CV fictif multipage avec texte lisible"], { pages: 2 }),
  );
  assert.equal(multipage.pageCount, 2);
  assert.equal(multipage.lines[1].page, 2);
});

test("Structuration : une date dans une mission ne crée pas un faux emploi ou stage", async () => {
  const result = structureCV(
    await readPDFText(
      await textPDF([
        "Alice Martin",
        "EXPÉRIENCES",
        "2020 - 2024 | Développeuse | Atlas Logiciels",
        "Migration d’une application en 2022.",
        "Encadrement de stages de développement.",
      ]),
    ),
  );
  assert.equal(result.draft.events.length, 1);
  assert.equal(result.draft.events[0].kind, "employment");
  assert.equal(result.draft.events[0].end, "2024");
  assert.match(result.draft.events[0].description, /2022/);
});
test("PDF réel : vides, image seule, corrompus et limites produisent des erreurs sans données", async () => {
  await assert.rejects(
    () => readPDFText(new Uint8Array()),
    (e: unknown) => e instanceof PDFReadError && e.code === "EMPTY_PDF",
  );
  await assert.rejects(
    () => readPDFText(new TextEncoder().encode("%PDF-1.4\ncorrompu")),
    (e: unknown) => e instanceof PDFReadError && e.code === "INVALID_PDF",
  );
  await assert.rejects(
    () => readPDFText(new Uint8Array(5 * 1024 * 1024 + 1)),
    (e: unknown) => e instanceof PDFReadError && e.code === "PDF_TOO_LARGE",
  );
  const long = await textPDF(["CV fictif et texte lisible"], { pages: 31 });
  await assert.rejects(
    () => readPDFText(long),
    (e: unknown) => e instanceof PDFReadError && e.code === "TOO_MANY_PAGES",
  );
});
test("PDF réel : absence de couche texte signalée comme nécessitant un OCR", async () => {
  const image = await imageOnlyPDF(),
    empty = await textPDF([]);
  for (const bytes of [image, empty])
    await assert.rejects(
      () => readPDFText(bytes),
      (e: unknown) =>
        e instanceof PDFReadError &&
        e.code === "OCR_REQUIRED" &&
        /OCR/.test(e.message),
    );
});
test("Dates : français, anglais, formats numériques, partiels et en cours", () => {
  assert.equal(readPeriod("2025–2026").end, "2026");
  assert.equal(readPeriod("Juin 2026 – Août 2026").end, "2026-08");
  assert.equal(readPeriod("06/2026 – 08/2026").start, "2026-06");
  assert.equal(readPeriod("Depuis 2025").ongoing, true);
  assert.equal(readPeriod("01.09.2019 - 30.06.2022").end, "2022-06-30");
  assert.equal(readPeriod("septembre 2019 - juin 2022").start, "2019-09");
  assert.equal(readPeriod("September 2019 - June 2022").end, "2022-06");
  assert.equal(readPeriod("01/09/2019 - 30/06/2022").end, "2022-06-30");
  assert.equal(readPeriod("09/2019 - 06/2022").start, "2019-09");
  assert.equal(readPeriod("2021 - en cours").ongoing, true);
  assert.equal(readPeriod("2021").end, "");
  assert.equal(readPeriod("31/02/2020").invalid, true);
  assert.equal(readPeriod("31/02/2020 - 2021").start, "");
  assert.equal(readPeriod("31/02/2020 - 2021").end, "2021");
});

test("Réanalyse vide : aucun effacement du parcours ou des informations existantes", async () => {
  const original = candidateFromImport(
    structureCV(await readPDFText(await textPDF(cvAlice))).draft,
    "same-id",
    "alice.pdf",
    "pdf-text",
  );
  const result = structureCV(
    await readPDFText(
      await textPDF([
        "COMPÉTENCES",
        "Python, SQL, développement de projets et gestion de missions.",
      ]),
    ),
  );
  const candidate = candidateFromImport(
    result.draft,
    original.id,
    original.cvName!,
    "pdf-text",
    true,
    result.report,
  );
  const merged = reanalyzedCandidate(original, candidate);
  assert.equal(merged.id, original.id);
  assert.deepEqual(merged.careerEvents, original.careerEvents);
  assert.equal(merged.name, original.name);
  assert.equal(merged.education, original.education);
  assert.equal(merged.ingestedAt, original.ingestedAt);
  assert.equal(merged.processingStatus, "Brut");
  assert.equal(merged.cvValidated, false);
  assert.deepEqual(result.draft.skills, ["Python", "SQL"]);
});
test("Import extrait : champs manquants conservés inconnus, sauvegarde et matching existant", async () => {
  const result = structureCV(await readPDFText(await textPDF(cvBilal)));
  const candidate = candidateFromImport(
    result.draft,
    "real-pdf-test",
    "bilal.pdf",
    "pdf-text",
    false,
    result.report,
  );
  assert.equal(candidate.cvValidated, false);
  assert.equal(candidate.availability, "Non renseignée");
  assert.equal(candidate.experienceYearsKnown, false);
  const state = appendImportedCandidate(createSeed(), candidate),
    restored = restoreState(JSON.stringify(state));
  assert.equal(restored.error, null);
  assert.deepEqual(restored.data.candidates.at(-1), candidate);
  assert.ok(
    searchCandidates(restored.data.candidates, parseQuery("Python Spark")).some(
      (match) => match.candidate.id === candidate.id,
    ),
  );
  const minimal = structureCV(
    await readPDFText(
      await textPDF([
        "COMPÉTENCES",
        "Python, SQL, Spark et développement de logiciels.",
      ]),
    ),
  );
  assert.equal(minimal.draft.name, "");
  assert.equal(minimal.draft.title, "");
  assert.equal(minimal.draft.events.length, 0);
  assert.ok(minimal.report.missingFields.includes("Nom et prénom"));
});
test("API locale : origine navigateur conservée malgré la normalisation NextURL", async () => {
  const body = Buffer.from(await textPDF(cvAlice));
  for (const [origin, site, status] of [
    ["http://127.0.0.1:3012", "same-origin", 200],
    ["http://[::1]:3012", "same-origin", 200],
    ["http://localhost:3012", "same-origin", 200],
    ["http://127.0.0.1:3012", "same-site", 403],
    ["http://127.0.0.1:3012", "cross-site", 403],
    ["http://127.0.0.1:3012", "", 403],
    ["http://127.0.0.1:3013", "same-origin", 403],
    ["https://127.0.0.1:3012", "same-origin", 403],
    ["https://example.test", "same-origin", 403],
    ["null", "same-origin", 403],
  ] as const) {
    const response = await POST(
      new Request("http://localhost:3012/api/cv/analyze", {
        method: "POST",
        headers: {
          "Sec-Fetch-Site": site,
          Origin: origin,
          "Content-Type": "application/pdf",
        },
        body,
      }),
    );
    assert.equal(response.status, status, origin);
  }
});

test("API locale : vraie lecture PDF, origine, format, limites et absence de cache", async () => {
  const response = await POST(
    new Request("http://localhost/api/cv/analyze", {
      method: "POST",
      headers: { "Content-Type": "application/pdf" },
      body: Buffer.from(await textPDF(cvAlice)),
    }),
  );
  assert.equal(response.status, 200);
  assert.equal(response.headers.get("Cache-Control"), "no-store");
  assert.equal((await response.json()).draft.name, "Alice Martin");
  const badOrigin = await POST(
    new Request("http://localhost/api/cv/analyze", {
      method: "POST",
      headers: {
        Origin: "https://example.test",
        "Content-Type": "application/pdf",
      },
      body: "test",
    }),
  );
  assert.equal(badOrigin.status, 403);
  const badType = await POST(
    new Request("http://localhost/api/cv/analyze", {
      method: "POST",
      body: "test",
    }),
  );
  assert.equal(badType.status, 415);
  const large = await POST(
    new Request("http://localhost/api/cv/analyze", {
      method: "POST",
      headers: { "Content-Type": "application/pdf" },
      body: Buffer.alloc(5 * 1024 * 1024 + 1),
    }),
  );
  assert.equal(large.status, 413);
});
