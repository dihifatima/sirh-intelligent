import test from "node:test";
import assert from "node:assert/strict";
import { PDFDocument } from "pdf-lib";
import { isReadablePDF } from "../src/services/pdf-structure";
test("un PDF image sans texte est lisible", async () => {
  const pdf = await PDFDocument.create();
  const image = await pdf.embedPng(Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=", "base64"));
  pdf.addPage().drawImage(image, { x: 0, y: 0, width: 100, height: 100 });
  const bytes = await pdf.save();
  assert.equal(await isReadablePDF(new File([bytes.buffer as ArrayBuffer], "scan.pdf", { type: "application/pdf" })), true);
});
test("un PDF corrompu avec signature est illisible", async () => {
  assert.equal(await isReadablePDF(new File(["%PDF-1.4\nfichier corrompu"], "corrompu.pdf", { type: "application/pdf" })), false);
});
