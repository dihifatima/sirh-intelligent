import { MAX_PDF_BYTES, PDFReadError, readPDFText } from "@/services/pdf-text";
import { structureCV } from "@/services/cv-structure";

export const runtime = "nodejs";
let active = 0;
export async function POST(request: Request) {
  const headers = { "Cache-Control": "no-store" };
  if (process.env.NEXT_PUBLIC_CANDIDATES_MODE === "api")
    return Response.json({ error: "Analyse locale indisponible en mode API." }, { status: 404, headers });
  const origin = request.headers.get("origin");
  const destination = new URL(request.url);
  let sameOrigin = !origin || origin === destination.origin;
  // NextURL rewrites loopback IPs to localhost. Accept that exact local alias
  // only when the browser confirms same-origin (a forbidden Fetch header).
  // Keep protocol/port checks and never trust Host or forwarded headers.
  if (
    !sameOrigin &&
    destination.hostname === "localhost" &&
    request.headers.get("sec-fetch-site") === "same-origin"
  ) {
    try {
      const source = new URL(origin!);
      sameOrigin =
        ["127.0.0.1", "[::1]"].includes(source.hostname) &&
        source.origin === origin &&
        source.protocol === destination.protocol &&
        source.port === destination.port;
    } catch {
      /* Invalid/null origins remain rejected. */
    }
  }
  if (!sameOrigin)
    return Response.json(
      { error: "Origine de la requête non autorisée." },
      { status: 403, headers },
    );
  if (!request.headers.get("content-type")?.startsWith("application/pdf"))
    return Response.json(
      { error: "Envoyez un fichier PDF." },
      { status: 415, headers },
    );
  if (active >= 2)
    return Response.json(
      { error: "Deux analyses sont déjà en cours. Réessayez dans un instant." },
      { status: 429, headers },
    );
  active++;
  try {
    if (Number(request.headers.get("content-length")) > MAX_PDF_BYTES)
      throw new PDFReadError(
        "Le fichier dépasse la limite de 5 Mo.",
        "PDF_TOO_LARGE",
        413,
      );
    const reader = request.body?.getReader();
    if (!reader) throw new PDFReadError("Le fichier est vide.", "EMPTY_PDF");
    const chunks: Uint8Array[] = [];
    let size = 0;
    try {
      while (true) {
        const { done, value } = await reader.read();
        if (done) break;
        size += value.length;
        if (size > MAX_PDF_BYTES) {
          await reader.cancel();
          throw new PDFReadError(
            "Le fichier dépasse la limite de 5 Mo.",
            "PDF_TOO_LARGE",
            413,
          );
        }
        chunks.push(value);
      }
    } finally {
      reader.releaseLock();
    }
    const bytes = new Uint8Array(size);
    let offset = 0;
    for (const chunk of chunks) {
      bytes.set(chunk, offset);
      offset += chunk.length;
    }
    const result = structureCV(await readPDFText(bytes));
    return Response.json(result, { headers });
  } catch (error) {
    if (error instanceof PDFReadError)
      return Response.json(
        { error: error.message, code: error.code },
        { status: error.status, headers },
      );
    return Response.json(
      {
        error:
          "L’analyse locale a échoué. Réessayez avec une nouvelle copie du PDF.",
      },
      { status: 500, headers },
    );
  } finally {
    active--;
  }
}
