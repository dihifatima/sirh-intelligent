import { proxyBackend } from "@/services/backend-proxy";
import { noStore, readSession, validCsrf } from "@/services/backend-session";

export const runtime = "nodejs";
const MAX_PDF_BYTES = 10 * 1024 * 1024;
const MAX_MULTIPART_BYTES = 11 * 1024 * 1024;

function error(message: string, status: number, errorCode?: string): Response {
  return noStore(Response.json({ error: message, errorCode }, { status }));
}

export async function POST(request: Request): Promise<Response> {
  const session = readSession(request);
  if (!session) return error("Session Conseiller absente ou expirée.", 401);
  if (!validCsrf(request, session)) return error("Vérification CSRF échouée.", 403);

  const contentType = request.headers.get("content-type") || "";
  if (!/^multipart\/form-data\s*;\s*boundary=/i.test(contentType)) return error("Fichier PDF requis.", 415);
  const declaredLength = Number(request.headers.get("content-length"));
  if (Number.isFinite(declaredLength) && declaredLength > MAX_MULTIPART_BYTES)
    return error("La requête dépasse 11 Mo.", 413);

  const reader = request.body?.getReader();
  if (!reader) return error("Fichier PDF requis.", 400);
  const chunks: Uint8Array[] = [];
  let length = 0;
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      length += value.byteLength;
      if (length > MAX_MULTIPART_BYTES) {
        await reader.cancel();
        return error("La requête dépasse 11 Mo.", 413);
      }
      chunks.push(value);
    }
  } catch {
    return error("Requête multipart invalide.", 400);
  } finally {
    reader.releaseLock();
  }

  const bytes = new Uint8Array(length);
  let offset = 0;
  for (const chunk of chunks) { bytes.set(chunk, offset); offset += chunk.byteLength; }
  try {
    const parsed = new Request(request.url, { method: "POST", headers: { "content-type": contentType }, body: bytes });
    const form = await parsed.formData();
    const files = form.getAll("file");
    const file = files.length === 1 ? files[0] : null;
    if (!file || typeof file === "string" || !file.name.toLowerCase().endsWith(".pdf") || file.type !== "application/pdf")
      return error("Fichier PDF requis.", 415);
    if (file.size > MAX_PDF_BYTES) return error("Le PDF dépasse 10 Mo.", 413, "PDF_TOO_LARGE");
    if (new TextDecoder().decode(await file.slice(0, 5).arrayBuffer()) !== "%PDF-")
      return error("Signature PDF invalide.", 400, "PDF_INVALID");
    const upstreamForm = new FormData();
    upstreamForm.append("file", file);
    return proxyBackend(request, "/api/cv/jobs", { method: "POST", body: upstreamForm }, true);
  } catch {
    return error("Requête multipart invalide.", 400);
  }
}
