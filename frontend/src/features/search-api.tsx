"use client";

import Link from "next/link";
import { useEffect, useState, type FormEvent } from "react";
import { SearchComposer } from "./search";
import { Avatar, Badge, Button, Card, Empty, PageHeader } from "@/components/ui";
import type { SearchFilters } from "@/lib/types";
import { searchVerified, type RequirementAssessment, type SearchRequirement,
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
        <Badge tone={assessment.status === "satisfied" ? "green" : "gray"}>{verdictLabels[assessment.status]}</Badge></div>
      <p>{assessment.reason}</p>
      {assessment.supporting_passages.map((passage, index) => <blockquote key={`${passage.evidence_id}-${index}`}>
        <span>{sectionLabels[passage.section] || passage.section} · {pageLabel(assessment, index)}</span>
        <p>{passage.quote}</p>
      </blockquote>)}
    </li>;
  })}</ul>;
}

function CandidateResult({ candidate, requirements, excluded = false }: {
  candidate: VerifiedCandidate; requirements: SearchRequirement[]; excluded?: boolean;
}) {
  return <article className="talent-row api-match-card verified-candidate">
    <div className="api-match-head"><Avatar name={candidate.name || "?"} color="blue" />
      <div className="api-match-identity"><h3>{candidate.name || "Nom non extrait"}</h3>
        <p className="api-match-city">{candidate.city || "Ville non renseignée"}</p></div>
      <Badge tone={excluded ? "gray" : "green"}>{excluded ? "Écarté" : "Critères obligatoires établis"}</Badge></div>
    <p className="verified-similarity">Similarité sémantique : {candidate.semanticSimilarity.toFixed(3)} · mesure de proximité, pas un pourcentage de correspondance.</p>
    <RequirementVerdicts candidate={candidate} requirements={requirements} />
    <div className="api-match-footer"><span>{excluded ? "Preuves insuffisantes pour une sélection" : "Vérification des exigences terminée"}</span>
      <Link className="text-link" href={`/app/talents/${candidate.id}`}>Voir le profil</Link></div>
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
    <p className="verified-search-hint">Précisez dans la question la ville, les compétences ou la durée d&apos;expérience que vous exigez.</p>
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
        {results.noMatch && <Empty title="Aucun profil vérifié pour cette recherche"
          description="Aucun CV ne prouve toutes les exigences obligatoires. Modifiez la demande ou consultez les profils écartés ci-dessous." />}
        <div className="results-list api-match-results">{results.content.map((candidate) =>
          <CandidateResult key={candidate.id} candidate={candidate} requirements={results.requirements} />)}</div>
        {results.totalPages > 1 && <div className="flex-between"><Button variant="secondary" disabled={page === 0 || loading}
          onClick={() => { setLoading(true); setPage(page - 1); }}>Précédent</Button>
          <span>Page {page + 1} / {results.totalPages}</span><Button variant="secondary" disabled={page + 1 >= results.totalPages || loading}
            onClick={() => { setLoading(true); setPage(page + 1); }}>Suivant</Button></div>}
        {results.excludedCandidates.length > 0 && <details className="verified-excluded"><summary>
          {results.excludedCandidates.length} profil{results.excludedCandidates.length === 1 ? "" : "s"} écarté{results.excludedCandidates.length === 1 ? "" : "s"} · voir pourquoi</summary>
          <div className="results-list api-match-results">{results.excludedCandidates.map((candidate) =>
            <CandidateResult key={candidate.id} candidate={candidate} requirements={results.requirements} excluded />)}</div>
        </details>}
      </>}
    </Card>}
  </div>;
}
