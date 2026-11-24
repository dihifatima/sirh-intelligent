import { mkdir, writeFile } from "node:fs/promises";
import path from "node:path";
import {
  cvAlice,
  cvBilal,
  imageOnlyPDF,
  textPDF,
  modernCVPDF,
} from "../tests/helpers/pdf-fixtures";

async function main() {
  const directory = path.resolve("tests/fixtures");
  await mkdir(directory, { recursive: true });
  for (const [name, bytes] of [
    ["cv-alice-fictif.pdf", await textPDF(cvAlice)],
    ["cv-bilal-fictif.pdf", await textPDF(cvBilal)],
    ["cv-image-sans-texte.pdf", await imageOnlyPDF()],
    ["cv-nora-deux-colonnes.pdf", await modernCVPDF()],
  ] as const) {
    await writeFile(path.join(directory, name), bytes);
    console.log(`PDF fictif généré : tests/fixtures/${name}`);
  }
}
main().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
