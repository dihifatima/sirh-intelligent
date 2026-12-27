import type { CareerEvent, CareerEventKind } from "@/lib/types";
import { notifySessionExpired } from "./conseiller-auth-api";
import { readPeriod } from "./cv-dates";
import {
  isExtractionV2,
  resolveDraftFact,
  type ExtractionV2,
} from "./extraction-v2-types";

export type { ExtractionV2 } from "./extraction-v2-types";

export type CandidateEventType =
  | "EDUCATION"
  | "INTERNSHIP"
  | "EXPERIENCE"
  | "PROJECT"
  | "CERTIFICATION";

export interface CandidateSummary {
  id: number;
  name: string | null;
  city: string | null;
  eventCount: number;
}

export interface CandidatePage {
  content: CandidateSummary[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

export interface SourceProof {
  evidence: string;
  sourcePage: number;
  sourceBlock: number;
}

export interface CandidateSkill extends SourceProof {
  name: string;
}

export interface CandidateIdentitySource extends SourceProof {
  fieldName: "FULL_NAME" | "EMAIL" | "PHONE" | "CITY";
}

export interface CandidateEvent extends SourceProof {
  type: CandidateEventType;
  title: string;
  organization: string | null;
  startDate: string | null;
  endDate: string | null;
  description: string | null;
}

export interface CandidateProfile {
  id: number;
  name: string | null;
  email: string | null;
  phone: string | null;
  city: string | null;
  source?: string | null;
  sourceUrl?: string | null;
  contactStatus?: string | null;
  identitySources: CandidateIdentitySource[];
  skills: CandidateSkill[];
  events: CandidateEvent[];
  analysis?: ExtractionV2 | null;
}

export class CandidateApiError extends Error {
  constructor(
    public readonly status: number,
    message: string,
  ) {
    super(message);
  }
}

async function getJson<T>(path: string, fetcher: typeof fetch = fetch): Promise<T> {
  let response: Response;
  try {
    response = await fetcher(path, { cache: "no-store" });
  } catch {
    throw new CandidateApiError(503, "Service candidats indisponible.");
  }
  if (!response.ok) {
    if (response.status === 401) notifySessionExpired();
    throw new CandidateApiError(
      response.status,
      response.status === 404
        ? "Candidat introuvable."
        : `Erreur API candidats (HTTP ${response.status}).`,
    );
  }
  try {
    return (await response.json()) as T;
  } catch {
    throw new CandidateApiError(502, "Réponse candidats invalide.");
  }
}

export function getCandidates(
  page = 0,
  size = 20,
  fetcher?: typeof fetch,
): Promise<CandidatePage> {
  if (!Number.isInteger(page) || page < 0 || !Number.isInteger(size) || size < 1 || size > 100)
    throw new RangeError("Pagination invalide");
  return getJson(`/api/candidates?page=${page}&size=${size}`, fetcher);
}

export function getCandidate(id: number, fetcher?: typeof fetch): Promise<CandidateProfile> {
  if (!Number.isSafeInteger(id) || id < 1) throw new RangeError("ID candidat invalide");
  return getJson(`/api/candidates/${id}`, fetcher);
}

const kinds: Record<CandidateEventType, CareerEventKind> = {
  EDUCATION: "education",
  INTERNSHIP: "internship",
  EXPERIENCE: "employment",
  PROJECT: "project",
  CERTIFICATION: "certification",
};

/**
 * Projects candidate career events into the timeline view model.
 * Uses native extraction_v2 metadata (ongoing dates, activity skills, verbatim draft quotes)
 * when available, falling back cleanly to relational CandidateEvent rows.
 */
export function toCareerEvents(profile: CandidateProfile): CareerEvent[] {
  if (isExtractionV2(profile.analysis)) {
    const { draft, normalized } = profile.analysis;
    const events: CareerEvent[] = [];

    for (const exp of normalized.experiences ?? []) {
      const sec = draft.sections[exp.section_index]?.experience;
      const posFact = resolveDraftFact(draft, exp.position_ref?.json_pointer) ?? sec?.position ?? null;
      const compFact = resolveDraftFact(draft, exp.company_ref?.json_pointer) ?? sec?.company ?? null;
      const kind: CareerEventKind = exp.relationship === "internship" ? "internship" : "employment";
      const title = posFact?.text || compFact?.text || "Expérience";
      const evidenceFact = posFact ?? compFact ?? sec?.responsibilities[0] ?? null;
      events.push({
        id: `candidate-${profile.id}-${exp.id}`,
        kind,
        title,
        organization: compFact?.text ?? "",
        start: exp.date_range.start.state === "exact" ? (exp.date_range.start.value ?? "") : "",
        end: exp.date_range.end.state === "exact" ? (exp.date_range.end.value ?? "") : "",
        ongoing: exp.date_range.status === "ongoing" || exp.date_range.end.state === "ongoing",
        description: (sec?.responsibilities ?? []).map((r) => r.text).join(" · "),
        skills: (sec?.technologies ?? []).map((t) => t.text),
        evidence: {
          page: 1,
          block: evidenceFact?.block_id ?? exp.section_index + 1,
          text: evidenceFact?.text ?? title,
        },
      });
    }

    for (const proj of normalized.projects ?? []) {
      const sec = draft.sections[proj.section_index]?.project;
      const nameFact = resolveDraftFact(draft, proj.name_ref?.json_pointer) ?? sec?.name ?? null;
      const title = nameFact?.text || "Projet";
      const evidenceFact = nameFact ?? sec?.activities[0] ?? null;
      events.push({
        id: `candidate-${profile.id}-${proj.id}`,
        kind: "project",
        title,
        organization: sec?.project_type_raw?.text ?? "",
        start: proj.date_range.start.state === "exact" ? (proj.date_range.start.value ?? "") : "",
        end: proj.date_range.end.state === "exact" ? (proj.date_range.end.value ?? "") : "",
        ongoing: proj.date_range.status === "ongoing" || proj.date_range.end.state === "ongoing",
        description: (sec?.activities ?? []).map((a) => a.text).join(" · "),
        skills: (sec?.technologies ?? []).map((t) => t.text),
        evidence: {
          page: 1,
          block: evidenceFact?.block_id ?? proj.section_index + 1,
          text: evidenceFact?.text ?? title,
        },
      });
    }

    for (const edu of normalized.education ?? []) {
      const qualFact = resolveDraftFact(draft, edu.qualification_ref?.json_pointer);
      const instFact = resolveDraftFact(draft, edu.institution_ref?.json_pointer);
      const datesFact = resolveDraftFact(draft, edu.dates_ref?.json_pointer);
      const evidenceFact = qualFact ?? instFact ?? datesFact;
      const title = qualFact?.text || edu.qualification_label || instFact?.text || "Formation";
      const period = readPeriod(datesFact?.text ?? "");
      const hasPeriod = period.onlyDate && !period.invalid && !period.ambiguous;
      events.push({
        id: `candidate-${profile.id}-${edu.id}`,
        kind: "education",
        title,
        organization: instFact?.text === title ? "" : instFact?.text ?? "",
        start: hasPeriod ? period.start : "",
        end: hasPeriod ? period.end : "",
        ongoing: hasPeriod && period.ongoing,
        description: datesFact?.text ?? "",
        skills: [],
        evidence: {
          page: profile.analysis.block_pages?.[String(evidenceFact?.block_id)]?.[0] ?? 1,
          block: evidenceFact?.block_id ?? edu.section_index + 1,
          text: evidenceFact?.text ?? title,
        },
      });
    }

    for (const cert of normalized.certifications ?? []) {
      const nameFact = resolveDraftFact(draft, cert.name_ref.json_pointer);
      const issuerFact = resolveDraftFact(draft, cert.issuer_ref?.json_pointer);
      const dateFact = resolveDraftFact(draft, cert.date_ref?.json_pointer);
      const title = nameFact?.text || cert.label;
      events.push({
        id: `candidate-${profile.id}-${cert.id}`,
        kind: "certification",
        title,
        organization: issuerFact?.text ?? "",
        start: "",
        end: "",
        ongoing: false,
        description: dateFact?.text ?? "",
        skills: [],
        evidence: {
          page: 1,
          block: cert.name_ref.block_id,
          text: title,
        },
      });
    }

    if (events.length > 0) return events;
  }

  return profile.events.map((event, index) => ({
    id: `candidate-${profile.id}-event-${index}`,
    kind: kinds[event.type],
    title: event.title,
    organization: event.organization ?? "",
    start: event.startDate ?? "",
    end: event.endDate ?? "",
    ongoing: false,
    description: event.description ?? "",
    skills: [],
    evidence: { page: event.sourcePage, block: event.sourceBlock, text: event.evidence },
  }));
}
