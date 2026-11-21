import { CandidateApiError } from "./candidates-api";
import { csrfHeaders, notifySessionExpired } from "./conseiller-auth-api";

export interface CandidateMatchRequest {
  query?: string; requiredSkills?: string[]; preferredSkills?: string[]; preferredCity?: string | null;
  minExperienceMonths?: number; page?: number; size?: number;
}
export interface CandidateMatchResult {
  id: number; name: string | null; city: string | null; score: number;
  subScores: Partial<Record<"semantic" | "experience" | "city" | "preferredSkills" | "technologies" | "projects", number>>;
  appliedWeights: Partial<Record<"semantic" | "experience" | "city" | "preferredSkills" | "technologies" | "projects", number>>;
  matchingSkills: string[]; missingPreferredSkills: string[];
  documentedExperienceMonths: number; explanations: string[];
}
export interface CandidateMatchPage {
  content: CandidateMatchResult[]; page: number; size: number; totalElements: number; totalPages: number;
}

export async function matchCandidates(request: CandidateMatchRequest, fetcher: typeof fetch = fetch): Promise<CandidateMatchPage> {
  let response: Response;
  try {
    response = await fetcher("/api/candidates/match", {
      method: "POST", cache: "no-store", signal: AbortSignal.timeout(35000),
      headers: { "Content-Type": "application/json", Accept: "application/json", ...csrfHeaders() }, body: JSON.stringify(request),
    });
  } catch (error) {
    throw new CandidateApiError(error instanceof Error && error.name === "TimeoutError" ? 504 : 503,
      error instanceof Error && error.name === "TimeoutError" ? "Délai du matching dépassé." : "Service candidats indisponible.");
  }
  if (!response.ok) {
    if (response.status === 401) notifySessionExpired();
    const error = await response.json().catch(() => null) as { error?: string } | null;
    throw new CandidateApiError(response.status, error?.error || `Erreur matching (HTTP ${response.status}).`);
  }
  try { return await response.json() as CandidateMatchPage; }
  catch { throw new CandidateApiError(502, "Réponse matching invalide."); }
}
