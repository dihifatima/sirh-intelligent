export const roles = [
  "recruteur",
  "candidat",
  "conseiller",
  "administrateur",
] as const;
export type Role = (typeof roles)[number];
export type Availability =
  "Immédiate" | "Sous 1 mois" | "Sous 3 mois" | "Non renseignée";
export type SourceKind =
  | "CV déposé"
  | "LinkedIn"
  | "Collecte démo"
  | "Profil direct"
  | "CV importé par le Conseiller";
export type CareerEventKind =
  "education" | "employment" | "internship" | "certification" | "project";
/** Dates retain their supplied precision: YYYY, YYYY-MM, YYYY-MM-DD, or empty. */
export interface CareerEvent {
  id: string;
  kind: CareerEventKind;
  title: string;
  organization: string;
  start: string;
  end: string;
  ongoing: boolean;
  description: string;
  skills: string[];
  evidence?: {
    page: number;
    block?: number;
    text: string;
    positions?: { page: number; x: number; y: number; width?: number }[];
  };
  confidence?: number;
  warnings?: string[];
}
export interface Experience {
  company: string;
  title: string;
  period: string;
  description: string;
}
export interface Candidate {
  id: string;
  name: string;
  title: string;
  email: string;
  city: string;
  years: number;
  skills: string[];
  availability: Availability;
  contract: string;
  mode: string;
  bio: string;
  education: string;
  languages: string[];
  experiences: Experience[];
  source: SourceKind;
  sourceUrl?: string;
  updatedAt: string;
  color: string;
  ingestedAt?: string;
  processingStatus?: CollectionStatus;
  cvName?: string;
  cvValidated?: boolean;
  careerEvents?: CareerEvent[];
  contact?: string;
  importMode?: "manual" | "demonstration" | "pdf-text";
  experienceYearsKnown?: boolean;
  extraction?: ExtractionReport;
}
export interface ExtractionReport {
  engine: string;
  pageCount: number;
  analyzedAt: string;
  warnings: string[];
  missingFields: string[];
  diagnostics?: {
    lines: number;
    sections: number;
    eventBlocks: number;
    dated: number;
    undated: number;
    rejected: number;
  };
}
export interface Job {
  id: string;
  title: string;
  company: string;
  city: string;
  contract: string;
  mode: string;
  salary: string;
  skills: string[];
  minYears: number;
  description: string;
  missions: string;
  status: "Publiée" | "Brouillon" | "Clôturée";
  createdAt: string;
}
export const applicationStatuses = [
  "À examiner",
  "Présélectionnée",
  "Entretien",
  "Retenue",
  "Non retenue",
  "Retirée",
] as const;
export type ApplicationStatus = (typeof applicationStatuses)[number];
export interface Application {
  id: string;
  candidateId: string;
  jobId: string;
  status: ApplicationStatus;
  date: string;
  note: string;
}
export interface SearchCriteria {
  skills: string[];
  minYears: number;
  city: string;
  availability: string;
  profession: string;
  terms: string[];
}
export interface SearchFilters {
  city: string;
  minYears: number;
  skill: string;
  availability: string;
}
export interface SearchRecord {
  id: string;
  query: string;
  filters: SearchFilters;
  date: string;
  count: number;
  saved: boolean;
}
export interface ScorePart {
  label: string;
  evaluated: boolean;
  points: number;
  max: number;
  explanation: string;
}
export interface Match {
  candidate: Candidate;
  score: number;
  matched: string[];
  missing: string[];
  breakdown: ScorePart[];
}
export interface User {
  id: string;
  name: string;
  email: string;
  role: Role;
  active: boolean;
  candidateId?: string | null;
}
export interface Source {
  id: string;
  name: string;
  url: string;
  active: boolean;
  lastRun: string | null;
}
export type CollectionStatus =
  "Brut" | "Normalisé" | "Erreur" | "Doublon potentiel";
export interface Collection {
  id: string;
  sourceId: string;
  name: string;
  date: string;
  status: CollectionStatus;
  detail: string;
  candidateId?: string;
}
export interface Introduction {
  id: string;
  candidateId: string;
  jobId: string;
  status: "Proposé" | "En cours" | "Finalisé";
  note: string;
  date: string;
  history?: { status: Introduction["status"]; date: string }[];
}
export interface Activity {
  id: string;
  title: string;
  detail: string;
  date: string;
  kind: "profile" | "job" | "search" | "application" | "collection";
}
export interface DemoState {
  version: 1;
  candidates: Candidate[];
  jobs: Job[];
  applications: Application[];
  searches: SearchRecord[];
  users: User[];
  sources: Source[];
  collections: Collection[];
  introductions: Introduction[];
  activities: Activity[];
  settings: { organization: string; notifications: boolean };
  session: { name: string; role: Role } | null;
}
