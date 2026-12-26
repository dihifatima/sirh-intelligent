"use client";

import Link from "next/link";
import { useEffect, useState, type FormEvent } from "react";
import { SearchComposer } from "./search";
import { Avatar, Badge, Button, Card, Empty, PageHeader } from "@/components/ui";
import type { SearchFilters } from "@/lib/types";
import { recordRecruiterAction, searchVerified, type RejectReason, type RequirementAssessment, type SearchRequirement,
  type VerifiedCandidate, type VerifiedSearchPage, type VerifiedSearchRequest } from "@/services/verified-search-api";

export function initialSearchText(query: string, filters?: SearchFilters): string {
  const parts = [query.trim()];
  if (filters?.skill) parts.push(`Compétence obligatoire : ${filters.skill}`);
  if (filters?.city) parts.push(`Réside à ${filters.city}`);
  if (filters?.minYears) parts.push(`Au moins ${filters.minYears} ans d'expérience professionnelle`);
  if (filters?.availability) parts.push(`Disponibilité : ${filters.availability}`);
  return parts.filter(Boolean).join(". ");
}

export function toVerifiedRequest(query: string, page = 0): VerifiedSearchRequest {
  return { query: query.trim(), page, size: 20 };
}

const verdictLabels = { satisfied: "Établi", not_established: "Non établi", uncertain: "À vérifier" };
const v2VerdictLabels = { MET: "Établi", PARTIAL: "Partiel", MISSING: "Absent", UNVERIFIED: "À vérifier" };
const sectionLabels: Record<string, string> = {
  experience: "Expérience", project: "Projet", skills: "Compétences", summary: "Profil",
};

function pageLabel(assessment: RequirementAssessment, index: number): string {
  const pages = [...new Set(assessment.supporting_passages[index].page_refs.flatMap((ref) => ref.pages))]
    .filter((page) => Number.isInteger(page) && page > 0).sort((a, b) => a - b);
  return pages.length ? `page${pages.length > 1 ? "s" : ""} ${pages.join(", ")}` : "page non indiquée";
}

function RequirementVerdicts({ candidate, requirements }: { candidate: VerifiedCandidate; requirements: SearchRequirement[] }) {
  return <ul className="verified-verdicts">{candidate.requirements.map((assessment) => {
    const requirement = requirements.find((item) => item.id === assessment.requirement_id);
    return <li key={assessment.requirement_id}>
      <div className="verified-verdict-head"><strong>{requirement?.criterion || assessment.requirement_id}</strong>
        <Badge tone={assessment.status === "satisfied" ? "green" : "gray"}>{assessment.verdict ? v2VerdictLabels[assessment.verdict] : verdictLabels[assessment.status]}</Badge></div>
      <p>{assessment.reason}</p>
      {assessment.supporting_passages.map((passage, index) => <blockquote key={`${passage.evidence_id}-${index}`}>
        <span>{sectionLabels[passage.section] || passage.section} · {pageLabel(assessment, index)}</span>
        <p>{passage.quote}</p>
      </blockquote>)}
    </li>;
  })}</ul>;
}

function CandidateResult({ candidate, requirements, excluded = false, searchId }: {
  candidate: VerifiedCandidate; requirements: SearchRequirement[]; excluded?: boolean; searchId?: string;
}) {
  const [action, setAction] = useState<"SHORTLIST" | "REJECT" | null>(null);
  const [saving, setSaving] = useState(false);
  const [actionError, setActionError] = useState("");
  const [rejectReason, setRejectReason] = useState<RejectReason | "">("");
  async function decide(next: "SHORTLIST" | "REJECT") {
    if (!searchId || saving) return;
    setSaving(true);
    setActionError("");
    try {
      await recordRecruiterAction(searchId, candidate.id, next, next === "REJECT" ? rejectReason || undefined : undefined);
      setAction(next);
    } catch (error) {
      setActionError(error instanceof Error ? error.message : "Action indisponible.");
    } finally {
      setSaving(false);
    }
  }
  return <article className="talent-row api-match-card verified-candidate">
    <div className="api-match-head"><Avatar name={candidate.name || "?"} color="blue" />
      <div className="api-match-identity"><h3>{candidate.name || "Nom non extrait"}</h3>
        <p className="api-match-city">{[candidate.currentTitle, candidate.city || "Ville non renseignée"].filter(Boolean).join(" · ")}</p></div>
      <Badge tone={excluded ? "gray" : "green"}>{excluded
        ? candidate.finalStatus === "needs_review" ? "À vérifier" : "Écarté"
        : "Critères obligatoires établis"}</Badge></div>
    <p className="verified-similarity">Similarité sémantique : {candidate.semanticSimilarity.toFixed(3)} · mesure de proximité, pas un pourcentage de correspondance.</p>
    {candidate.rerankingScore !== undefined && <p className="verified-similarity">
      Classement hybride {candidate.hybridRetrievalScore?.toFixed(3)} · score des critères {candidate.rerankingScore.toFixed(3)}
    </p>}
    {candidate.professionalExperienceMonths != null && <p>Expérience professionnelle · {candidate.professionalExperienceMonths} mois{candidate.seniority ? ` · ${candidate.seniority}` : ""}</p>}
    {candidate.internshipExperienceMonths != null && <p>Stages · {candidate.internshipExperienceMonths} mois</p>}
    {!!candidate.languages?.length && <p>Langues déclarées · {candidate.languages.map(
      (language) => language.normalized_level === "unspecified" ? language.raw : `${language.raw} ${language.normalized_level}`,
    ).join(", ")}</p>}
    <RequirementVerdicts candidate={candidate} requirements={requirements} />
    <div className="api-match-footer"><span>{excluded ? "Preuves insuffisantes pour une sélection" : "Vérification des exigences terminée"}</span>
      <Link className="text-link" href={`/app/talents/${candidate.id}`}>Voir le profil</Link></div>
    {searchId && <div className="api-match-footer">
      <Button variant="secondary" disabled={saving || action === "SHORTLIST"} onClick={() => void decide("SHORTLIST")}>Présélectionner</Button>
      <label>Motif du rejet{" "}
        <select value={rejectReason} disabled={saving} onChange={(event) => setRejectReason(event.target.value as RejectReason | "")}>
          <option value="">Sélectionner</option>
          <option value="REQUIREMENTS">Exigences du poste</option>
          <option value="RELEVANCE">Pertinence du parcours</option>
          <option value="AVAILABILITY">Disponibilité pour le poste</option>
        </select>
      </label>
      <Button variant="secondary" disabled={saving || !rejectReason || action === "REJECT"} onClick={() => void decide("REJECT")}>Écarter</Button>
      {action && <span role="status">{action === "SHORTLIST" ? "Présélection enregistrée" : "Rejet enregistré"}</span>}
      {actionError && <span role="alert">{actionError}</span>}
    </div>}
  </article>;
}

export function ApiSearchPage({ initialQuery = "", initialFilters }: { initialQuery?: string; initialFilters?: SearchFilters }) {
  const [query, setQuery] = useState(() => initialSearchText(initialQuery, initialFilters));
  const [page, setPage] = useState(0);
  const [submitted, setSubmitted] = useState<VerifiedSearchRequest | null>(null);
  const [results, setResults] = useState<VerifiedSearchPage | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState("");

  useEffect(() => {
    if (!submitted) return;
    let active = true;
    searchVerified({ ...submitted, page }).then((value) => {
      if (active) { setResults(value); setError(""); }
    }).catch((reason) => {
      if (active) { setResults(null); setError(reason instanceof Error ? reason.message : "Recherche indisponible."); }
    }).finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  }, [submitted, page]);

  function run(event: FormEvent) {
    event.preventDefault();
    if (!query.trim()) { setError("Décrivez le profil recherché avant de lancer la recherche."); return; }
    setError(""); setResults(null); setLoading(true); setPage(0); setSubmitted(toVerifiedRequest(query));
  }

  return <div className="intelligent-search-page">
    <PageHeader eyebrow="RECHERCHE VÉRIFIÉE" title="Trouvez les talents qui correspondent à vos exigences."
      description="Décrivez les critères obligatoires dans votre question. Chaque résultat doit être appuyé par le CV." />
    <SearchComposer value={query} onChange={setQuery} onSubmit={run} busy={loading} />
    <p className="verified-search-hint">Précisez dans la question la ville, les compétences ou la durée d’expérience que vous exigez.</p>
    {error && <p role="alert" className="form-error">{error}</p>}
    {loading && <p role="status">Vérification des CV en cours…</p>}
    {!loading && results && <Card className="api-search-panel">
      {results.searchStatus === "needs_clarification" ?
        <p role={results.requirements.length ? "status" : "alert"}>
          {results.requirements.length ? "Précision nécessaire" : "Analyse impossible"} : {results.clarification}
        </p> : <>
        <div className="results-caption"><strong>{results.totalElements} profil{results.totalElements === 1 ? "" : "s"} vérifié{results.totalElements === 1 ? "" : "s"}</strong>
          <span>La similarité sert au classement après vérification des critères.</span></div>
        <section className="verified-requirements" aria-label="Exigences extraites"><h2>Exigences comprises</h2>
          <ul>{results.requirements.map((requirement) => <li key={requirement.id}>
            {requirement.criterion} <Badge tone={requirement.importance === "mandatory" ? "blue" : "gray"}>
              {requirement.importance === "mandatory" ? "Obligatoire" : "Préférence"}</Badge>
          </li>)}</ul></section>
        {results.notices?.map((notice) => <p key={notice}>{notice}</p>)}
        {results.explanation && <p>{results.explanation}</p>}
        {Boolean(results.legacyProfilesPending) && <p>{results.legacyProfilesPending} profils restent à indexer pour cette recherche.</p>}
        {!!results.filters?.length && <details><summary>Voir les effets des filtres</summary><ul>
          {results.filters.map((filter) => <li key={filter.id}>{filter.criterion} · {filter.before} avant, {filter.after} après, {filter.eliminated} écartés, {filter.unknown} à vérifier</li>)}
        </ul></details>}
        {results.decision === "NEEDS_REVIEW" && <p role="status">La recherche nécessite une vérification humaine.</p>}
        {results.noMatch && results.decision !== "NEEDS_REVIEW" && <Empty title="Aucun profil vérifié pour cette recherche"
          description="Aucun CV ne prouve toutes les exigences obligatoires. Modifiez la demande ou consultez les profils écartés ci-dessous." />}
        <div className="results-list api-match-results">{results.content.map((candidate) =>
          <CandidateResult key={`${results.searchId || "legacy"}-${candidate.id}`} candidate={candidate} requirements={results.requirements} searchId={results.searchId} />)}</div>
        {results.totalPages > 1 && <div className="flex-between"><Button variant="secondary" disabled={page === 0 || loading}
          onClick={() => { setLoading(true); setPage(page - 1); }}>Précédent</Button>
          <span>Page {page + 1} / {results.totalPages}</span><Button variant="secondary" disabled={page + 1 >= results.totalPages || loading}
            onClick={() => { setLoading(true); setPage(page + 1); }}>Suivant</Button></div>}
        {results.excludedCandidates.length > 0 && <details className="verified-excluded"><summary>
          {results.excludedCandidates.length} profil{results.excludedCandidates.length === 1 ? "" : "s"}
          {results.decision ? " à vérifier ou écartés" : ` écarté${results.excludedCandidates.length === 1 ? "" : "s"}`}
          {" · voir pourquoi"}</summary>
          <div className="results-list api-match-results">{results.excludedCandidates.map((candidate) =>
            <CandidateResult key={`${results.searchId || "legacy"}-${candidate.id}`} candidate={candidate} requirements={results.requirements} searchId={results.searchId} excluded />)}</div>
        </details>}
      </>}
    </Card>}
  </div>;
}
