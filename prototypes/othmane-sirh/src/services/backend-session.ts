import { randomBytes, timingSafeEqual } from "node:crypto";

const SESSION_COOKIE = "sirh_session";
const CSRF_COOKIE = "sirh_csrf";
type Session = { token: string; csrf: string; expiresAt: number };
const sessionKey = Symbol.for("sirh.backend.sessions");
const serverGlobal = globalThis as typeof globalThis & { [sessionKey]?: Map<string, Session> };
const sessions = serverGlobal[sessionKey] ??= new Map<string, Session>();
const DEFAULT_ALLOWED_HOSTS = "127.0.0.1:3100,localhost:3100,127.0.0.1,localhost";

function cookieValue(request: Request, name: string): string | undefined {
  return request.headers.get("cookie")?.split(";").map((part) => part.trim())
    .find((part) => part.startsWith(name + "="))?.slice(name.length + 1);
}
function cookie(name: string, value: string, age: number, httpOnly: boolean): string {
  return `${name}=${value}; Path=/; Max-Age=${age}; SameSite=Lax${httpOnly ? "; HttpOnly" : ""}${process.env.NODE_ENV === "production" ? "; Secure" : ""}`;
}
export function createSession(token: string, expiresIn: number): string[] {
  const seconds = Math.min(Math.floor(expiresIn), 3600);
  if (typeof token !== "string" || !token || typeof expiresIn !== "number" || !Number.isFinite(seconds) || seconds < 1)
    throw new Error("Réponse d'authentification invalide");
  const now = Date.now();
  let expiresAt = now + seconds * 1000;
  const parts = token.split(".");
  if (parts.length === 3) {
    try {
      const claims = JSON.parse(Buffer.from(parts[1], "base64url").toString("utf8")) as { exp?: unknown };
      if (typeof claims.exp !== "number" || !Number.isFinite(claims.exp)) throw new Error("JWT sans expiration");
      expiresAt = Math.min(expiresAt, claims.exp * 1000 - 5000);
    } catch { throw new Error("JWT invalide ou sans expiration"); }
  }
  if (expiresAt <= now) throw new Error("JWT expiré");
  const cookieAge = Math.max(1, Math.ceil((expiresAt - now) / 1000));
  for (const [key, value] of sessions) if (value.expiresAt <= Date.now()) sessions.delete(key);
  const id = randomBytes(32).toString("base64url");
  const csrf = randomBytes(32).toString("base64url");
  sessions.set(id, { token, csrf, expiresAt });
  return [cookie(SESSION_COOKIE, id, cookieAge, true), cookie(CSRF_COOKIE, csrf, cookieAge, false)];
}
export function readSession(request: Request): Session | null {
  if (!allowedHost(request)) return null;
  const id = cookieValue(request, SESSION_COOKIE);
  return sessionById(id);
}
export function sessionById(id: string | undefined): Session | null {
  if (!id) return null;
  const session = sessions.get(id);
  if (!session) return null;
  if (session.expiresAt <= Date.now()) { sessions.delete(id); return null; }
  return session;
}
export function clearSession(request: Request): string[] {
  const id = cookieValue(request, SESSION_COOKIE);
  if (id) sessions.delete(id);
  return [cookie(SESSION_COOKIE, "", 0, true), cookie(CSRF_COOKIE, "", 0, false)];
}
export function sameOrigin(request: Request): boolean {
  if (!allowedHost(request)) return false;
  const origin = request.headers.get("origin");
  const host = request.headers.get("host") ?? new URL(request.url).host;
  if (!origin || !host || /[\s,/@\\]/.test(host)) return false;
  try {
    const expected = new URL(`${new URL(request.url).protocol}//${host}`);
    return expected.host === host.toLowerCase() && origin === expected.origin;
  } catch { return false; }
}
export function allowedHost(request: Request): boolean {
  const host = request.headers.get("host") ?? new URL(request.url).host;
  if (!host || /[\s,/@\\]/.test(host)) return false;
  try {
    const parsed = new URL(`http://${host}`);
    const allowed = (process.env.NEXT_ALLOWED_HOSTS ?? DEFAULT_ALLOWED_HOSTS)
      .split(",").map((item) => item.trim().toLowerCase()).filter(Boolean);
    return parsed.host === host.toLowerCase() && allowed.includes(parsed.host);
  } catch { return false; }
}
export function validCsrf(request: Request, session: Session): boolean {
  const supplied = request.headers.get("x-csrf-token");
  if (!sameOrigin(request) || !supplied || !/^[A-Za-z0-9_-]{43}$/.test(supplied)) return false;
  const a = Buffer.from(supplied), b = Buffer.from(session.csrf);
  return a.length === b.length && timingSafeEqual(a, b);
}
export function noStore(response: Response): Response {
  response.headers.set("Cache-Control", "no-store");
  return response;
}
export function attachCookies(response: Response, values: string[]): Response {
  for (const value of values) response.headers.append("Set-Cookie", value);
  return noStore(response);
}
