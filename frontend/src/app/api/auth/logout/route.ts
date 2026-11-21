import { attachCookies, clearSession, readSession, sameOrigin, validCsrf } from "@/services/backend-session";

export const runtime = "nodejs";
export async function POST(request: Request): Promise<Response> {
  if (!sameOrigin(request)) return Response.json({ error: "Origine refusée." }, { status: 403 });
  const session = readSession(request);
  if (session && !validCsrf(request, session)) return Response.json({ error: "Vérification CSRF échouée." }, { status: 403 });
  return attachCookies(Response.json({ authenticated: false }), clearSession(request));
}
