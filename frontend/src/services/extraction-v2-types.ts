/**
 * Native V2 CV extraction & deterministic normalization contracts matching
 * Spring Boot GET /api/cv/jobs/{id} (result) and GET /api/candidates/{id} (analysis).
 */

export interface EvidenceFact {
  text: string;
  block_id: number;
}

export interface EvidenceRef {
  json_pointer: string;
  block_id: number;
}

export type DatePrecision = "year" | "month" | "day";
export type DateEndpointState = "exact" | "ongoing" | "unknown" | "invalid";
export type DateRangeStatus = "bounded" | "ongoing" | "incomplete" | "invalid";

export type EmploymentRelationship =
  | "employment"
  | "internship"
  | "apprenticeship"
  | "freelance"
  | "unknown";

export type ContractType = "cdi" | "cdd" | "permanent" | "fixed_term";
export type WorkSchedule = "full_time" | "part_time";
export type ProjectCategory =
  | "academic"
  | "personal"
  | "open_source"
  | "professional"
  | "unknown";

export type SkillContextKind =
  | "declared_skill"
  | "employment"
  | "internship"
  | "apprenticeship"
  | "freelance"
  | "unknown_experience"
  | "project";

export type SkillClaimFlag = "negated" | "aspirational_or_learning";
export type CefrLevel = "A1" | "A2" | "B1" | "B2" | "C1" | "C2";

export interface ExperienceDraftV2 {
  company: EvidenceFact | null;
  position: EvidenceFact | null;
  employment_type_raw: EvidenceFact | null;
  work_city: EvidenceFact | null;
  start_raw: EvidenceFact | null;
  end_raw: EvidenceFact | null;
  technologies: EvidenceFact[];
  responsibilities: EvidenceFact[];
}

export interface ProjectDraftV2 {
  name: EvidenceFact | null;
  project_type_raw: EvidenceFact | null;
  start_raw: EvidenceFact | null;
  end_raw: EvidenceFact | null;
  technologies: EvidenceFact[];
  activities: EvidenceFact[];
}

export interface LanguageDraftV2 {
  name: EvidenceFact;
  level_raw: EvidenceFact | null;
}

export interface EducationDraftV2 {
  qualification: EvidenceFact | null;
  institution: EvidenceFact | null;
  dates_raw: EvidenceFact | null;
}

export interface CertificationDraftV2 {
  name: EvidenceFact;
  issuer: EvidenceFact | null;
  date_raw: EvidenceFact | null;
}

export type SectionKindV2 =
  | "summary"
  | "experience"
  | "project"
  | "skills"
  | "education"
  | "languages"
  | "other";

export interface SectionDraftV2 {
  kind: SectionKindV2;
  block_ids: number[];
  experience: ExperienceDraftV2 | null;
  project: ProjectDraftV2 | null;
  declared_skills: EvidenceFact[];
  languages: LanguageDraftV2[];
  education: EducationDraftV2[];
  certifications: CertificationDraftV2[];
}

export interface ProfileDraftV2 {
  name: EvidenceFact | null;
  email: EvidenceFact | null;
  phone: EvidenceFact | null;
  residence_city: EvidenceFact | null;
  residence_country: EvidenceFact | null;
  declared_titles: EvidenceFact[];
  identity_block_ids: number[];
  sections: SectionDraftV2[];
}

export interface NormalizationIssue {
  code: string;
  record_id: string | null;
  evidence_ref: EvidenceRef | null;
}

export interface NormalizedDateEndpoint {
  state: DateEndpointState;
  value: string | null;
  precision: DatePrecision | null;
  evidence_ref: EvidenceRef | null;
}

export interface NormalizedDateRange {
  status: DateRangeStatus;
  start: NormalizedDateEndpoint;
  end: NormalizedDateEndpoint;
  issue_codes: string[];
}

export interface NormalizedResidence {
  city_key: string;
  city_display: string;
  city_ref: EvidenceRef;
  country_key: string | null;
  country_display: string | null;
  country_ref: EvidenceRef | null;
}

export interface RoleSignal {
  signal: string;
  rule_id: string;
  assertion_level: "retrieval_signal_only";
  supporting_refs: EvidenceRef[];
}

export interface NormalizedTitle {
  id: string;
  normalized_text: string;
  role_family: string | null;
  evidence_ref: EvidenceRef;
  derived_signals: RoleSignal[];
}

export interface NormalizedExperience {
  id: string;
  section_index: number;
  relationship: EmploymentRelationship;
  contract_type: ContractType | null;
  work_schedule: WorkSchedule | null;
  company_ref: EvidenceRef | null;
  position_ref: EvidenceRef | null;
  employment_type_ref: EvidenceRef | null;
  work_city_key: string | null;
  work_city_display: string | null;
  work_city_ref: EvidenceRef | null;
  date_range: NormalizedDateRange;
  skill_keys: string[];
  skill_refs: EvidenceRef[];
  responsibility_refs: EvidenceRef[];
}

export interface NormalizedProject {
  id: string;
  section_index: number;
  category: ProjectCategory;
  name_ref: EvidenceRef | null;
  project_type_ref: EvidenceRef | null;
  date_range: NormalizedDateRange;
  skill_keys: string[];
  skill_refs: EvidenceRef[];
  activity_refs: EvidenceRef[];
}

export interface SkillOccurrence {
  context: SkillContextKind;
  activity_id: string | null;
  evidence_ref: EvidenceRef;
  needs_review: boolean;
  claim_flag: SkillClaimFlag | null;
}

export interface NormalizedSkill {
  canonical_key: string;
  display_name: string;
  known_alias: boolean;
  declared: boolean;
  contexts: SkillContextKind[];
  activity_ids: string[];
  needs_review: boolean;
  occurrences: SkillOccurrence[];
}

export interface LanguageOccurrence {
  id: string;
  cefr_level: CefrLevel | null;
  descriptive_level: string | null;
  name_ref: EvidenceRef;
  level_ref: EvidenceRef | null;
}

export interface NormalizedLanguage {
  code: string;
  display_name: string;
  known_code: boolean;
  cefr_levels: CefrLevel[];
  descriptive_levels: string[];
  has_conflict: boolean;
  occurrences: LanguageOccurrence[];
}

export interface NormalizedEducation {
  id: string;
  section_index: number;
  qualification_label: string | null;
  qualification_ref: EvidenceRef | null;
  institution_ref: EvidenceRef | null;
  dates_ref: EvidenceRef | null;
}

export interface NormalizedCertification {
  id: string;
  section_index: number;
  label: string;
  name_ref: EvidenceRef;
  issuer_ref: EvidenceRef | null;
  date_ref: EvidenceRef | null;
}

export interface NormalizedProfileV1 {
  version: string;
  rules_version: string;
  residence: NormalizedResidence | null;
  titles: NormalizedTitle[];
  experiences: NormalizedExperience[];
  projects: NormalizedProject[];
  skills: NormalizedSkill[];
  languages: NormalizedLanguage[];
  education: NormalizedEducation[];
  certifications: NormalizedCertification[];
  issues: NormalizationIssue[];
}

export interface ExtractionV2 {
  schema_version: string;
  model: string;
  draft: ProfileDraftV2;
  normalized: NormalizedProfileV1;
  block_pages?: Record<string, number[]>;
}

export function isExtractionV2(value: unknown): value is ExtractionV2 {
  if (!value || typeof value !== "object") return false;
  const candidate = value as Record<string, unknown>;
  return (
    typeof candidate.schema_version === "string" &&
    candidate.draft !== null &&
    typeof candidate.draft === "object" &&
    candidate.normalized !== null &&
    typeof candidate.normalized === "object"
  );
}

/** Resolve an RFC 6901 JSON pointer against ProfileDraftV2 to retrieve literal source EvidenceFact. */
export function resolveDraftFact(
  draft: ProfileDraftV2 | null | undefined,
  pointer: string | null | undefined,
): EvidenceFact | null {
  if (!draft || !pointer || !pointer.startsWith("/")) return null;
  let current: unknown = draft;
  for (const rawToken of pointer.split("/").slice(1)) {
    const token = rawToken.replace(/~1/g, "/").replace(/~0/g, "~");
    if (Array.isArray(current)) {
      const idx = Number(token);
      if (!Number.isInteger(idx) || idx < 0 || idx >= current.length) return null;
      current = current[idx];
    } else if (current && typeof current === "object") {
      current = (current as Record<string, unknown>)[token];
    } else {
      return null;
    }
  }
  if (
    current &&
    typeof current === "object" &&
    typeof (current as Record<string, unknown>).text === "string" &&
    typeof (current as Record<string, unknown>).block_id === "number"
  ) {
    return current as EvidenceFact;
  }
  return null;
}

const MONTHS_FR_SHORT = [
  "janv.",
  "févr.",
  "mars",
  "avr.",
  "mai",
  "juin",
  "juil.",
  "août",
  "sept.",
  "oct.",
  "nov.",
  "déc.",
];

function humanizeIsoDateFr(iso: string): string {
  const ym = /^(\d{4})-(\d{2})$/.exec(iso);
  if (ym) {
    const month = Number(ym[2]);
    if (month >= 1 && month <= 12) return `${MONTHS_FR_SHORT[month - 1]} ${ym[1]}`;
  }
  const ymd = /^(\d{4})-(\d{2})-(\d{2})$/.exec(iso);
  if (ymd) {
    const month = Number(ymd[2]);
    const day = Number(ymd[3]);
    if (month >= 1 && month <= 12) return `${day} ${MONTHS_FR_SHORT[month - 1]} ${ymd[1]}`;
  }
  return iso;
}

export function formatDateEndpointFr(endpoint: NormalizedDateEndpoint): string | null {
  if (endpoint.state === "ongoing") return "Aujourd’hui";
  if (endpoint.state === "exact" && endpoint.value) return humanizeIsoDateFr(endpoint.value);
  return null;
}

export function formatDateRangeFr(
  range: NormalizedDateRange,
  draft?: ProfileDraftV2 | null,
): string {
  const start =
    formatDateEndpointFr(range.start) ??
    resolveDraftFact(draft, range.start.evidence_ref?.json_pointer)?.text ??
    null;
  const end =
    formatDateEndpointFr(range.end) ??
    resolveDraftFact(draft, range.end.evidence_ref?.json_pointer)?.text ??
    null;
  if (start && range.end.state === "ongoing") return `Depuis ${start}`;
  if (start && end) return `${start} – ${end}`;
  if (start) return `À partir de ${start}`;
  if (end) return `Jusqu’en ${end}`;
  return "Dates non précisées";
}

export function buildExtractionSearchableText(extraction: ExtractionV2): string {
  const parts: string[] = [];
  const { draft, normalized } = extraction;
  if (draft.name?.text) parts.push(draft.name.text);
  if (normalized.residence) {
    parts.push(normalized.residence.city_display);
    if (normalized.residence.country_display) parts.push(normalized.residence.country_display);
  }
  for (const t of draft.declared_titles ?? []) parts.push(t.text);
  for (const s of normalized.skills ?? []) parts.push(s.display_name);
  for (const l of normalized.languages ?? []) parts.push(l.display_name, ...l.cefr_levels, ...l.descriptive_levels);
  for (const sec of draft.sections ?? []) {
    if (sec.experience) {
      if (sec.experience.company?.text) parts.push(sec.experience.company.text);
      if (sec.experience.position?.text) parts.push(sec.experience.position.text);
      if (sec.experience.work_city?.text) parts.push(sec.experience.work_city.text);
      for (const tech of sec.experience.technologies) parts.push(tech.text);
      for (const resp of sec.experience.responsibilities) parts.push(resp.text);
    }
    if (sec.project) {
      if (sec.project.name?.text) parts.push(sec.project.name.text);
      for (const tech of sec.project.technologies) parts.push(tech.text);
      for (const act of sec.project.activities) parts.push(act.text);
    }
    for (const edu of sec.education ?? []) {
      if (edu.qualification?.text) parts.push(edu.qualification.text);
      if (edu.institution?.text) parts.push(edu.institution.text);
    }
    for (const cert of sec.certifications ?? []) {
      parts.push(cert.name.text);
      if (cert.issuer?.text) parts.push(cert.issuer.text);
    }
  }
  return parts.join(" ");
}
