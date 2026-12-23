"use client";
import Link from "next/link";
import { useEffect, useState } from "react";
import { ArrowLeft, ArrowRight, BriefcaseBusiness, MapPin, Search } from "lucide-react";
import { TalentDetail } from "@/features/talents";
import { Avatar, Badge, Button, Card, Empty, PageHeader } from "@/components/ui";
import { getCandidate, getCandidates, toCareerEvents, type CandidatePage, type CandidateProfile } from "@/services/candidates-api";
import type { Candidate, Match, Role } from "@/lib/types";
import { normalize } from "@/lib/utils";

export const apiCandidatesEnabled = process.env.NEXT_PUBLIC_CANDIDATES_MODE === "api";
const cvSectionLabels: Record<string, string> = {
  summary: "Profil", experience: "Expérience professionnelle", project: "Projet", skills: "Compétences",
  education: "Formation", languages: "Langues", other: "Autres informations",
};

export function professionalTitle(profile: CandidateProfile): string | null {
  return profile.events.find((event) => event.type === "EXPERIENCE" && event.title.trim())?.title.trim()
    ?? profile.events.find((event) => event.type === "INTERNSHIP" && event.title.trim())?.title.trim()
    ?? null;
}

export function displaySkills(profile: CandidateProfile): string[] {
  const seen = new Set<string>();
  return profile.skills.map((skill) => skill.name.trim()).filter((name) => {
    const key = name.replace(/\s+/g, " ").toLocaleLowerCase("fr-FR");
    if (!key || seen.has(key)) return false;
    seen.add(key);
    return true;
  });
}

export function toDisplayCandidate(profile: CandidateProfile): Candidate {
  const events = toCareerEvents(profile);
  return {
    id: `api-${profile.id}`, name: profile.name ?? "", email: profile.email ?? "", city: profile.city ?? "",
    title: professionalTitle(profile) ?? "", years: 0, experienceYearsKnown: false, skills: profile.skills.map((skill) => skill.name),
    availability: "Non renseignée", contract: "", mode: "", bio: "", languages: [],
    education: profile.events.filter((event) => event.type === "EDUCATION").map((event) => event.title).join(" · "),
    experiences: profile.events.filter((event) => event.type === "EXPERIENCE" || event.type === "INTERNSHIP")
      .map((event) => ({ company: event.organization ?? "", title: event.title,
        period: [event.startDate, event.endDate].filter(Boolean).join(" → "), description: event.description ?? "" })),
    source: "CV déposé", updatedAt: "", color: "blue", importMode: "pdf-text", careerEvents: events,
    contact: profile.phone ?? "", sourceUrl: profile.sourceUrl ?? undefined,
  };
}

export function ApiTalentsPage() {
  const [page, setPage] = useState(0);
  const [data, setData] = useState<CandidatePage | null>(null);
  const [error, setError] = useState("");
  const [loading, setLoading] = useState(true);
  const [retry, setRetry] = useState(0);
  const [query, setQuery] = useState("");
  const [city, setCity] = useState("");
  const [details, setDetails] = useState<Record<number, { title: string | null; skills: string[];
    experienceCount: number; sectionCount: number; searchableText: string }>>({});
  useEffect(() => {
    let active = true;
    getCandidates(page).then((value) => {
      if (active) { setData(value); setError(""); setDetails({}); }
      return Promise.allSettled(value.content.map((candidate) => getCandidate(candidate.id)));
    }).then((profiles) => {
      if (!active) return;
      const next: Record<number, { title: string | null; skills: string[]; experienceCount: number;
        sectionCount: number; searchableText: string }> = {};
      for (const profile of profiles) if (profile.status === "fulfilled") {
        const sections = profile.value.analysis?.sections ?? [];
        next[profile.value.id] = { title: professionalTitle(profile.value), skills: displaySkills(profile.value),
          experienceCount: sections.length ? sections.filter((section) => section.kind === "experience").length
            : profile.value.events.filter((event) => event.type === "EXPERIENCE").length,
          sectionCount: sections.length, searchableText: sections.map((section) => section.text).join(" ") };
      }
      setDetails(next);
    })
      .catch(() => { if (active) { setData(null); setError("Impossible de charger les candidats. Réessayez plus tard."); } })
      .finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  }, [page, retry]);
  const pageCandidates = data?.content ?? [];
  const cities = [...new Set(pageCandidates.map((candidate) => candidate.city).filter((value): value is string => !!value))].sort((a, b) => a.localeCompare(b, "fr"));
  const visibleCandidates = pageCandidates.filter((candidate) => {
    const detail = details[candidate.id];
    return (!city || normalize(candidate.city ?? "") === normalize(city)) &&
      (!query || normalize([candidate.name, candidate.city, detail?.title, detail?.searchableText,
        ...(detail?.skills ?? [])].filter(Boolean).join(" ")).includes(normalize(query)));
  });
  return <div className="api-talents-page">
    <PageHeader eyebrow="VOTRE VIVIER DE COMPÉTENCES" title="La base de talents"
      description="Explorez les profils enregistrés et ouvrez leur parcours documenté."
      action={<div className="directory-heading-actions"><span className="directory-total"><strong>{loading ? "…" : data?.totalElements ?? 0}</strong><span>profils</span></span><Link className="btn btn-primary" href="/app/recherche"><Search size={16} /> Recherche intelligente</Link></div>} />
    <Card className="directory-surface">
      <div className="directory-toolbar"><label className="directory-search"><Search size={18} aria-hidden="true" /><span className="sr-only">Filtrer les talents sur cette page</span><input aria-label="Filtrer les talents sur cette page" placeholder="Nom, métier ou compétence sur cette page…" value={query} onChange={(event) => setQuery(event.target.value)} /></label><label className="directory-city"><span>Localisation</span><select aria-label="Filtrer par ville sur cette page" value={city} onChange={(event) => setCity(event.target.value)}><option value="">Toutes les villes</option>{cities.map((value) => <option key={value}>{value}</option>)}</select></label></div>
      <div className="results-caption"><strong>{query || city ? `${visibleCandidates.length} profil${visibleCandidates.length === 1 ? "" : "s"} sur cette page` : `${data?.totalElements ?? 0} profil${data?.totalElements === 1 ? "" : "s"}`}</strong><span>{data && data.totalPages > 1 ? `Page ${page + 1} sur ${data.totalPages} · ` : ""}Parcours et preuves consultables sur chaque fiche</span></div>
      {loading && <div className="directory-state" role="status"><span className="directory-state-icon"><Search size={21} /></span><strong>Chargement des candidats…</strong><p>Les profils enregistrés arrivent.</p></div>}
      {error && <div className="directory-state directory-state-error" role="alert"><strong>Base de talents indisponible</strong><p>{error}</p><Button variant="secondary" onClick={() => { setLoading(true); setRetry((value) => value + 1); }}>Réessayer</Button></div>}
      {!loading && !error && data?.content.length === 0 && <Empty title="Aucun candidat enregistré" description="La base de candidats est vide." />}
      {!loading && !error && !!data?.content.length && !visibleCandidates.length && <Empty title="Aucun profil sur cette page" description="Essayez un autre nom, métier, compétence ou une autre ville." action={<Button variant="secondary" onClick={() => { setQuery(""); setCity(""); }}>Effacer les filtres</Button>} />}
      <div className="talent-grid">
        {!loading && !error && visibleCandidates.map((candidate) => <article className="talent-card" key={candidate.id}>
          <div className="directory-card-head"><Avatar name={candidate.name ?? ""} color="blue" /><div className="directory-identity"><h3>{candidate.name || "Nom non extrait"}</h3><p>{details[candidate.id]?.title || (details[candidate.id]?.sectionCount ? "CV analysé" : "Intitulé professionnel non renseigné")}</p></div>
            <Badge>{details[candidate.id]?.sectionCount ? `${details[candidate.id].sectionCount} sections` : `${candidate.eventCount} étape${candidate.eventCount === 1 ? "" : "s"}`}</Badge></div>
          <div className="talent-meta"><span><MapPin size={14} />{candidate.city || "Localisation non extraite"}</span><span><BriefcaseBusiness size={14} />{details[candidate.id]
            ? details[candidate.id].sectionCount ? `${details[candidate.id].experienceCount} section${details[candidate.id].experienceCount === 1 ? "" : "s"} d'expérience`
              : `${details[candidate.id].experienceCount} emploi${details[candidate.id].experienceCount === 1 ? "" : "s"} documenté${details[candidate.id].experienceCount === 1 ? "" : "s"}`
            : "Expérience à consulter"}</span></div>
          {!!details[candidate.id]?.skills.length && <div className="skill-list">{details[candidate.id].skills.slice(0, 4).map((skill) =>
            <Badge key={skill.toLocaleLowerCase("fr-FR")} tone="blue">{skill}</Badge>)}
            {details[candidate.id].skills.length > 4 && <Badge>+{details[candidate.id].skills.length - 4}</Badge>}</div>}
          <div className="talent-card-footer"><span>Profil enregistré</span>
            <Link className="text-link" href={`/app/talents/${candidate.id}`}>Voir le profil <ArrowRight size={14} /></Link>
          </div>
        </article>)}
      </div>
      {!loading && !error && data && data.totalPages > 1 && <div className="directory-pagination">
        <Button variant="secondary" onClick={() => { setLoading(true); setPage(page - 1); }} disabled={page === 0}>Précédent</Button>
        <span>Page {page + 1} / {data.totalPages}</span>
        <Button variant="secondary" onClick={() => { setLoading(true); setPage(page + 1); }} disabled={page + 1 >= data.totalPages}>Suivant</Button>
      </div>}
    </Card>
  </div>;
}

export function ApiTalentPage({ id, role }: { id: string; role: Role }) {
  const parsed = Number(id);
  const validId = Number.isSafeInteger(parsed) && parsed >= 1;
  const [profile, setProfile] = useState<CandidateProfile | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  useEffect(() => {
    if (!validId) return;
    let active = true;
    getCandidate(parsed).then((value) => { if (active) setProfile(value); })
      .catch((reason) => { if (active) setError(reason?.status === 404 ? "Profil introuvable." : "Impossible de charger ce profil."); })
      .finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  }, [parsed, validId]);
  if (!validId) return <Empty title="Profil introuvable" description="Ce profil n'est pas disponible." action={<Link href="/app/talents">Retour aux talents</Link>} />;
  if (loading) return <p role="status">Chargement du profil…</p>;
  if (error || !profile) return <Empty title={error || "Profil introuvable"} description="Ce profil n’est pas disponible." action={<Link href="/app/talents">Retour aux talents</Link>} />;
  if (profile.analysis?.sections?.length) return <div className="candidate-detail-page cv-analysis-page">
    <Link href="/app/talents" className="back-link"><ArrowLeft size={16} />Retour à la base de talents</Link>
    <PageHeader title={profile.name || "Fiche candidat"} description="Sections extraites du CV, avec leurs pages d'origine." />
    <Card className="cv-analysis-identity"><h2>Identité et contact</h2>
      <p>{profile.name || "Nom non extrait"}</p>
      <p>Courriel : {profile.email?.trim() || "Non disponible"}</p>
      <p>Téléphone : {profile.phone?.trim() || "Non disponible"}</p>
      {profile.city && <p>Ville : {profile.city}</p>}
      <p>Profil LinkedIn : {profile.sourceUrl?.trim() ? (
        /^https?:\/\//i.test(profile.sourceUrl.trim())
          ? <a href={profile.sourceUrl.trim()} target="_blank" rel="noopener noreferrer">{profile.sourceUrl.trim()}</a>
          : profile.sourceUrl.trim()
      ) : "Non disponible"}</p>
    </Card>
    <div className="cv-analysis-sections">{profile.analysis.sections.map((section, index) => <Card key={`${section.kind}-${index}`}>
      <div className="cv-analysis-section-head"><h2>{cvSectionLabels[section.kind] || section.kind}</h2>
        <span>{section.pages.length ? `Page${section.pages.length > 1 ? "s" : ""} ${section.pages.join(", ")}` : "Page non indiquée"}</span></div>
      <p>{section.text}</p>
    </Card>)}</div>
  </div>;
  const candidate = toDisplayCandidate(profile);
  const match: Match = { candidate, score: 0, matched: [], missing: [], breakdown: [] };
  return <div className="candidate-detail-page">
    <Link href="/app/talents" className="back-link"><ArrowLeft size={16} />Retour à la base de talents</Link>
    <PageHeader title="Fiche candidat" description="Un parcours professionnel, une provenance traçable." />
    <TalentDetail candidate={candidate} match={match} role={role} showMatching={false} apiReadOnly initialTab="career" />
  </div>;
}
