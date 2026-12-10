import type { CareerEvent, CareerEventKind } from "@/lib/types";
import { notifySessionExpired } from "./conseiller-auth-api";

export type CandidateEventType = "EDUCATION" | "INTERNSHIP" | "EXPERIENCE" | "PROJECT" | "CERTIFICATION";
export interface CandidateSummary { id: number; name: string | null; city: string | null; eventCount: number }
export interface CandidatePage { content: CandidateSummary[]; page: number; size: number; totalElements: number; totalPages: number }
export interface SourceProof { evidence: string; sourcePage: number; sourceBlock: number }
export interface CandidateSkill extends SourceProof { name: string }
export interface CandidateIdentitySource extends SourceProof { fieldName: "FULL_NAME" | "EMAIL" | "PHONE" | "CITY" }
export interface CandidateEvent extends SourceProof {
  type: CandidateEventType; title: string; organization: string | null;
  startDate: string | null; endDate: string | null; description: string | null;
}
export interface CvAnalysisSection { kind: string; text: string; pages: number[]; block_ids: number[] }
export interface CvAnalysis { sections: CvAnalysisSection[]; warnings?: string[] }
export interface CandidateProfile {
  id: number; name: string | null; email: string | null; phone: string | null; city: string | null;
  source?: string | null; sourceUrl?: string | null; contactStatus?: string | null;
  identitySources: CandidateIdentitySource[]; skills: CandidateSkill[]; events: CandidateEvent[];
  analysis?: CvAnalysis | null;
}

export class CandidateApiError extends Error {
  constructor(public readonly status: number, message: string) { super(message); }
}

async function getJson<T>(path: string, fetcher: typeof fetch = fetch): Promise<T> {
  let response: Response;
  try { response = await fetcher(path, { cache: "no-store" }); }
  catch { throw new CandidateApiError(503, "Service candidats indisponible."); }
  if (!response.ok) {
    if (response.status === 401) notifySessionExpired();
    throw new CandidateApiError(response.status, response.status === 404 ? "Candidat introuvable." : `Erreur API candidats (HTTP ${response.status}).`);
  }
  try { return await response.json() as T; }
  catch { throw new CandidateApiError(502, "Réponse candidats invalide."); }
}

export function getCandidates(page = 0, size = 20, fetcher?: typeof fetch): Promise<CandidatePage> {
  if (!Number.isInteger(page) || page < 0 || !Number.isInteger(size) || size < 1 || size > 100)
    throw new RangeError("Pagination invalide");
  return getJson(`/api/candidates?page=${page}&size=${size}`, fetcher);
}
export function getCandidate(id: number, fetcher?: typeof fetch): Promise<CandidateProfile> {
  if (!Number.isSafeInteger(id) || id < 1) throw new RangeError("ID candidat invalide");
  return getJson(`/api/candidates/${id}`, fetcher);
}

const kinds: Record<CandidateEventType, CareerEventKind> = {
  EDUCATION: "education", INTERNSHIP: "internship", EXPERIENCE: "employment",
  PROJECT: "project", CERTIFICATION: "certification",
};
/** Keeps every event, including equal dates and overlaps; empty dates remain empty in the view model. */
export function toCareerEvents(profile: CandidateProfile): CareerEvent[] {
  return profile.events.map((event, index) => ({
    id: `candidate-${profile.id}-event-${index}`, kind: kinds[event.type], title: event.title,
    organization: event.organization ?? "", start: event.startDate ?? "", end: event.endDate ?? "",
    ongoing: false, description: event.description ?? "", skills: [],
    evidence: { page: event.sourcePage, block: event.sourceBlock, text: event.evidence },
  }));
}
