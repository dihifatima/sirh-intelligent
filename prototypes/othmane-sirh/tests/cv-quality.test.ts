import { test } from "node:test";
import assert from "node:assert/strict";
import { referenceCVs, referencePDF } from "./helpers/cv-reference";
import { PDFReadError, readPDFText } from "../src/services/pdf-text";
import { structureCV, readPeriod } from "../src/services/cv-structure";
import { isCareerEvent, orderCareerEvents } from "../src/services/career";
import {
  candidateFromImport,
  appendImportedCandidate,
} from "../src/services/cv-extraction";
import { createSeed } from "../src/lib/seed";
import { restoreState } from "../src/services/storage";
for (const cv of referenceCVs)
  test(`Référence annotée : ${cv.id}`, async () => {
    const bytes = await referencePDF(cv);
    if (cv.image) {
      await assert.rejects(
        () => readPDFText(bytes),
        (e: unknown) => e instanceof PDFReadError && e.code === "OCR_REQUIRED",
      );
      return;
    }
    const pdf = await readPDFText(bytes);
    const result = structureCV(pdf),
      events = result.draft.events;
    assert.equal(events.length, cv.expected.length);
    for (const expected of cv.expected) {
      const actual = events.filter((e) => e.title === expected.title);
      assert.equal(actual.length, 1, expected.title);
      const e = actual[0];
      assert.deepEqual(
        [e.kind, e.organization, e.start, e.end, e.ongoing],
        [
          expected.kind,
          expected.organization,
          expected.start,
          expected.end,
          !!expected.ongoing,
        ],
        expected.title,
      );
      assert.ok(isCareerEvent(e));
      assert.ok(e.evidence?.text.includes(expected.title));
      assert.ok(e.evidence?.positions?.length);
    }
    assert.deepEqual([...result.draft.skills].sort(), [...cv.skills].sort());
    assert.equal(new Set(events.map((e) => e.title)).size, events.length);
    if (cv.id === "reference-hps") {
      const stage = events.find((e) => e.organization === "HPS")!;
      assert.match(stage.description, /API Java et SQL/);
      assert.match(
        stage.description,
        /Tests automatisés et documentation technique/,
      );
    }
    if (cv.id === "reference-overlap")
      assert.ok(orderCareerEvents(events).dated.every((e) => e.overlaps));
    const candidate = candidateFromImport(
      result.draft,
      "reference-id",
      "reference.pdf",
      "pdf-text",
      false,
      result.report,
    );
    const restored = restoreState(
      JSON.stringify(appendImportedCandidate(createSeed(), candidate)),
    );
    assert.equal(restored.error, null);
    assert.deepEqual(restored.data.candidates.at(-1)?.careerEvents, events);
    assert.equal(
      JSON.stringify(result.report.diagnostics).includes("HPS"),
      false,
    );
  });
test("Périodes à année partagée : précision conservée et valeurs invalides signalées", () => {
  assert.equal(readPeriod("Juin – août 2026").start, "2026-06");
  assert.equal(readPeriod("Juin – août 2026").end, "2026-08");
  assert.equal(readPeriod("June – August 2024").end, "2024-08");
  assert.equal(readPeriod("Depuis septembre 2025").start, "2025-09");
  assert.equal(readPeriod("2026–2027").start, "2026");
});
