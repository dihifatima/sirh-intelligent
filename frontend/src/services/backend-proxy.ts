import { clearSession, noStore, readSession, validCsrf } from "./backend-session";

export async function proxyBackend(request: Request, path: string, init: RequestInit = {}, mutation = false,
  timeoutMs = 30000): Promise<Response> {
  const session = readSession(request);
  if (!session) return noStore(Response.json({ error: "Session Conseiller absente ou expirée." }, { status: 401 }));
  if (mutation && !validCsrf(request, session))
    return noStore(Response.json({ error: "Vérification CSRF échouée." }, { status: 403 }));
  const headers = new Headers(init.headers);
  headers.set("Authorization", `Bearer ${session.token}`);
  headers.set("Accept", "application/json");
  try {
    const upstream = await fetch(new URL(path, process.env.SPRING_BOOT_URL || "http://localhost:18080"),
      { ...init, headers, cache: "no-store", signal: AbortSignal.timeout(timeoutMs) });
    const response = new Response(upstream.status === 204 ? null : await upstream.text(), { status: upstream.status,
      headers: { "Content-Type": upstream.headers.get("content-type") || "application/json" } });
    if (upstream.status === 429 && upstream.headers.has("Retry-After"))
      response.headers.set("Retry-After", upstream.headers.get("Retry-After")!);
    if (upstream.status === 401) {
      for (const value of clearSession(request)) response.headers.append("Set-Cookie", value);
    }
    return noStore(response);
  } catch (error) {
    const timeout = error instanceof Error && error.name === "TimeoutError";
    return noStore(Response.json({ error: timeout ? "Délai du backend dépassé." : "Backend indisponible." }, { status: timeout ? 504 : 503 }));
  }
}
