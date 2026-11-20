"use client";
import Link from "next/link";
import { useEffect, useState } from "react";
import { ArrowLeft, ArrowRight, MapPin } from "lucide-react";
import { TalentDetail } from "@/features/talents";
import { Avatar, Badge, Button, Card, Empty, PageHeader } from "@/components/ui";
import { getCandidate, getCandidates, toCareerEvents, type CandidatePage, type CandidateProfile } from "@/services/candidates-api";
import type { Candidate, Match, Role } from "@/lib/types";

export const apiCandidatesEnabled = process.env.NEXT_PUBLIC_CANDIDATES_MODE === "api";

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
    title: "", years: 0, experienceYearsKnown: false, skills: profile.skills.map((skill) => skill.name),
    availability: "Non renseignée", contract: "", mode: "", bio: "", languages: [],
    education: profile.events.filter((event) => event.type === "EDUCATION").map((event) => event.title).join(" · "),
    experiences: profile.events.filter((event) => event.type === "EXPERIENCE" || event.type === "INTERNSHIP")
      .map((event) => ({ company: event.organization ?? "", title: event.title,
        period: [event.startDate, event.endDate].filter(Boolean).join(" → "), description: event.description ?? "" })),
    source: "CV déposé", updatedAt: "", color: "blue", importMode: "pdf-text", careerEvents: events,
    contact: profile.phone ?? "",
  };
}

export function ApiTalentsPage() {
  const [page, setPage] = useState(0);
  const [data, setData] = useState<CandidatePage | null>(null);
  const [error, setError] = useState("");
  const [loading, setLoading] = useState(true);
  const [details, setDetails] = useState<Record<number, { title: string | null; skills: string[] }>>({});
  useEffect(() => {
    let active = true;
    getCandidates(page).then((value) => {
      if (active) { setData(value); setError(""); setDetails({}); }
      return Promise.allSettled(value.content.map((candidate) => getCandidate(candidate.id)));
    }).then((profiles) => {
      if (!active) return;
      const next: Record<number, { title: string | null; skills: string[] }> = {};
      for (const profile of profiles) if (profile.status === "fulfilled") {
        next[profile.value.id] = { title: professionalTitle(profile.value), skills: displaySkills(profile.value) };
      }
      setDetails(next);
    })
      .catch(() => { if (active) { setData(null); setError("Impossible de charger les candidats. Réessayez plus tard."); } })
      .finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  }, [page]);
  return <div className="api-talents-page">
    <PageHeader eyebrow="VOTRE VIVIER DE COMPÉTENCES" title="La base de talents"
      description="Tous les parcours, toutes les compétences. Votre prochain talent est ici." />
    <Card>
      <div className="results-caption"><strong>{data?.totalElements ?? 0} talent{data?.totalElements === 1 ? "" : "s"}</strong><span>Profils enregistrés</span></div>
      {loading && <p role="status">Chargement des candidats…</p>}
      {error && <p role="alert">{error}</p>}
      {!loading && !error && data?.content.length === 0 && <Empty title="Aucun candidat enregistré" description="La base de candidats est vide." />}
      <div className="talent-grid">
        {data?.content.map((candidate) => <article className="talent-card" key={candidate.id}>
          <div className="flex-between"><Avatar name={candidate.name ?? ""} color="blue" /><Badge>{candidate.eventCount} événement{candidate.eventCount === 1 ? "" : "s"}</Badge></div>
          <h3>{candidate.name || "Nom non extrait"}</h3><p>{details[candidate.id]?.title || "Intitulé professionnel non renseigné"}</p>
          <div className="talent-meta"><span><MapPin size={13} />{candidate.city || "Localisation non extraite"}</span></div>
          {!!details[candidate.id]?.skills.length && <div className="skill-list">{details[candidate.id].skills.slice(0, 3).map((skill) =>
            <Badge key={skill.toLocaleLowerCase("fr-FR")} tone="blue">{skill}</Badge>)}
            {details[candidate.id].skills.length > 3 && <Badge>+{details[candidate.id].skills.length - 3}</Badge>}</div>}
          <div className="talent-card-footer"><span>Profil enregistré</span>
            <Link className="text-link" href={`/app/talents/${candidate.id}`}>Voir le profil <ArrowRight size={14} /></Link>
          </div>
        </article>)}
      </div>
      {!loading && !error && data && data.totalPages > 1 && <div className="flex-between">
        <Button variant="secondary" onClick={() => { setLoading(true); setPage(page - 1); }} disabled={page === 0}>Précédent</Button>
        <span>Page {page + 1} / {data.totalPages}</span>
        <Button variant="secondary" onClick={() => { setLoading(true); setPage(page + 1); }} disabled={page + 1 >= data.totalPages}>Suivant</Button>
      </div>}
    </Card>
  </div>;
}

export function ApiTalentPage({ id, role }: { id: string; role: Role }) {
  const [profile, setProfile] = useState<CandidateProfile | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  useEffect(() => {
    let active = true;
    const parsed = Number(id);
    if (!Number.isSafeInteger(parsed) || parsed < 1) { setError("Profil introuvable."); setLoading(false); return; }
    getCandidate(parsed).then((value) => { if (active) setProfile(value); })
      .catch((reason) => { if (active) setError(reason?.status === 404 ? "Profil introuvable." : "Impossible de charger ce profil."); })
      .finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  }, [id]);
  if (loading) return <p role="status">Chargement du profil…</p>;
  if (error || !profile) return <Empty title={error || "Profil introuvable"} description="Ce profil n’est pas disponible." action={<Link href="/app/talents">Retour aux talents</Link>} />;
  const candidate = toDisplayCandidate(profile);
  const match: Match = { candidate, score: 0, matched: [], missing: [], breakdown: [] };
  return <>
    <Link href="/app/talents" className="back-link"><ArrowLeft size={16} />Retour à la base de talents</Link>
    <PageHeader title="Fiche candidat" description="Un parcours professionnel, une provenance traçable." />
    <TalentDetail candidate={candidate} match={match} role={role} showMatching={false} apiReadOnly initialTab="career" />
  </>;
}
