import assert from "node:assert/strict";
import { afterEach, test } from "node:test";
import { CandidateApiError, getCandidate, getCandidates, toCareerEvents, type CandidateProfile } from "../src/services/candidates-api";
import { GET as listRoute } from "../src/app/api/candidates/route";
import { GET as detailRoute } from "../src/app/api/candidates/[id]/route";
import { createSession } from "../src/services/backend-session";

const originalFetch = globalThis.fetch;
afterEach(() => { globalThis.fetch = originalFetch; delete process.env.SPRING_BOOT_URL; });

test("client typé conserve la pagination et les erreurs HTTP", async () => {
  const calls: string[] = [];
  const fetcher = (async (url: string) => {
    calls.push(url);
    return Response.json({ content: [{ id: 7, name: "Salma", city: "Rabat", eventCount: 2 }], page: 1, size: 5, totalElements: 6, totalPages: 2 });
  }) as typeof fetch;
  const page = await getCandidates(1, 5, fetcher);
  assert.equal(calls[0], "/api/candidates?page=1&size=5");
  assert.equal(page.content[0].eventCount, 2);
  assert.equal(page.totalPages, 2);
  await assert.rejects(getCandidate(7, (async () => new Response(null, { status: 404 })) as typeof fetch),
    (error: unknown) => error instanceof CandidateApiError && error.status === 404);
});

test("proxy serveur transmet les réponses et traite l'indisponibilité", async () => {
  const session = createSession("test-jwt", 3600)[0].split(";")[0];
  process.env.SPRING_BOOT_URL = "http://localhost:18080";
  globalThis.fetch = (async (url: string) => {
    assert.equal(String(url), "http://localhost:18080/api/candidates?page=2&size=3");
    return Response.json({ content: [], page: 2, size: 3, totalElements: 0, totalPages: 0 });
  }) as typeof fetch;
  assert.equal((await listRoute(new Request("http://localhost/api/candidates?page=2&size=3", { headers: { Cookie: session } }))).status, 200);
  globalThis.fetch = (async () => new Response(null, { status: 404 })) as typeof fetch;
  assert.equal((await detailRoute(new Request("http://localhost/api/candidates/9", { headers: { Cookie: session } }), { params: Promise.resolve({ id: "9" }) })).status, 404);
  globalThis.fetch = (async () => { throw new Error("offline"); }) as typeof fetch;
  assert.equal((await listRoute(new Request("http://localhost/api/candidates", { headers: { Cookie: session } }))).status, 503);
});

test("adaptateur conserve dates partielles, preuves et événements simultanés", () => {
  const event = { type: "PROJECT" as const, title: "Projet", organization: null, startDate: "2024-06", endDate: null,
    description: "Description", evidence: "Source PDF", sourcePage: 2, sourceBlock: 7 };
  const profile: CandidateProfile = { id: 7, name: null, email: null, phone: null, city: null,
    identitySources: [], skills: [{ name: "Java", evidence: "Java", sourcePage: 1, sourceBlock: 1 }],
    events: [event, { ...event, title: "Projet simultané" }, { ...event, startDate: null }] };
  const adapted = toCareerEvents(profile);
  assert.equal(adapted.length, 3);
  assert.equal(adapted[0].start, "2024-06");
  assert.equal(adapted[1].start, "2024-06");
  assert.equal(adapted[2].start, "");
  assert.equal(adapted[0].evidence?.text, "Source PDF");
  assert.equal(profile.skills[0].name, "Java");
});
