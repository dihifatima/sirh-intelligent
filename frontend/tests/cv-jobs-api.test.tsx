import "./setup-dom";
import assert from "node:assert/strict";
import { afterEach, test } from "node:test";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { AppRouterContext } from "next/dist/shared/lib/app-router-context.shared-runtime";
import { ApiImportCVPage } from "../src/features/import-cv-api";
import { CvJobApiError, getCvJob, submitCvJob } from "../src/services/cv-jobs-api";
import type { ExtractionV2 } from "../src/services/extraction-v2-types";
import { POST } from "../src/app/api/cv/jobs/route";
import { GET } from "../src/app/api/cv/jobs/[id]/route";
import { createSession } from "../src/services/backend-session";

const originalFetch = globalThis.fetch;
const id = "123e4567-e89b-42d3-a456-426614174000";
afterEach(() => {
  cleanup();
  globalThis.fetch = originalFetch;
  delete process.env.SPRING_BOOT_URL;
});
const pdf = () => new window.File(["%PDF-1.4 test"], "cv.pdf", { type: "application/pdf" });

const sampleExtractionV2: ExtractionV2 = {
  schema_version: "cv_v2.1",
  model: "deepseek/deepseek-v4.1-flash-1214",
  prompt_version: "2026-12-25.v1",
  draft: {
    name: { text: "Youssef Ghafir", block_id: 1 },
    email: { text: "youssef@example.com", block_id: 2 },
    phone: { text: "+212 6 00 00 00 00", block_id: 2 },
    residence_city: { text: "Marrakech", block_id: 3 },
    residence_country: { text: "Maroc", block_id: 3 },
    declared_titles: [{ text: "Développeur Full Stack", block_id: 4 }],
    identity_block_ids: [1, 2, 3, 4],
    sections: [],
  },
  normalized: {
    normalization_version: "1",
    rules_version: "1",
    residence: {
      city_key: "marrakech",
      city_display: "Marrakech",
      country_key: "maroc",
      country_display: "Maroc",
      city_ref: { json_pointer: "/residence_city", block_id: 3 },
      country_ref: { json_pointer: "/residence_country", block_id: 3 },
    },
    experiences: [
      {
        id: "exp_s1",
        section_index: 0,
        company_ref: { json_pointer: "/sections/0/experience/company", block_id: 10 },
        position_ref: { json_pointer: "/sections/0/experience/position", block_id: 10 },
        work_city_key: "casablanca",
        work_city_display: "Casablanca",
        work_city_ref: null,
        relationship: "employment",
        contract_type: "cdi",
        employment_type_ref: null,
        date_range: {
          start: { raw_ref: null, precision: "year_month", value: "2024-01" },
          end: { raw_ref: null, state: "ongoing", precision: "ongoing", value: null },
          status: "ongoing",
          issues: [],
        },
        block_ids: [10],
      },
    ],
    projects: [],
    skills: [
      {
        canonical_key: "spring_boot",
        display_name: "Spring Boot",
        known_alias: true,
        contexts: ["declared_skill", "employment"],
        occurrences: [
          {
            canonical_key: "spring_boot",
            display_name: "Spring Boot",
            known_alias: true,
            context: "employment",
            activity_id: "exp_s1",
            claim_flag: "none",
            evidence_ref: { json_pointer: "/sections/0/experience/technologies/0", block_id: 11 },
          },
        ],
        needs_review: false,
      },
    ],
    languages: [
      {
        code: "fr",
        display_name: "Français",
        cefr_levels: ["C1"],
        descriptive_levels: ["Courant"],
        has_conflict: false,
        occurrences: [],
      },
    ],
    education: [],
    certifications: [],
    issues: [{ code: "missing_end_date", record_id: "exp_s1", evidence_ref: null }],
  },
};

test("proxy et client : PDF multipart, jobId, statuts et erreurs HTTP", async () => {
  const [sessionCookie, csrfCookie] = createSession("test-jwt", 3600);
  const cookies = `${sessionCookie.split(";")[0]}; ${csrfCookie.split(";")[0]}`;
  const csrf = csrfCookie.split(";")[0].split("=")[1];
  process.env.SPRING_BOOT_URL = "http://localhost:18080";
  globalThis.fetch = (async (url: string, options?: RequestInit) => {
    if (String(url).endsWith("/api/cv/jobs")) {
      assert.equal(options?.method, "POST");
      assert.ok(options?.body instanceof FormData);
      return Response.json({ jobId: id }, { status: 202 });
    }
    assert.ok(String(url).endsWith(`/api/cv/jobs/${id}`));
    return Response.json({ jobId: id, status: "RUNNING", candidateId: null, error: null, result: null });
  }) as typeof fetch;
  const request = uploadRequest("%PDF-1.4 test", { Cookie: cookies, Origin: "http://localhost", "X-CSRF-Token": csrf });
  const posted = await POST(request);
  assert.equal(posted.status, 202, await posted.text());
  assert.equal(
    (
      await GET(new Request(`http://localhost/api/cv/jobs/${id}`, { headers: { Cookie: cookies } }), {
        params: Promise.resolve({ id }),
      })
    ).status,
    200,
  );
  assert.deepEqual(
    await submitCvJob(
      pdf(),
      undefined,
      (async () => Response.json({ jobId: id, alreadyProcessing: false }, { status: 202 })) as typeof fetch,
    ),
    { kind: "job", jobId: id, alreadyProcessing: false },
  );
  assert.deepEqual(
    await submitCvJob(
      pdf(),
      undefined,
      (async () => Response.json({ jobId: id, alreadyProcessing: true }, { status: 202 })) as typeof fetch,
    ),
    { kind: "job", jobId: id, alreadyProcessing: true },
  );
  assert.deepEqual(
    await submitCvJob(
      pdf(),
      undefined,
      (async () => Response.json({ candidateId: 42, alreadyImported: true })) as typeof fetch,
    ),
    { kind: "existing", candidateId: 42 },
  );
  for (const status of ["PENDING", "RUNNING", "SUCCEEDED", "FAILED"]) {
    const job = await getCvJob(
      id,
      undefined,
      (async () =>
        Response.json({
          jobId: id,
          status,
          candidateId: status === "SUCCEEDED" ? 42 : null,
          error: null,
          result: status === "SUCCEEDED" ? sampleExtractionV2 : null,
        })) as typeof fetch,
    );
    assert.equal(job.status, status);
    if (status === "SUCCEEDED") {
      assert.equal(job.result?.schema_version, "cv_v2.1");
    }
  }
  await assert.rejects(
    submitCvJob(new window.File(["bad"], "cv.txt")),
    (error: unknown) => error instanceof CvJobApiError && error.status === 415,
  );
  await assert.rejects(
    submitCvJob(new window.File([new Uint8Array(10 * 1024 * 1024 + 1)], "cv.pdf", { type: "application/pdf" })),
    (error: unknown) => error instanceof CvJobApiError && error.status === 413,
  );
  await assert.rejects(
    getCvJob(id, undefined, (async () => Response.json({ error: "Job introuvable" }, { status: 404 })) as typeof fetch),
    (error: unknown) => error instanceof CvJobApiError && error.status === 404,
  );
});

function uploadRequest(content: string, headers: Record<string, string> = {}, declaredLength?: number): Request {
  const boundary = "sirh-test-boundary";
  const body = `--${boundary}\r\nContent-Disposition: form-data; name="file"; filename="cv.pdf"\r\nContent-Type: application/pdf\r\n\r\n${content}\r\n--${boundary}--\r\n`;
  return new Request("http://localhost/api/cv/jobs", {
    method: "POST",
    body,
    headers: {
      "Content-Type": `multipart/form-data; boundary=${boundary}`,
      ...headers,
      ...(declaredLength === undefined ? {} : { "Content-Length": String(declaredLength) }),
    },
  });
}

test("proxy PDF : authentification et CSRF précèdent toute lecture du corps", async () => {
  const [sessionCookie, csrfCookie] = createSession("test-jwt", 3600);
  const cookie = `${sessionCookie.split(";")[0]}; ${csrfCookie.split(";")[0]}`;
  const csrf = csrfCookie.split(";")[0].split("=")[1];
  const unauthenticated = uploadRequest("%PDF-1.4", { Origin: "http://localhost" });
  assert.equal((await POST(unauthenticated)).status, 401);
  assert.equal(unauthenticated.bodyUsed, false);
  const invalidCsrf = uploadRequest("%PDF-1.4", { Cookie: cookie, Origin: "http://localhost", "X-CSRF-Token": "invalid" });
  assert.equal((await POST(invalidCsrf)).status, 403);
  assert.equal(invalidCsrf.bodyUsed, false);
  const foreignOrigin = uploadRequest("%PDF-1.4", { Cookie: cookie, Origin: "http://evil.example", "X-CSRF-Token": csrf });
  assert.equal((await POST(foreignOrigin)).status, 403);
  assert.equal(foreignOrigin.bodyUsed, false);
});

test("proxy PDF : longueurs absentes ou fausses, PDF corrompu et échec backend", async () => {
  const [sessionCookie, csrfCookie] = createSession("test-jwt", 3600);
  const headers = {
    Cookie: `${sessionCookie.split(";")[0]}; ${csrfCookie.split(";")[0]}`,
    Origin: "http://localhost",
    "X-CSRF-Token": csrfCookie.split(";")[0].split("=")[1],
  };
  let forwarded = 0;
  globalThis.fetch = (async () => {
    forwarded++;
    return Response.json({ jobId: id }, { status: 202 });
  }) as typeof fetch;
  assert.equal((await POST(uploadRequest("%PDF-1.4 test", headers))).status, 202);
  assert.equal((await POST(uploadRequest("%PDF-1.4 test", headers, 1))).status, 202);
  assert.equal((await POST(uploadRequest("invalid", headers))).status, 400);
  assert.equal(forwarded, 2);
  assert.equal((await POST(uploadRequest("%PDF-" + "x".repeat(10 * 1024 * 1024), headers, 1))).status, 413);
  assert.equal((await POST(uploadRequest("%PDF-", headers, 12 * 1024 * 1024))).status, 413);
  const boundary = "sirh-large-multipart";
  const largeMultipart = `--${boundary}\r\nContent-Disposition: form-data; name="file"; filename="cv.pdf"\r\nContent-Type: application/pdf\r\n\r\n%PDF-1.4\r\n--${boundary}\r\nContent-Disposition: form-data; name="padding"\r\n\r\n${"x".repeat(11 * 1024 * 1024)}\r\n--${boundary}--\r\n`;
  const streamLimited = new Request("http://localhost/api/cv/jobs", {
    method: "POST",
    body: largeMultipart,
    headers: { ...headers, "Content-Type": `multipart/form-data; boundary=${boundary}`, "Content-Length": "1" },
  });
  assert.equal((await POST(streamLimited)).status, 413);
  globalThis.fetch = (async () => {
    throw new Error("private CV data");
  }) as typeof fetch;
  const unavailable = await POST(uploadRequest("%PDF-1.4 test", headers));
  assert.equal(unavailable.status, 503);
  assert.doesNotMatch(await unavailable.text(), /private CV data/);
});

test("page API : réussite V2 affiche la carte de résumé et le lien vers la fiche candidat", async () => {
  const destinations: string[] = [];
  globalThis.fetch = (async (url: string) =>
    String(url) === "/api/cv/jobs"
      ? Response.json({ jobId: id }, { status: 202 })
      : Response.json({
          jobId: id,
          status: "SUCCEEDED",
          candidateId: 42,
          error: null,
          result: sampleExtractionV2,
        })) as typeof fetch;
  render(
    <AppRouterContext.Provider
      value={{
        back() {},
        forward() {},
        refresh() {},
        bfcacheId: "cv-api-test",
        push(path) {
          destinations.push(path);
        },
        replace() {},
        prefetch() {},
      }}
    >
      <ApiImportCVPage />
    </AppRouterContext.Provider>,
  );
  assert.equal(document.querySelectorAll('.api-import-upload input[type="file"]').length, 1);
  const input = screen.getByLabelText("Choisir un CV PDF") as HTMLInputElement;
  fireEvent.change(input, { target: { files: [pdf()] } });
  fireEvent.click(screen.getByRole("button", { name: /Importer le CV/ }));
  await screen.findByText("Youssef Ghafir");
  assert.ok(screen.getByText(/Marrakech, Maroc/));
  assert.ok(screen.getByText("Développeur Full Stack"));
  assert.ok(screen.getByText("Spring Boot"));
  const link = screen.getByRole("link", { name: /Ouvrir la fiche candidat/ });
  assert.equal(link.getAttribute("href"), "/app/talents/42");
  assert.deepEqual(destinations, []);
});

test("page API : PDF déjà importé ouvre le candidat sans lancer de suivi", async () => {
  const destinations: string[] = [];
  let polls = 0;
  globalThis.fetch = (async (url: string) => {
    if (String(url) === "/api/cv/jobs") return Response.json({ candidateId: 42, alreadyImported: true });
    polls++;
    throw new Error("Aucun suivi requis pour un PDF déjà importé");
  }) as typeof fetch;
  render(
    <AppRouterContext.Provider
      value={{
        back() {},
        forward() {},
        refresh() {},
        bfcacheId: "cv-api-existing",
        push(path) {
          destinations.push(path);
        },
        replace() {},
        prefetch() {},
      }}
    >
      <ApiImportCVPage />
    </AppRouterContext.Provider>,
  );
  fireEvent.change(screen.getByLabelText("Choisir un CV PDF"), { target: { files: [pdf()] } });
  fireEvent.click(screen.getByRole("button", { name: /Importer le CV/ }));
  await waitFor(() => assert.deepEqual(destinations, ["/app/talents/42"]));
  assert.equal(polls, 0);
});

test("page API : PDF déjà en traitement suit le job existant", async () => {
  globalThis.fetch = (async (url: string) =>
    String(url) === "/api/cv/jobs"
      ? Response.json({ jobId: id, alreadyProcessing: true }, { status: 202 })
      : Response.json({ jobId: id, status: "PENDING", candidateId: null, error: null, result: null })) as typeof fetch;
  const view = render(
    <AppRouterContext.Provider
      value={{
        back() {},
        forward() {},
        refresh() {},
        bfcacheId: "cv-api-in-flight",
        push() {},
        replace() {},
        prefetch() {},
      }}
    >
      <ApiImportCVPage />
    </AppRouterContext.Provider>,
  );
  fireEvent.change(screen.getByLabelText("Choisir un CV PDF"), { target: { files: [pdf()] } });
  fireEvent.click(screen.getByRole("button", { name: /Importer le CV/ }));
  await screen.findByText("Ce PDF est déjà en cours d’analyse. Suivi du traitement existant.");
  view.unmount();
});

test("polling : un seul suivi actif et arrêt après démontage", async () => {
  let polls = 0;
  globalThis.fetch = (async (url: string) => {
    if (String(url) === "/api/cv/jobs") return Response.json({ jobId: id }, { status: 202 });
    polls++;
    return Response.json({ jobId: id, status: "PENDING", candidateId: null, error: null, result: null });
  }) as typeof fetch;
  const view = render(
    <AppRouterContext.Provider
      value={{
        back() {},
        forward() {},
        refresh() {},
        bfcacheId: "cv-api-poll",
        push() {},
        replace() {},
        prefetch() {},
      }}
    >
      <ApiImportCVPage />
    </AppRouterContext.Provider>,
  );
  fireEvent.change(screen.getByLabelText("Choisir un CV PDF"), { target: { files: [pdf()] } });
  fireEvent.click(screen.getByRole("button", { name: /Importer le CV/ }));
  await screen.findByText("CV en attente de traitement…");
  assert.equal(polls, 1);
  view.unmount();
  await new Promise((resolve) => setTimeout(resolve, 3100));
  assert.equal(polls, 1);
});

test("échec réseau du suivi : reprise du même job sans second import", async () => {
  let imports = 0;
  let polls = 0;
  const destinations: string[] = [];
  globalThis.fetch = (async (url: string) => {
    if (String(url) === "/api/cv/jobs") {
      imports++;
      return Response.json({ jobId: id }, { status: 202 });
    }
    polls++;
    if (polls === 1) throw new Error("réseau indisponible");
    return Response.json({ jobId: id, status: "SUCCEEDED", candidateId: 42, error: null, result: null });
  }) as typeof fetch;
  render(
    <AppRouterContext.Provider
      value={{
        back() {},
        forward() {},
        refresh() {},
        bfcacheId: "cv-api-retry",
        push(path) {
          destinations.push(path);
        },
        replace() {},
        prefetch() {},
      }}
    >
      <ApiImportCVPage />
    </AppRouterContext.Provider>,
  );
  fireEvent.change(screen.getByLabelText("Choisir un CV PDF"), { target: { files: [pdf()] } });
  fireEvent.click(screen.getByRole("button", { name: /Importer le CV/ }));
  fireEvent.click(await screen.findByRole("button", { name: "Reprendre le suivi" }));
  await waitFor(() => assert.deepEqual(destinations, ["/app/talents/42"]));
  assert.equal(imports, 1);
  assert.equal(polls, 2);
});
