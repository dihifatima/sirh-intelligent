import { CandidateApiError } from "./candidates-api";
import { csrfHeaders, notifySessionExpired } from "./conseiller-auth-api";

export interface EnrichmentRun {
  id: number;
  status: "QUEUED" | "RUNNING" | "SUCCEEDED" | "FAILED";
  provider: string;
  query: string | null;
  location: string | null;
  requestedProfiles: number;
  foundProfiles: number | null;
  importedProfiles: number | null;
  duplicateProfiles: number | null;
  skippedProfiles: number | null;
  missingIdentityProfiles?: number | null;
  missingEmailProfiles?: number | null;
  invalidProfiles?: number | null;
  failedProfiles?: number | null;
  notProcessedProfiles?: number | null;
  costUsd: number | null;
  apifyRunId: string | null;
  error: string | null;
  startedAt: string;
  finishedAt: string | null;
}

export interface EnrichmentRequest {
  query: string;
  location?: string;
  currentJobTitle?: string;
  maxProfiles?: number;
}

async function readJson<T>(response: Response): Promise<T> {
  if (response.status === 401) notifySessionExpired();
  if (!response.ok) {
    const body = await response.json().catch(() => ({}) as { error?: string });
    throw new CandidateApiError(response.status, body.error || "Enrichissement indisponible.");
  }
  return response.json() as Promise<T>;
}

export async function startEnrichment(request: EnrichmentRequest, fetcher: typeof fetch = fetch) {
  let response: Response;
  try {
    response = await fetcher("/api/enrichment/runs", {
      method: "POST",
      cache: "no-store",
      headers: { "Content-Type": "application/json", Accept: "application/json", ...csrfHeaders() },
      body: JSON.stringify(request),
    });
  } catch {
    throw new CandidateApiError(503, "Enrichissement indisponible.");
  }
  return readJson<{ runId: number }>(response);
}

export async function replayEnrichmentRun(id: number, fetcher: typeof fetch = fetch) {
  let response: Response;
  try {
    response = await fetcher(`/api/enrichment/runs/${id}/replay`, {
      method: "POST",
      cache: "no-store",
      headers: { Accept: "application/json", ...csrfHeaders() },
    });
  } catch {
    throw new CandidateApiError(503, "Enrichissement indisponible.");
  }
  return readJson<{ runId: number }>(response);
}

export async function replayApifyRun(apifyRunId: string, fetcher: typeof fetch = fetch) {
  let response: Response;
  try {
    response = await fetcher("/api/enrichment/runs/replay", {
      method: "POST",
      cache: "no-store",
      headers: { "Content-Type": "application/json", Accept: "application/json", ...csrfHeaders() },
      body: JSON.stringify({ apifyRunId }),
    });
  } catch {
    throw new CandidateApiError(503, "Enrichissement indisponible.");
  }
  return readJson<{ runId: number }>(response);
}

export async function getEnrichmentRun(id: number, fetcher: typeof fetch = fetch) {
  let response: Response;
  try {
    response = await fetcher(`/api/enrichment/runs/${id}`, { cache: "no-store" });
  } catch {
    throw new CandidateApiError(503, "Enrichissement indisponible.");
  }
  return readJson<EnrichmentRun>(response);
}

export async function listEnrichmentRuns(fetcher: typeof fetch = fetch) {
  let response: Response;
  try {
    response = await fetcher("/api/enrichment/runs", { cache: "no-store" });
  } catch {
    throw new CandidateApiError(503, "Enrichissement indisponible.");
  }
  return readJson<EnrichmentRun[]>(response);
}

export async function getEnrichmentLimits(fetcher: typeof fetch = fetch) {
  const body = await readJson<{ maxProfiles: number }>(
    await fetcher("/api/enrichment/limits", { cache: "no-store" }),
  );
  if (!Number.isInteger(body.maxProfiles) || body.maxProfiles < 1 || body.maxProfiles > 350) {
    throw new CandidateApiError(502, "Limite de collecte invalide.");
  }
  return body;
}
