import { CandidateApiError } from "./candidates-api";
import { csrfHeaders, notifySessionExpired } from "./conseiller-auth-api";

export interface VerifiedSearchRequest { query: string; page: number; size: number }
export interface SearchRequirement {
  id: string; source_text: string; criterion: string; importance: "mandatory" | "preference";
}
export interface SupportingPassage {
  evidence_id: string; quote: string; section: string;
  page_refs: { block_ids: number[]; pages: number[] }[];
}
export interface RequirementAssessment {
  requirement_id: string; status: "satisfied" | "not_established" | "uncertain";
  reason: string; supporting_passages: SupportingPassage[]; computed_duration_months: number | null;
  verdict?: "MET" | "PARTIAL" | "MISSING" | "UNVERIFIED";
}
export interface VerifiedCandidate {
  id: number; name: string | null; city: string | null; semanticSimilarity: number;
  requirements: RequirementAssessment[]; finalStatus: "matched" | "partial_match" | "not_matched" | "needs_review";
  currentTitle?: string | null;
  hybridRetrievalScore?: number;
  rerankingScore?: number;
  professionalExperienceMonths?: number | null;
  internshipExperienceMonths?: number | null;
  seniority?: string | null;
  languages?: { raw: string; normalized_level: string; self_declared: boolean }[];
  matchingSkills?: string[];
  missingSkills?: string[];
  unverifiedSkills?: string[];
}
export interface VerifiedSearchPage {
  query: string; requirements: SearchRequirement[]; searchStatus: "matches_found" | "no_verified_match" | "needs_clarification";
  clarification: string | null; noMatch: boolean | null; page: number; size: number;
  totalElements: number; totalPages: number; content: VerifiedCandidate[]; excludedCandidates: VerifiedCandidate[];
  searchId?: string;
  decision?: "MATCH_FOUND" | "NO_SUITABLE_CANDIDATE" | "NEEDS_CLARIFICATION" | "NEEDS_REVIEW";
  explanation?: string;
  notices?: string[];
  legacyProfilesPending?: number;
  filters?: { id: string; criterion: string; before: number; after: number; eliminated: number; unknown: number }[];
}

export type RejectReason = "REQUIREMENTS" | "RELEVANCE" | "AVAILABILITY";

export async function recordRecruiterAction(
  searchId: string, candidateId: number, action: "SHORTLIST" | "REJECT", reasonCode?: RejectReason,
) {
  const response = await fetch(`/api/candidates/search/verified/${encodeURIComponent(searchId)}/actions`, {
    method: "POST", cache: "no-store",
    headers: { "Content-Type": "application/json", ...csrfHeaders() },
    body: JSON.stringify({ candidateId, action, reasonCode }),
  });
  if (response.status === 401) notifySessionExpired();
  if (!response.ok) throw new CandidateApiError(response.status, "Impossible d’enregistrer votre décision.");
}

export async function searchVerified(request: VerifiedSearchRequest, fetcher: typeof fetch = fetch): Promise<VerifiedSearchPage> {
  let response: Response;
  try {
    response = await fetcher("/api/candidates/search/verified", {
      method: "POST", cache: "no-store", signal: AbortSignal.timeout(200000),
      headers: { "Content-Type": "application/json", Accept: "application/json", ...csrfHeaders() },
      body: JSON.stringify(request),
    });
  } catch (error) {
    const timeout = error instanceof Error && error.name === "TimeoutError";
    throw new CandidateApiError(timeout ? 504 : 503,
      timeout ? "La vérification prend trop de temps. Réessayez." : "Recherche vérifiée indisponible.");
  }
  if (!response.ok) {
    if (response.status === 401) notifySessionExpired();
    const body = await response.json().catch(() => null) as { error?: string } | null;
    throw new CandidateApiError(response.status, body?.error || `Erreur de recherche (HTTP ${response.status}).`);
  }
  const body = await response.json().catch(() => null) as VerifiedSearchPage | null;
  if (!body || !Array.isArray(body.requirements) || !Array.isArray(body.content)
      || !Array.isArray(body.excludedCandidates) || !body.searchStatus)
    throw new CandidateApiError(502, "Réponse de recherche invalide.");
  return body;
}
