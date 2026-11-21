"use client";
import Link from "next/link";
import { useEffect, useState, type FormEvent } from "react";
import { SearchComposer } from "./search";
import { Avatar, Badge, Button, Card, Empty, Field, PageHeader } from "@/components/ui";
import { cities, emptyFilters, knownSkills } from "@/services/matching";
import type { SearchFilters } from "@/lib/types";
import { matchCandidates, type CandidateMatchPage, type CandidateMatchRequest, type CandidateMatchResult } from "@/services/candidates-match-api";
import { getCandidate } from "@/services/candidates-api";

export function toMatchRequest(query: string, filters: SearchFilters, page = 0): CandidateMatchRequest {
  return { query: query.trim(), requiredSkills: filters.skill ? [filters.skill] : [], preferredSkills: [],
    preferredCity: filters.city || undefined, minExperienceMonths: filters.minYears ? filters.minYears * 12 : undefined,
    page, size: 20 };
}
const labels = { semantic: "Sémantique", experience: "Expérience", city: "Ville", preferredSkills: "Compétences préférées" };
const technicalLabels = { technologies: "Technologies attestées", projects: "Projets pertinents", experience: "Expérience pertinente", semantic: "Sémantique contextualisée" } as const;
const percent = (value: number) => `${(Math.max(0, Math.min(1, Number.isFinite(value) ? value : 0)) * 100).toLocaleString("fr-FR", { maximumFractionDigits: 1 })} %`;

export function technologyEvidence(result: CandidateMatchResult): { name: string; attested: boolean }[] {
  if (result.appliedWeights.technologies === undefined) return [];
  const seen = new Set<string>();
  return result.explanations.flatMap((explanation) => {
    const match = /^(.+?) : (?:aucune preuve attestée|.*\(page \d+, bloc \d+\))/.exec(explanation);
    if (!match) return [];
    const name = match[1].trim();
    const key = name.toLocaleLowerCase("fr-FR").replace(/\s+/g, " ");
    if (seen.has(key)) return [];
    seen.add(key);
    return [{ name, attested: result.matchingSkills.some((skill) => skill.trim().toLocaleLowerCase("fr-FR") === key) }];
  });
}

function MatchResultCard({ result }: { result: CandidateMatchResult }) {
  const [title, setTitle] = useState<string | null>(null);
  useEffect(() => {
    let active = true;
    getCandidate(result.id).then((profile) => {
      if (!active) return;
      setTitle(profile.events.find((event) => event.type === "EXPERIENCE" && event.title.trim())?.title.trim()
        ?? profile.events.find((event) => event.type === "INTERNSHIP" && event.title.trim())?.title.trim() ?? null);
    }).catch(() => { if (active) setTitle(null); });
    return () => { active = false; };
  }, [result.id]);
  const technical = result.appliedWeights.technologies !== undefined;
  const technologies = technologyEvidence(result);
  const criteria = technical ? Object.keys(technicalLabels) : Object.keys(result.appliedWeights);
  return <article className="talent-row api-match-card">
    <div className="api-match-content">
      <div className="api-match-head"><Avatar name={result.name || "?"} color="blue" />
        <div className="api-match-identity"><h3>{result.name || "Nom non extrait"}</h3>
          <p className="api-match-title">{title || "Intitulé professionnel non renseigné"}</p>
          <p className="api-match-city">{result.city || "Ville non renseignée"}</p></div>
        <div className="api-match-score" role="img" aria-label={`Score de correspondance : ${percent(result.score)}`}
          style={{ background: `conic-gradient(#1679c8 ${Math.max(0, Math.min(1, Number.isFinite(result.score) ? result.score : 0)) * 360}deg, #e3edf7 0deg)` }}>
          <span><strong>{percent(result.score)}</strong><small>match</small></span></div></div>
      {technical ? <>
        <div className="api-match-technologies" aria-label="Technologies demandées">{technologies.map((technology) =>
          <Badge key={technology.name.toLocaleLowerCase("fr-FR")} tone={technology.attested ? "green" : "gray"}>
            {technology.name} · {technology.attested ? "attestée" : "sans preuve dans le CV"}</Badge>)}</div>
        {technologies.length === 0 && <p>Technologies demandées non détaillées par le service.</p>}
      </> : <div className="api-match-technologies">{[...new Set(result.matchingSkills.map((skill) => skill.trim()))].filter(Boolean).map((skill) =>
        <Badge key={skill} tone="blue">{skill}</Badge>)}</div>}
      <div className="api-match-bars">{criteria.map((key) => {
        const weight = result.appliedWeights[key as keyof typeof result.appliedWeights];
        if (typeof weight !== "number") return null;
        const sub = result.subScores[key as keyof typeof result.subScores];
        const contribution = (typeof sub === "number" && Number.isFinite(sub) ? Math.max(0, Math.min(1, sub)) : 0) * weight * 100;
        const maximum = weight * 100;
        return <div className="api-match-bar" key={key}>
          <div><span>{technical ? technicalLabels[key as keyof typeof technicalLabels] : labels[key as keyof typeof labels] || key}</span>
            <strong>{contribution.toLocaleString("fr-FR", { maximumFractionDigits: 1 })} / {maximum.toLocaleString("fr-FR", { maximumFractionDigits: 1 })} points</strong></div>
          <div className="progress-track" role="progressbar" aria-label={technical ? technicalLabels[key as keyof typeof technicalLabels] : labels[key as keyof typeof labels] || key}
            aria-valuenow={Math.round(contribution * 10) / 10} aria-valuemin={0} aria-valuemax={maximum}>
            <span style={{ width: `${maximum > 0 ? contribution / maximum * 100 : 0}%` }} /></div>
        </div>;
      })}</div>
      <p className="api-match-summary">{technical
        ? `${technologies.filter((item) => item.attested).length} technologie${technologies.filter((item) => item.attested).length === 1 ? "" : "s"} demandée${technologies.filter((item) => item.attested).length === 1 ? "" : "s"} attestée${technologies.filter((item) => item.attested).length === 1 ? "" : "s"} dans le CV.`
        : "Classement selon les critères appliqués ; le sous-score sémantique est normalisé de 0 à 1."}</p>
    </div>
    <div className="api-match-footer"><details className="api-match-details"><summary>Voir les preuves et explications</summary><ul>{result.explanations.map((explanation, index) =>
        <li key={index}>{explanation.startsWith("Similarité cosinus brute :")
          ? "Similarité vectorielle prise en compte dans le score normalisé." : explanation}</li>)}</ul>
        {result.missingPreferredSkills.length > 0 && <p>Compétences préférées sans preuve : {result.missingPreferredSkills.join(", ")}</p>}
      </details>
      <Link className="text-link" href={`/app/talents/${result.id}`}>Voir le profil</Link></div>
  </article>;
}
export function ApiSearchPage({ initialQuery = "", initialFilters }: { initialQuery?: string; initialFilters?: SearchFilters }) {
  const [query, setQuery] = useState(initialQuery);
  const [filters, setFilters] = useState<SearchFilters>(initialFilters ?? { ...emptyFilters });
  const [page, setPage] = useState(0);
  const [submitted, setSubmitted] = useState<CandidateMatchRequest | null>(null);
  const [results, setResults] = useState<CandidateMatchPage | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState("");
  useEffect(() => {
    if (!submitted) return;
    let active = true;
    matchCandidates({ ...submitted, page }).then((value) => { if (active) { setResults(value); setError(""); } })
      .catch((reason) => { if (active) { setResults(null); setError(reason instanceof Error ? reason.message : "Recherche indisponible."); } })
      .finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  }, [submitted, page]);
  function run(event: FormEvent) {
    event.preventDefault();
    if (!query.trim()) { setError("Décrivez le profil recherché avant de lancer la recherche."); return; }
    setError(""); setResults(null); setLoading(true); setPage(0); setSubmitted(toMatchRequest(query, filters));
  }
  return <div className="intelligent-search-page">
    <PageHeader eyebrow="DE LA RECHERCHE À LA RENCONTRE" title="Trouvez les talents qui vous correspondent."
      description="Exprimez votre besoin. Explorez les profils. Comprenez chaque correspondance." />
    <SearchComposer value={query} onChange={setQuery} onSubmit={run} busy={loading} />
    <div className="card advanced-filters">
      <Field label="Localisation"><select value={filters.city} onChange={(e) => setFilters({ ...filters, city: e.target.value })}>
        <option value="">Toutes les villes</option>{cities.map((city) => <option key={city}>{city}</option>)}
      </select></Field>
      <Field label="Expérience minimale"><select value={filters.minYears} onChange={(e) => setFilters({ ...filters, minYears: Number(e.target.value) })}>
        <option value={0}>Toutes les expériences</option>{[1, 2, 3, 5, 8].map((n) => <option key={n} value={n}>{n} ans et plus</option>)}
      </select></Field>
      <Field label="Compétence obligatoire"><select value={filters.skill} onChange={(e) => setFilters({ ...filters, skill: e.target.value })}>
        <option value="">Toutes les compétences</option>{knownSkills.map((skill) => <option key={skill}>{skill}</option>)}
      </select></Field>
    </div>
    {error && <p role="alert" className="form-error">{error}</p>}
    {loading && <p role="status">Recherche des candidats…</p>}
    {!loading && results && <Card className="api-search-panel">
      <div className="results-caption"><strong>{results.totalElements} talent{results.totalElements === 1 ? "" : "s"} trouvé{results.totalElements === 1 ? "" : "s"}</strong><span>Score de correspondance calculé, sans valeur de probabilité de recrutement.</span></div>
      {results.content.length === 0 && <Empty title="Aucun profil pour cette recherche" description="Modifiez la question ou les filtres explicites." />}
      <div className="results-list api-match-results">{results.content.map((result) => <MatchResultCard result={result} key={result.id} />)}</div>
      {results.totalPages > 1 && <div className="flex-between"><Button variant="secondary" disabled={page === 0 || loading} onClick={() => { setLoading(true); setPage(page - 1); }}>Précédent</Button>
        <span>Page {page + 1} / {results.totalPages}</span><Button variant="secondary" disabled={page + 1 >= results.totalPages || loading} onClick={() => { setLoading(true); setPage(page + 1); }}>Suivant</Button></div>}
    </Card>}
  </div>;
}
