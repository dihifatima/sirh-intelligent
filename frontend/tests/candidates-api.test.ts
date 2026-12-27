import assert from "node:assert/strict";
import { afterEach, test } from "node:test";
import {
  CandidateApiError,
  getCandidate,
  getCandidates,
  toCareerEvents,
  type CandidateProfile,
} from "../src/services/candidates-api";
import type { ExtractionV2 } from "../src/services/extraction-v2-types";
import { GET as listRoute } from "../src/app/api/candidates/route";
import { GET as detailRoute } from "../src/app/api/candidates/[id]/route";
import { createSession } from "../src/services/backend-session";

const originalFetch = globalThis.fetch;
afterEach(() => {

  globalThis.fetch = originalFetch;
  delete process.env.SPRING_BOOT_URL;
});

test("client typé conserve la pagination et les erreurs HTTP", async () => {
  const calls: string[] = [];
  const fetcher = (async (url: string) => {
    calls.push(url);
    return Response.json({
      content: [{ id: 7, name: "Salma", city: "Rabat", eventCount: 2 }],
      page: 1,
      size: 5,
      totalElements: 6,
      totalPages: 2,
    });
  }) as typeof fetch;

  const page = await getCandidates(1, 5, fetcher);
  assert.equal(calls[0], "/api/candidates?page=1&size=5");
  assert.equal(page.content[0].eventCount, 2);
  assert.equal(page.totalPages, 2);
  await assert.rejects(
      getCandidate(7, (async () => new Response(null, { status: 404 })) as typeof fetch),
      (error: unknown) => error instanceof CandidateApiError && error.status === 404,
  );
});

test("proxy serveur transmet les réponses et traite l'indisponibilité", async () => {
  const session = createSession("test-jwt", 3600)[0].split(";")[0];
  process.env.SPRING_BOOT_URL = "http://localhost:18080";
  globalThis.fetch = (async (url: string) => {
    assert.equal(String(url), "http://localhost:18080/api/candidates?page=2&size=3");
    return Response.json({ content: [], page: 2, size: 3, totalElements: 0, totalPages: 0 });

  }) as typeof fetch;
  assert.equal(
      (
          await listRoute(
              new Request("http://localhost/api/candidates?page=2&size=3", { headers: { Cookie: session } }),
          )
      ).status,
      200,
  );
  globalThis.fetch = (async () => new Response(null, { status: 404 })) as typeof fetch;
  assert.equal(
      (
          await detailRoute(
              new Request("http://localhost/api/candidates/9", { headers: { Cookie: session } }),
              { params: Promise.resolve({ id: "9" }) },
          )

      ).status,
      404,
  );
  globalThis.fetch = (async () => {
    throw new Error("offline");
  }) as typeof fetch;
  assert.equal(
      (await listRoute(new Request("http://localhost/api/candidates", { headers: { Cookie: session } }))).status,
      503,
  );
});

test("adaptateur projette extraction_v2 avec dates en cours, technologies et preuves", () => {
  const v2: ExtractionV2 = {
    schema_version: "cv_v2.1",
    model: "deepseek/deepseek-v4.1-flash-1214",

    draft: {
      name: { text: "Youssef", block_id: 1 },
      email: null,
      phone: null,
      residence_city: null,
      residence_country: null,
      declared_titles: [],
      identity_block_ids: [1],
      sections: [
        {
          kind: "experience",
          block_ids: [10, 11],
          experience: {
            company: { text: "Acme", block_id: 10 },
            position: { text: "Développeur Backend", block_id: 10 },
            employment_type_raw: { text: "CDI", block_id: 10 },

            work_city: { text: "Marrakech", block_id: 10 },
            start_raw: { text: "Janvier 2024", block_id: 10 },
            end_raw: { text: "Présent", block_id: 10 },
            technologies: [{ text: "Spring Boot", block_id: 11 }],
            responsibilities: [{ text: "Conception d'API REST", block_id: 11 }],
          },
          project: null,
          declared_skills: [],
          languages: [],
          education: [],
          certifications: [],
        },
      ],
    },
    normalized: {
      version: "1",

      rules_version: "1",
      titles: [],
      residence: null,
      experiences: [
        {
          id: "exp_s0",
          section_index: 0,
          company_ref: { json_pointer: "/sections/0/experience/company", block_id: 10 },
          position_ref: { json_pointer: "/sections/0/experience/position", block_id: 10 },
          work_city_key: "marrakech",
          work_city_display: "Marrakech",
          work_city_ref: null,
          relationship: "employment",
          contract_type: "cdi",
          employment_type_ref: null,
          date_range: {

            start: { state: "exact", value: "2024-01", precision: "month", evidence_ref: null },
            end: { state: "ongoing", value: null, precision: null, evidence_ref: null },
            status: "ongoing",
            issue_codes: [],
          },
          work_schedule: null,
          skill_keys: ["spring boot"],
          skill_refs: [{ json_pointer: "/sections/0/experience/technologies/0", block_id: 11 }],
          responsibility_refs: [
            { json_pointer: "/sections/0/experience/responsibilities/0", block_id: 11 },
          ],
        },
      ],
      projects: [],
      skills: [],
      languages: [],

      education: [],
      certifications: [],
      issues: [],
    },
  };
  const profile: CandidateProfile = {
    id: 7,
    name: "Youssef",
    email: null,
    phone: null,
    city: null,
    identitySources: [],
    skills: [],
    events: [],
    analysis: v2,
  };

  const adapted = toCareerEvents(profile);
  assert.equal(adapted.length, 1);
  assert.equal(adapted[0].kind, "employment");
  assert.equal(adapted[0].title, "Développeur Backend");
  assert.equal(adapted[0].organization, "Acme");
  assert.equal(adapted[0].start, "2024-01");
  assert.equal(adapted[0].end, "");
  assert.equal(adapted[0].ongoing, true);
  assert.deepEqual(adapted[0].skills, ["Spring Boot"]);
  assert.equal(adapted[0].evidence?.text, "Développeur Backend");

  v2.block_pages = { "20": [2], "21": [3] };
  v2.draft.sections.push({
    kind: "education", block_ids: [20, 21], experience: null, project: null,
    declared_skills: [], languages: [], certifications: [],
    education: [
      { qualification: null, institution: { text: "Institut QA", block_id: 20 },
        dates_raw: { text: "2020 - 2022", block_id: 20 } },
      { qualification: { text: "Master QA", block_id: 21 }, institution: null, dates_raw: null },
    ],
  });
  v2.normalized.education.push(
    { id: "edu_s1_0", section_index: 1, qualification_label: null, qualification_ref: null,
      institution_ref: { json_pointer: "/sections/1/education/0/institution", block_id: 20 },
      dates_ref: { json_pointer: "/sections/1/education/0/dates_raw", block_id: 20 } },
    { id: "edu_s1_1", section_index: 1, qualification_label: "Master QA",
      qualification_ref: { json_pointer: "/sections/1/education/1/qualification", block_id: 21 },
      institution_ref: null, dates_ref: null },
  );
  const education = toCareerEvents(profile).filter(event => event.kind === "education");
  assert.deepEqual(education.map(({ title, start, end, evidence }) => [title, start, end, evidence?.page]), [
    ["Institut QA", "2020", "2022", 2],
    ["Master QA", "", "", 3],
  ]);
});
