import { mkdir, writeFile, readFile } from "node:fs/promises";
import path from "node:path";
import { performance } from "node:perf_hooks";
import { referenceCVs, referencePDF } from "../tests/helpers/cv-reference";
import { readPDFText, type PDFText } from "../src/services/pdf-text";
import { structureCV } from "../src/services/cv-structure";

async function main() {
  const label = process.argv[2] ?? "current";
  const external = process.argv[3];
  const dir = path.resolve("tests/fixtures/reference");
  await mkdir(dir, { recursive: true });
  const rows = [];
  for (const cv of referenceCVs) {
    const bytes = await referencePDF(cv);
    await writeFile(path.join(dir, `${cv.id}.pdf`), bytes);
    const begin = performance.now();
    try {
      const pdf: PDFText = external
        ? JSON.parse(
            await readFile(path.join(external, `${cv.id}.json`), "utf8"),
          )
        : await readPDFText(bytes);
      if (!pdf.lines.some((l) => /[\p{L}]{3}/u.test(l.text)))
        throw Object.assign(new Error("No text"), { code: "OCR_REQUIRED" });
      const readMs = performance.now() - begin;
      const result = structureCV(pdf);
      const found = result.draft.events;
      const matched = cv.expected.map((e) => ({
        expected: e,
        actual: found.find((a) => a.title === e.title),
      }));
      rows.push({
        id: cv.id,
        expected: cv.expected.length,
        detected: found.length,
        titles: matched.filter((m) => m.actual).length,
        categories: matched.filter((m) => m.actual?.kind === m.expected.kind)
          .length,
        dates: matched.filter(
          (m) =>
            m.actual &&
            m.actual.start === m.expected.start &&
            m.actual.end === m.expected.end &&
            m.actual.ongoing === !!m.expected.ongoing,
        ).length,
        organizations: matched.filter(
          (m) => m.actual?.organization === m.expected.organization,
        ).length,
        unexpected: found.filter(
          (e) => !cv.expected.some((x) => x.title === e.title),
        ).length,
        duplicates:
          found.length -
          new Set(found.map((e) => `${e.title}|${e.start}|${e.organization}`))
            .size,
        incorrectSkills: result.draft.skills.filter(
          (s) => !cv.skills.includes(s),
        ).length,
        skillRecall: cv.skills.filter((s) => result.draft.skills.includes(s))
          .length,
        lines: pdf.lines.length,
        readMs: Math.round(readMs * 10) / 10,
        totalMs: Math.round((performance.now() - begin) * 10) / 10,
        diagnostics: result.report.diagnostics,
      });
    } catch (e) {
      rows.push({
        id: cv.id,
        expected: cv.expected.length,
        error:
          e instanceof Error && "code" in e ? e.code : "EXTRACTION_UNAVAILABLE",
        expectedRejection: !!cv.image,
        totalMs: Math.round(performance.now() - begin),
      });
    }
  }
  await mkdir("docs/benchmarks", { recursive: true });
  await writeFile(
    `docs/benchmarks/${label}.json`,
    JSON.stringify({ label, at: new Date().toISOString(), rows }, null, 2),
  );
  console.log(JSON.stringify({ label, rows }, null, 2));
}
void main();
