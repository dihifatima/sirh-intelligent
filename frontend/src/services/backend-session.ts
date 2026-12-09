import { createCipheriv, createDecipheriv, createHash, randomBytes, timingSafeEqual } from "node:crypto";

const SESSION_COOKIE = "sirh_session";
const CSRF_COOKIE = "sirh_csrf";
type Session = { token: string; csrf: string; expiresAt: number };
// Session sans état : le jeton est chiffré (AES-256-GCM) dans le cookie. Une Map en mémoire ne survit pas
// entre deux invocations serverless (Vercel), ce qui renvoyait l'utilisateur sur /connexion après le login.
function secretKey(): Buffer {
  const secret = process.env.SESSION_SECRET;
  if (process.env.NODE_ENV === "production") {
    if (!secret) throw new Error("SESSION_SECRET manquant");
    if (secret.length < 16) throw new Error("SESSION_SECRET trop court (16 caractères minimum)");
  }
  return createHash("sha256").update(secret || "sirh-dev-only-secret").digest();
}
function seal(session: Session): string {
  const iv = randomBytes(12);
  const cipher = createCipheriv("aes-256-gcm", secretKey(), iv, { authTagLength: 16 });
  const data = Buffer.concat([cipher.update(JSON.stringify(session), "utf8"), cipher.final()]);
  return Buffer.concat([iv, cipher.getAuthTag(), data]).toString("base64url");
}
function unseal(value: string): Session | null {
  try {
    const raw = Buffer.from(value, "base64url");
    if (raw.length < 29) return null;
    const decipher = createDecipheriv("aes-256-gcm", secretKey(), raw.subarray(0, 12), { authTagLength: 16 });
    decipher.setAuthTag(raw.subarray(12, 28));
    const json = Buffer.concat([decipher.update(raw.subarray(28)), decipher.final()]).toString("utf8");
    const s = JSON.parse(json) as Partial<Session>;
    return typeof s.token === "string" && typeof s.csrf === "string" && typeof s.expiresAt === "number" ? s as Session : null;
  } catch { return null; }
}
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
  const csrf = randomBytes(32).toString("base64url");
  const id = seal({ token, csrf, expiresAt });
  return [cookie(SESSION_COOKIE, id, cookieAge, true), cookie(CSRF_COOKIE, csrf, cookieAge, false)];
}
export function readSession(request: Request): Session | null {
  if (!allowedHost(request)) return null;
  const id = cookieValue(request, SESSION_COOKIE);
  return sessionById(id);
}
export function sessionById(id: string | undefined): Session | null {
  if (!id) return null;
  const session = unseal(id);
  if (!session || session.expiresAt <= Date.now()) return null;
  return session;
}
export function clearSession(): string[] {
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