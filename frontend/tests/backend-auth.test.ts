import assert from "node:assert/strict";
import { afterEach, test } from "node:test";
import { POST as login } from "../src/app/api/auth/login/route";
import { POST as logout } from "../src/app/api/auth/logout/route";
import { GET as sessionStatus } from "../src/app/api/auth/session/route";
import { GET as candidates } from "../src/app/api/candidates/route";
import { POST as match } from "../src/app/api/candidates/match/route";
import { POST as search } from "../src/app/api/candidates/search/route";
import { POST as semantic } from "../src/app/api/candidates/search/semantic/route";
import { POST as verified } from "../src/app/api/candidates/search/verified/route";
import { createSession, readSession } from "../src/services/backend-session";

const originalFetch = globalThis.fetch;
afterEach(() => { globalThis.fetch = originalFetch; delete process.env.SPRING_BOOT_URL; delete process.env.NEXT_ALLOWED_HOSTS; });
const origin = "http://127.0.0.1:3100";
function credentials() { return new Request(origin + "/api/auth/login", { method: "POST", headers: { Origin: origin, "Content-Type": "application/json" },
  body: JSON.stringify({ username: "conseiller", password: "secret-long" }) }); }
function cookies(response: Response) {
  const values = response.headers.getSetCookie();
  return { header: values.map((value) => value.split(";")[0]).join("; "), csrf: values.find((value) => value.startsWith("sirh_csrf="))!.split(";")[0].split("=")[1] };
}
test("connexion opaque, transmission serveur et déconnexion", async () => {
  globalThis.fetch = (async (url: string, init?: RequestInit) => {
    if (String(url).endsWith("/api/auth/login")) {
      assert.deepEqual(JSON.parse(String(init?.body)), { username: "conseiller", password: "secret-long" });
      return Response.json({ accessToken: "signed-jwt-private", tokenType: "Bearer", expiresIn: 3600 });
    }
    assert.equal(new Headers(init?.headers).get("Authorization"), "Bearer signed-jwt-private");
    return Response.json({ content: [] });
  }) as typeof fetch;
  const response = await login(credentials());
  assert.equal(response.status, 200);
  assert.ok(!JSON.stringify(await response.json()).includes("signed-jwt-private"));
  assert.ok(response.headers.getSetCookie().find((value) => value.startsWith("sirh_session="))?.includes("HttpOnly"));
  const session = cookies(response);
  assert.ok(!session.header.includes("signed-jwt-private"));
  assert.deepEqual(await (await sessionStatus(new Request(origin + "/api/auth/session", { headers: { Cookie: session.header } }))).json(), { authenticated: true });
  assert.equal((await candidates(new Request(origin + "/api/candidates", { headers: { Cookie: session.header } }))).status, 200);
  const withoutCsrf = new Request(origin + "/api/candidates/match", { method: "POST", headers: { Cookie: session.header, Origin: origin }, body: "{}" });
  assert.equal((await match(withoutCsrf)).status, 403);
  const loggedOut = await logout(new Request(origin + "/api/auth/logout", { method: "POST", headers: { Cookie: session.header, Origin: origin, "X-CSRF-Token": session.csrf } }));
  assert.equal(loggedOut.status, 200);
  // Session sans état : la déconnexion expire les cookies côté navigateur (Max-Age=0).
  assert.ok(loggedOut.headers.getSetCookie().every((value) => /Max-Age=0/.test(value)));
  assert.equal((await candidates(new Request(origin + "/api/candidates"))).status, 401);
  assert.equal((await sessionStatus(new Request(origin + "/api/auth/session"))).status, 401);
});
test("payload matching UTF-8 inchangé et routes de recherche protégées", async () => {
  const [sessionCookie, csrfCookie] = createSession("private-token", 3600);
  const session = `${sessionCookie.split(";")[0]}; ${csrfCookie.split(";")[0]}`;
  const csrf = csrfCookie.split(";")[0].split("=")[1];
  const body = JSON.stringify({ query: "Développeuse à Fès — ingénierie", requiredSkills: ["Java"], preferredSkills: [],
    preferredCity: null, minExperienceMonths: 12, page: 0, size: 10 });
  let calls = 0;
  globalThis.fetch = (async (url: string, init?: RequestInit) => {
    calls++;
    assert.equal(init?.body, body);
    assert.equal(new Headers(init?.headers).get("Authorization"), "Bearer private-token");
    assert.ok(["/api/candidates/match", "/api/candidates/search", "/api/candidates/search/semantic"].some((path) => String(url).endsWith(path)));
    return Response.json({ content: [], page: 0, size: 10, totalElements: 0, totalPages: 0 });
  }) as typeof fetch;
  const request = (path: string) => new Request(origin + path, { method: "POST", headers: { Cookie: session,
    Origin: origin, "X-CSRF-Token": csrf, "Content-Type": "application/json" }, body });
  assert.equal((await match(request("/api/candidates/match"))).status, 200);
  assert.equal((await search(request("/api/candidates/search"))).status, 200);
  assert.equal((await semantic(request("/api/candidates/search/semantic"))).status, 200);
  assert.equal(calls, 3);
});
test("verified search forwards the session JWT and requires CSRF", async () => {
  const [sessionCookie, csrfCookie] = createSession("private-token", 3600);
  const session = `${sessionCookie.split(";")[0]}; ${csrfCookie.split(";")[0]}`;
  const csrf = csrfCookie.split(";")[0].split("=")[1];
  const body = JSON.stringify({ query: "développeur web", page: 0, size: 20 });
  let forwarded = 0;
  globalThis.fetch = (async (url: string, init?: RequestInit) => {
    forwarded++;
    assert.equal(String(url), "http://localhost:18080/api/candidates/search/verified");
    assert.equal(new Headers(init?.headers).get("Authorization"), "Bearer private-token");
    assert.equal(init?.body, body);
    return Response.json({ searchStatus: "no_verified_match", noMatch: true, content: [], excludedCandidates: [] });
  }) as typeof fetch;
  const request = (csrfToken?: string) => new Request(origin + "/api/candidates/search/verified", {
    method: "POST", headers: { Cookie: session, Origin: origin, "Content-Type": "application/json",
      ...(csrfToken ? { "X-CSRF-Token": csrfToken } : {}) }, body,
  });
  assert.equal((await verified(request())).status, 403);
  assert.equal((await verified(request(csrf))).status, 200);
  assert.equal(forwarded, 1);
});
test("401 backend invalide la session, 403 conservé, backend indisponible", async () => {
  const session = createSession("private-token", 3600)[0].split(";")[0];
  const request = () => new Request(origin + "/api/candidates", { headers: { Cookie: session } });
  globalThis.fetch = (async () => Response.json({ error: "Forbidden" }, { status: 403 })) as typeof fetch;
  assert.equal((await candidates(request())).status, 403);
  globalThis.fetch = (async () => Response.json({ error: "Unauthorized" }, { status: 401 })) as typeof fetch;
  const unauthorized = await candidates(request());
  assert.equal(unauthorized.status, 401);
  assert.ok(unauthorized.headers.getSetCookie().some((value) => value.startsWith("sirh_session=;")));
  assert.equal((await candidates(request())).status, 401);
  const another = createSession("private-token", 3600)[0].split(";")[0];
  globalThis.fetch = (async () => { throw new Error("offline"); }) as typeof fetch;
  assert.equal((await candidates(new Request(origin + "/api/candidates", { headers: { Cookie: another } }))).status, 503);
});
test("login refuse origine externe et expiration de session", async () => {
  assert.equal((await login(new Request(origin + "/api/auth/login", { method: "POST", headers: { Origin: "https://evil.example" }, body: "{}" }))).status, 403);
  const session = createSession("private-token", 1)[0].split(";")[0];
  const now = Date.now;
  Date.now = () => now() + 2000;
  try { assert.equal((await candidates(new Request(origin + "/api/candidates", { headers: { Cookie: session } }))).status, 401); }
  finally { Date.now = now; }
});
test("Origin public 127.0.0.1:3100 correspond au Host malgré l'URL interne normalisée", async () => {
  let upstreamCalls = 0;
  globalThis.fetch = (async (url: string, init?: RequestInit) => {
    upstreamCalls++;
    assert.equal(String(url), "http://localhost:18080/api/auth/login");
    assert.deepEqual(JSON.parse(String(init?.body)), { username: "conseiller", password: "secret-long" });
    return Response.json({ accessToken: "private-jwt", expiresIn: 3600 });
  }) as typeof fetch;
  const headers = { Host: "127.0.0.1:3100", Origin: origin, "Content-Type": "application/json" };
  const request = (requestOrigin: string, host = "127.0.0.1:3100") =>
    new Request("http://localhost:3100/api/auth/login", { method: "POST", headers: { ...headers, Host: host, Origin: requestOrigin },
      body: JSON.stringify({ username: "conseiller", password: "secret-long" }) });
  const accepted = await login(request(origin));
  assert.equal(accepted.status, 200);
  assert.equal(upstreamCalls, 1);
  assert.ok(!JSON.stringify(await accepted.json()).includes("private-jwt"));
  assert.equal((await login(request("http://evil.example:3100"))).status, 403);
  assert.equal((await login(request("http://127.0.0.1:3101"))).status, 403);
  assert.equal(upstreamCalls, 1);
});
test("CSRF incorrect bloque matching et déconnexion même avec un Origin légitime", async () => {
  const [sessionCookie, csrfCookie] = createSession("private-jwt", 3600);
  const session = `${sessionCookie.split(";")[0]}; ${csrfCookie.split(";")[0]}`;
  const headers = { Host: "127.0.0.1:3100", Origin: origin, Cookie: session, "X-CSRF-Token": "x".repeat(43) };
  const request = (path: string) => new Request("http://localhost:3100" + path, { method: "POST", headers, body: "{}" });
  assert.equal((await match(request("/api/candidates/match"))).status, 403);
  assert.equal((await logout(request("/api/auth/logout"))).status, 403);
  assert.equal((await sessionStatus(new Request(origin + "/api/auth/session", { headers: { Cookie: session } }))).status, 200);
  const valid = csrfCookie.split(";")[0].split("=")[1];
  const loggedOut = await logout(new Request("http://localhost:3100/api/auth/logout", { method: "POST",
    headers: { ...headers, "X-CSRF-Token": valid } }));
  assert.equal(loggedOut.status, 200);
  assert.ok(loggedOut.headers.getSetCookie().every((value) => /Max-Age=0/.test(value)));
});

test("cookies, borne de session et expiration JWT côté serveur", async () => {
  const environment = process.env as unknown as { NODE_ENV: string | undefined };
  const originalMode = environment.NODE_ENV;
  environment.NODE_ENV = "production";
  const originalSecret = process.env.SESSION_SECRET;
  process.env.SESSION_SECRET = "short-test-key";
  try {
    assert.throws(() => createSession("opaque-test-token", 7200), /32 octets/);
  } finally {
    process.env.SESSION_SECRET = "synthetic-session-key-at-least-32-bytes";
  }
  try {
    const values = createSession("opaque-test-token", 7200);
    assert.match(values[0], /HttpOnly/);
    assert.match(values[0], /Secure/);
    assert.match(values[0], /SameSite=Lax/);
    assert.match(values[0], /Max-Age=3600/);
    assert.doesNotMatch(values[1], /HttpOnly/);
    assert.match(values[1], /Secure/);
    assert.match(values[1], /SameSite=Lax/);
  } finally {
    environment.NODE_ENV = originalMode;
    if (originalSecret === undefined) delete process.env.SESSION_SECRET;
    else process.env.SESSION_SECRET = originalSecret;
  }
  const now = Date.now();
  const token = `e30.${Buffer.from(JSON.stringify({ exp: Math.floor(now / 1000) + 40 })).toString("base64url")}.c2ln`;
  const session = createSession(token, 3600)[0].split(";")[0];
  assert.ok(readSession(new Request(origin + "/api/auth/session", { headers: { Cookie: session } })));
  const clock = Date.now;
  Date.now = () => now + 36_000;
  try { assert.equal(readSession(new Request(origin + "/api/auth/session", { headers: { Cookie: session } })), null); }
  finally { Date.now = clock; }
  assert.throws(() => createSession(`e30.${Buffer.from(JSON.stringify({ exp: Math.floor(now / 1000) - 1 })).toString("base64url")}.c2ln`, 3600));
});

test("hôtes publics autorisés exacts et transmission de Retry-After", async () => {
  process.env.NEXT_ALLOWED_HOSTS = "127.0.0.1:3100";
  let calls = 0;
  globalThis.fetch = (async () => { calls++; return Response.json({ error: "rate limited" },
    { status: 429, headers: { "Retry-After": "42" } }); }) as typeof fetch;
  const allowed = new Request("http://localhost:3100/api/auth/login", { method: "POST",
    headers: { Host: "127.0.0.1:3100", Origin: origin, "Content-Type": "application/json" },
    body: JSON.stringify({ username: "conseiller", password: "secret-long" }) });
  const limited = await login(allowed);
  assert.equal(limited.status, 429);
  assert.deepEqual(await limited.json(), { error: "Trop de tentatives de connexion. Réessayez plus tard." });
  assert.equal(limited.headers.get("Retry-After"), "42");
  assert.equal(calls, 1);
  const rejected = new Request("http://localhost:3100/api/auth/login", { method: "POST",
    headers: { Host: "localhost:3100", Origin: "http://localhost:3100" }, body: "{}" });
  assert.equal((await login(rejected)).status, 403);
  assert.equal(calls, 1);
  const [sessionCookie] = createSession("private-token", 3600);
  const session = sessionCookie.split(";")[0];
  assert.equal((await candidates(new Request("http://localhost:3100/api/candidates",
    { headers: { Host: "localhost:3100", Cookie: session } }))).status, 401);
  assert.equal((await candidates(new Request(origin + "/api/candidates", { headers: { Cookie: session } }))).headers.get("Retry-After"), "42");
  assert.equal(calls, 2);
});

test("le proxy ne transmet aucun détail interne d'un 5xx", async () => {
  const session = createSession("private-test-token", 3600)[0].split(";")[0];
  globalThis.fetch = (async () => Response.json(
    { error: "internal diagnostic test-marker", trace: "test-stack" }, { status: 500 },
  )) as typeof fetch;
  const result = await candidates(new Request(origin + "/api/candidates", {
    headers: { Cookie: session },
  }));
  assert.equal(result.status, 500);
  assert.equal(result.headers.get("Cache-Control"), "no-store");
  assert.deepEqual(await result.json(), { error: "Backend indisponible." });
});
