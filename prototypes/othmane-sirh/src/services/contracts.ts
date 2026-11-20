import type {
  Candidate,
  Job,
  Match,
  SearchCriteria,
  SearchFilters,
} from "@/lib/types";

/** Contrats de transport pour une future implémentation Spring Boot / FastAPI. */
export interface SearchResponse {
  criteria: SearchCriteria;
  matches: Match[];
  engineVersion: string;
  simulated: boolean;
}
export interface TalentGateway {
  listCandidates(): Promise<Candidate[]>;
  search(query: string, filters: SearchFilters): Promise<SearchResponse>;
  getCandidate(id: string): Promise<Candidate | null>;
  updateCandidate(candidate: Candidate): Promise<Candidate>;
  listJobs(): Promise<Job[]>;
  saveJob(job: Job): Promise<Job>;
}
