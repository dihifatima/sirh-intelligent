import { PDFDocument } from "pdf-lib";
export async function validPDF(name: string): Promise<File> {
  const pdf = await PDFDocument.create();
  pdf.addPage();
  const bytes = await pdf.save();
  return new File([bytes.buffer as ArrayBuffer], name, { type: "application/pdf" });
}
