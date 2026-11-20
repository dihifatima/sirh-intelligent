import path from "node:path";
import type { TextItem } from "pdfjs-dist/types/src/display/api";

export interface PDFLine {
  text: string;
  page: number;
  x: number;
  y: number;
  column?: number;
  fontSize?: number;
  fontName?: string;
  width?: number;
}
export interface PDFText {
  lines: PDFLine[];
  pageCount: number;
  warnings: string[];
}
export class PDFReadError extends Error {
  constructor(
    message: string,
    public code: string,
    public status = 422,
  ) {
    super(message);
  }
}
export const MAX_PDF_BYTES = 5 * 1024 * 1024;

/** Infer gutters from positioned fragments, including columns with staggered baselines. */
export function layoutText(
  items: TextItem[],
  page: number,
  width: number,
): PDFLine[] {
  const rows: { y: number; items: TextItem[] }[] = [];
  for (const item of items
    .filter((i) => i.str.trim())
    .sort(
      (a, b) =>
        b.transform[5] - a.transform[5] || a.transform[4] - b.transform[4],
    )) {
    const y = item.transform[5];
    const tolerance = Math.min(3, Math.max(1, item.height * 0.25));
    const row = rows.find((r) => Math.abs(r.y - y) <= tolerance);
    if (row) row.items.push(item);
    else rows.push({ y, items: [item] });
  }
  const segments: { x: number; end: number; y: number; text: string }[] = [];
  for (const row of rows) {
    row.items.sort((a, b) => a.transform[4] - b.transform[4]);
    let segment: (typeof segments)[number] | undefined;
    for (const item of row.items) {
      const x = item.transform[4];
      if (!segment || x - segment.end > Math.max(18, item.height * 1.6)) {
        segment = { x, end: x + item.width, y: row.y, text: item.str };
        segments.push(segment);
      } else {
        segment.end = Math.max(segment.end, x + item.width);
        segment.text += " " + item.str;
      }
    }
  }
  // A date rail is not a separate prose column. A small number of spanning
  // headings is allowed; evidence comes from many independent lines, not row pairs.
  const starts = [...new Set(segments.map((s) => Math.round(s.x)))];
  const candidates = starts
    .filter((x) => x > width * 0.25 && x < width * 0.78)
    .map((x) => {
      const left = segments.filter(
        (s) =>
          s.end < x - 10 &&
          /[\p{L}]{3}/u.test(s.text) &&
          !/^\d|^(?:jan|f[eé]v|mar|avr|mai|juin|juil|ao[uû]t|sep|oct|nov|d[eé]c)/i.test(
            s.text,
          ),
      );
      const right = segments.filter(
        (s) =>
          s.x >= x - 4 &&
          /[\p{L}]{3}/u.test(s.text) &&
          !/^\d|^(?:jan|f[eé]v|mar|avr|mai|juin|juil|ao[uû]t|sep|oct|nov|d[eé]c)/i.test(
            s.text,
          ),
      );
      const crossing = segments.filter((s) => s.x < x - 4 && s.end > x - 10);
      return {
        x,
        score: Math.min(left.length, right.length) - crossing.length * 2,
        left,
        right,
      };
    })
    .filter((c) => c.left.length >= 3 && c.right.length >= 3 && c.score >= 3)
    .sort((a, b) => b.score - a.score);
  const gutter = candidates[0]?.x;
  const topRight =
    gutter === undefined
      ? Infinity
      : Math.max(...segments.filter((s) => s.x >= gutter - 4).map((s) => s.y));
  const lines: PDFLine[] = [];
  for (const row of rows) {
    const spans =
      gutter !== undefined &&
      row.items.some(
        (i) => i.transform[4] < gutter - 4 && i.transform[4] + i.width > gutter,
      );
    const header = gutter !== undefined && (row.y > topRight + 8 || spans);
    const parts =
      gutter === undefined || header
        ? [row.items]
        : [
            row.items.filter((i) => i.transform[4] < gutter - 4),
            row.items.filter((i) => i.transform[4] >= gutter - 4),
          ];
    for (const part of parts) {
      if (!part.length) continue;
      let text = "";
      part.forEach((item, i) => {
        const prev = part[i - 1];
        const gap = prev
          ? item.transform[4] - (prev.transform[4] + prev.width)
          : 0;
        text += `${i && gap > Math.max(1, item.height * 0.12) && !text.endsWith(" ") ? " " : ""}${item.str}`;
      });
      lines.push({
        text: text.replace(/\s+/g, " ").trim(),
        page,
        x: part[0].transform[4],
        y: row.y,
        fontName: part[0].fontName,
        width:
          Math.max(...part.map((i) => i.transform[4] + i.width)) -
          part[0].transform[4],
        column: header
          ? -1
          : gutter !== undefined && part[0].transform[4] >= gutter - 4
            ? 1
            : 0,
        fontSize: Math.max(
          ...part.map((i) => i.height || Math.abs(i.transform[3])),
        ),
      });
    }
  }
  return lines.sort(
    (a, b) => (a.column ?? 0) - (b.column ?? 0) || b.y - a.y || a.x - b.x,
  );
}

/** Server-only: bytes never leave the application server; no PDF URLs or remote fonts. */
export async function readPDFText(bytes: Uint8Array): Promise<PDFText> {
  if (!bytes.length)
    throw new PDFReadError("Le fichier est vide.", "EMPTY_PDF");
  if (bytes.length > MAX_PDF_BYTES)
    throw new PDFReadError(
      "Le fichier dépasse la limite de 5 Mo.",
      "PDF_TOO_LARGE",
      413,
    );
  if (new TextDecoder().decode(bytes.slice(0, 5)) !== "%PDF-")
    throw new PDFReadError(
      "Le fichier n’est pas un PDF lisible.",
      "INVALID_PDF",
    );
  const { getDocument } = await import("pdfjs-dist/legacy/build/pdf.mjs");
  // Next/Turbopack rewrites require.resolve to a module ID. These runtime assets
  // are installed by npm in the project root used by next dev/start.
  const assets = path.join(process.cwd(), "node_modules", "pdfjs-dist");
  const task = getDocument({
    data: new Uint8Array(bytes),
    useWorkerFetch: false,
    useSystemFonts: false,
    disableFontFace: true,
    stopAtErrors: true,
    verbosity: 0,
    standardFontDataUrl:
      path.join(assets, "standard_fonts").replaceAll("\\", "/") + "/",
    cMapUrl: path.join(assets, "cmaps").replaceAll("\\", "/") + "/",
    cMapPacked: true,
  });
  let timer: ReturnType<typeof setTimeout> | undefined;
  try {
    const work = async (): Promise<PDFText> => {
      const doc = await task.promise;
      if (doc.numPages > 30)
        throw new PDFReadError(
          "Ce CV dépasse la limite de 30 pages.",
          "TOO_MANY_PAGES",
        );
      const lines: PDFLine[] = [],
        warnings: string[] = [];
      for (let pageNumber = 1; pageNumber <= doc.numPages; pageNumber++) {
        const page = await doc.getPage(pageNumber);
        const content = await page.getTextContent();
        const extracted = layoutText(
          content.items.filter((item): item is TextItem => "str" in item),
          pageNumber,
          page.getViewport({ scale: 1 }).width,
        );
        lines.push(...extracted);
        if (!extracted.some((line) => /[\p{L}]{3}/u.test(line.text)))
          warnings.push(
            `Page ${pageNumber} : aucun texte exploitable, un OCR peut être nécessaire.`,
          );
        page.cleanup();
        if (
          lines.length > 6000 ||
          lines.reduce((total, line) => total + line.text.length, 0) > 200000
        )
          throw new PDFReadError(
            "Le document contient trop de texte pour un CV de ce prototype.",
            "TEXT_TOO_LARGE",
          );
      }
      const text = lines.map((line) => line.text).join("\n");
      if (
        (text.match(/[\p{L}]/gu) ?? []).length < 20 ||
        (text.match(/�/g) ?? []).length > text.length * 0.15
      )
        throw new PDFReadError(
          "Aucun texte exploitable n’a pu être lu. Ce document est vide, numérisé ou utilise un encodage illisible : un traitement OCR est nécessaire.",
          "OCR_REQUIRED",
        );
      return { lines, pageCount: doc.numPages, warnings };
    };
    return await Promise.race([
      work(),
      new Promise<never>((_, reject) => {
        timer = setTimeout(
          () =>
            reject(
              new PDFReadError(
                "L’analyse du PDF a dépassé le délai autorisé. Essayez une version simplifiée du document.",
                "PDF_TIMEOUT",
                408,
              ),
            ),
          20000,
        );
      }),
    ]);
  } catch (error) {
    if (error instanceof PDFReadError) throw error;
    if (error instanceof Error && error.name === "PasswordException")
      throw new PDFReadError(
        "Ce PDF est protégé par un mot de passe. Importez une copie déverrouillée.",
        "PASSWORD_REQUIRED",
      );
    throw new PDFReadError(
      "Le PDF est corrompu ou ne peut pas être lu. Exportez une nouvelle copie PDF puis réessayez.",
      "INVALID_PDF",
    );
  } finally {
    if (timer) clearTimeout(timer);
    await task.destroy();
  }
}
