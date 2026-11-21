import assert from "node:assert/strict";
import { afterEach, test } from "node:test";
import { CandidateApiError } from "../src/services/candidates-api";
import { matchCandidates } from "../src/services/candidates-match-api";
import { POST } from "../src/app/api/candidates/match/route";
import { createSession } from "../src/services/backend-session";

const originalFetch = globalThis.fetch;
afterEach(() => { globalThis.fetch = originalFetch; delete process.env.SPRING_BOOT_URL; });

test("client et proxy transmettent critères, pagination et détail du score", async () => {
  process.env.SPRING_BOOT_URL = "http://localhost:18080";
  const request = { query: "Développeuse Java à Fès", requiredSkills: ["Java"], preferredSkills: ["Spring Boot"],
    preferredCity: null, minExperienceMonths: 12, page: 0, size: 10 };
  const [sessionCookie, csrfCookie] = createSession("test-jwt", 3600);
  const cookies = `${sessionCookie.split(";")[0]}; ${csrfCookie.split(";")[0]}`;
  const csrf = csrfCookie.split(";")[0].split("=")[1];
  const page = { content: [{ id: 7, name: "Salma", city: "Rabat", score: .91,
    subScores: { semantic: .85, experience: 1, city: 1, preferredSkills: 1 },
    appliedWeights: { semantic: .6, experience: .2, city: .1, preferredSkills: .1 },
    matchingSkills: ["Java"], missingPreferredSkills: [], documentedExperienceMonths: 38,
    explanations: ["Compétence Java attestée"] }], page: 1, size: 5, totalElements: 6, totalPages: 2 };
  globalThis.fetch = (async (url: string, init?: RequestInit) => {
    assert.equal(String(url), "http://localhost:18080/api/candidates/match");
    assert.equal(init?.method, "POST");
    assert.equal(init?.body, JSON.stringify(request));
    assert.equal(new Headers(init?.headers).get("Authorization"), "Bearer test-jwt");
    return Response.json(page);
  }) as typeof fetch;
  const local = (async (url: string, init?: RequestInit) => {
    assert.equal(url, "/api/candidates/match");
    return POST(new Request("http://localhost" + url, { ...init, headers: { ...init?.headers, Cookie: cookies, Origin: "http://localhost", "X-CSRF-Token": csrf } }));
  }) as typeof fetch;
  assert.deepEqual(await matchCandidates(request, local), page);
});

test("erreurs HTTP, délai et indisponibilité restent distincts", async () => {
  const [sessionCookie, csrfCookie] = createSession("test-jwt", 3600);
  const cookies = `${sessionCookie.split(";")[0]}; ${csrfCookie.split(";")[0]}`;
  const csrf = csrfCookie.split(";")[0].split("=")[1];
  globalThis.fetch = (async () => Response.json({ error: "Critère invalide" }, { status: 400 })) as typeof fetch;
  const local = (async () => POST(new Request("http://localhost/api/candidates/match", { method: "POST", body: "{}",
    headers: { Cookie: cookies, Origin: "http://localhost", "X-CSRF-Token": csrf } }))) as typeof fetch;
  await assert.rejects(matchCandidates({}, local), (error: unknown) => error instanceof CandidateApiError && error.status === 400 && error.message === "Critère invalide");
  globalThis.fetch = (async () => { throw new DOMException("Timeout", "TimeoutError"); }) as typeof fetch;
  await assert.rejects(matchCandidates({}, local), (error: unknown) => error instanceof CandidateApiError && error.status === 504);
  globalThis.fetch = (async () => { throw new Error("offline"); }) as typeof fetch;
  await assert.rejects(matchCandidates({}, local), (error: unknown) => error instanceof CandidateApiError && error.status === 503);
});
