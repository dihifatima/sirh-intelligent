import { attachCookies, createSession, noStore, sameOrigin } from "@/services/backend-session";

export const runtime = "nodejs";
export async function POST(request: Request): Promise<Response> {
  if (!sameOrigin(request)) return noStore(Response.json({ error: "Origine refusée." }, { status: 403 }));
  let body: unknown;
  try { body = await request.json(); } catch { return noStore(Response.json({ error: "JSON invalide." }, { status: 400 })); }
  if (!body || typeof body !== "object" || typeof (body as Record<string, unknown>).username !== "string" ||
      typeof (body as Record<string, unknown>).password !== "string")
    return noStore(Response.json({ error: "Identifiants requis." }, { status: 400 }));
  try {
    const upstream = await fetch(new URL("/api/auth/login", process.env.SPRING_BOOT_URL || "http://localhost:18080"), {
      method: "POST", headers: { "Content-Type": "application/json", Accept: "application/json" },
      body: JSON.stringify(body), cache: "no-store", signal: AbortSignal.timeout(10000),
    });
    if (!upstream.ok) {
      const response = Response.json({ error: upstream.status === 401 ? "Identifiants invalides."
        : upstream.status === 429 ? "Trop de tentatives de connexion. Réessayez plus tard."
        : "Authentification indisponible." }, { status: upstream.status });
      if (upstream.status === 429 && upstream.headers.has("Retry-After"))
        response.headers.set("Retry-After", upstream.headers.get("Retry-After")!);
      return noStore(response);
    }
    const data = await upstream.json() as { accessToken?: unknown; expiresIn?: unknown };
    const cookies = createSession(data.accessToken as string, data.expiresIn as number);
    const expiresIn = Number(cookies[0].match(/Max-Age=(\d+)/)?.[1]);
    return attachCookies(Response.json({ authenticated: true, expiresIn }), cookies);
  } catch (error) {
    const timeout = error instanceof Error && error.name === "TimeoutError";
    return noStore(Response.json({ error: timeout ? "Délai d'authentification dépassé." : "Backend indisponible." }, { status: timeout ? 504 : 503 }));
  }
}
