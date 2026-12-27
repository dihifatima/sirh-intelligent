import { csrfHeaders, notifySessionExpired } from "./conseiller-auth-api";
import { isExtractionV2, type ExtractionV2 } from "./extraction-v2-types";

export type CvJobStatus = "PENDING" | "RUNNING" | "SUCCEEDED" | "FAILED";
export interface CvJob {
  jobId: string;
  status: CvJobStatus;
  candidateId: number | null;
  error: string | null;
  result: ExtractionV2 | null;
  alreadyImported?: boolean;
}
export type CvSubmission =
  | { kind: "job"; jobId: string; alreadyProcessing: boolean }
  | { kind: "existing"; candidateId: number };

export class CvJobApiError extends Error {
  constructor(
    public readonly status: number,
    message: string,
  ) {
    super(message);
  }
}

async function responseJson(response: Response): Promise<Record<string, unknown>> {
  let body: Record<string, unknown>;
  try {
    body = (await response.json()) as Record<string, unknown>;
  } catch {
    throw new CvJobApiError(502, "Réponse du serveur invalide.");
  }
  if (!response.ok) {
    if (response.status === 401) notifySessionExpired();
    throw new CvJobApiError(
      response.status,
      typeof body.error === "string" ? body.error : `Erreur HTTP ${response.status}.`,
    );
  }
  return body;
}

export async function submitCvJob(
  file: File,
  signal?: AbortSignal,
  fetcher: typeof fetch = fetch,
): Promise<CvSubmission> {
  if (!file.name.toLowerCase().endsWith(".pdf") || (file.type && file.type !== "application/pdf"))
    throw new CvJobApiError(415, "Choisissez un fichier PDF.");
  if (file.size > 10 * 1024 * 1024) throw new CvJobApiError(413, "Le PDF dépasse 10 Mo.");
  if (new TextDecoder().decode(await file.slice(0, 5).arrayBuffer()) !== "%PDF-")
    throw new CvJobApiError(400, "Signature PDF invalide.");
  const form = new FormData();
  form.append("file", file);
  const body = await responseJson(
    await fetcher("/api/cv/jobs", {
      method: "POST",
      body: form,
      signal,
      cache: "no-store",
      headers: csrfHeaders(),
    }),
  );
  if (body.alreadyImported === true) {
    if (!Number.isSafeInteger(body.candidateId) || (body.candidateId as number) < 1)
      throw new CvJobApiError(502, "Identifiant du candidat existant invalide.");
    return { kind: "existing", candidateId: body.candidateId as number };
  }
  if (typeof body.jobId !== "string") throw new CvJobApiError(502, "Identifiant du job absent.");
  return { kind: "job", jobId: body.jobId, alreadyProcessing: body.alreadyProcessing === true };
}

export async function getCvJob(
  id: string,
  signal?: AbortSignal,
  fetcher: typeof fetch = fetch,
): Promise<CvJob> {
  const body = await responseJson(
    await fetcher(`/api/cv/jobs/${encodeURIComponent(id)}`, { signal, cache: "no-store" }),
  );
  if (body.jobId !== id || !["PENDING", "RUNNING", "SUCCEEDED", "FAILED"].includes(String(body.status)))
    throw new CvJobApiError(502, "Statut du job invalide.");
  return {
    jobId: body.jobId,
    status: body.status as CvJobStatus,
    candidateId: typeof body.candidateId === "number" ? body.candidateId : null,
    error: typeof body.error === "string" ? body.error : null,
    result: isExtractionV2(body.result) ? body.result : null,
    ...(body.alreadyImported === true ? { alreadyImported: true } : {}),
  };
}
