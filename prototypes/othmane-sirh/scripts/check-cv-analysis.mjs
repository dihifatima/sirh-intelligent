import { readFile } from "node:fs/promises";
import assert from "node:assert/strict";
const base = process.env.TEST_BASE_URL ?? "http://127.0.0.1:3000";
const cases = [
  [
    "cv-alice-fictif.pdf",
    200,
    "Alice Martin",
    ["2017", "2021-06", "2022-03", "2023", "2024-02"],
  ],
  [
    "cv-bilal-fictif.pdf",
    200,
    "Bilal Mansouri",
    ["2015", "2018-04", "2020-01", "2023", "2024-05"],
  ],
  ["cv-image-sans-texte.pdf", 422, "OCR_REQUIRED"],
  [
    "cv-nora-deux-colonnes.pdf",
    200,
    "Nora El Amrani",
    [
      "2022",
      "2023",
      "2024",
      "2024-06",
      "2024-09",
      "2025",
      "2025",
      "2025",
      "2026-06",
    ],
  ],
];
for (const [file, status, expected, dates] of cases) {
  const response = await fetch(`${base}/api/cv/analyze`, {
    method: "POST",
    headers: { "Content-Type": "application/pdf" },
    body: await readFile(new URL(`../tests/fixtures/${file}`, import.meta.url)),
  });
  const result = await response.json();
  assert.equal(response.status, status, JSON.stringify(result));
  if (status === 200) {
    assert.equal(result.draft.name, expected);
    assert.deepEqual(
      result.draft.events.map((event) => event.start),
      dates,
    );
    assert.ok(result.text.includes(expected));
  } else {
    assert.equal(result.code, expected);
    assert.equal(result.draft, undefined);
  }
  console.log(`PASS ${file} : ${status} · ${expected}`);
}
console.log(`${cases.length} PDF contrôlés via l’API HTTP réelle.`);
