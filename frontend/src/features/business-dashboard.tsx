"use client";
import Link from "next/link";
import { useEffect, useState } from "react";
import { useRouter } from "next/navigation";
import { ArrowRight, FileText, Search, Upload, UsersRound } from "lucide-react";
import { useDemo } from "@/components/demo-provider";
import {
  ActionLink,
  Avatar,
  Badge,
  Card,
  DemoNote,
  Empty,
  PageHeader,
  StatCard,
} from "@/components/ui";
import { formatDate, formatDateTime } from "@/lib/utils";
import { sourceLabel } from "@/services/profiles";
import { SearchComposer } from "./search";
import { apiCandidatesEnabled } from "./talents-api";
import { getCandidates, type CandidatePage } from "@/services/candidates-api";

function ApiBusinessDashboard() {
  const router = useRouter();
  const [query, setQuery] = useState("");
  const [data, setData] = useState<CandidatePage | null>(null);
  const [error, setError] = useState("");
  useEffect(() => {
    let active = true;
    getCandidates(0, 4).then((value) => { if (active) setData(value); })
      .catch(() => { if (active) setError("Impossible de charger les profils."); });
    return () => { active = false; };
  }, []);
  return <div className="business-dashboard">
    <PageHeader eyebrow="ESPACE CONSEILLER" title="Les bons profils pour chaque besoin."
      description="Retrouvez vos profils et recherchez les talents adaptés aux besoins transmis par les recruteurs."
      action={<ActionLink href="/app/importer-cv"><Upload size={17} />Importer un CV</ActionLink>} />
    {error ? <p role="alert" className="form-error">{error}</p> : data
      ? <div className="stats-grid three"><StatCard label="Profils disponibles" value={data.totalElements}
          detail="Dans votre base de talents" icon={UsersRound} /></div>
      : <p role="status">Chargement des profils…</p>}
    <SearchComposer dashboard heading="Quel profil recherche votre recruteur ?"
      description="Saisissez le besoin reçu : métier, compétences, expérience et localisation."
      inputLabel="Besoin transmis par le recruteur" value={query} onChange={setQuery}
      onSubmit={(event) => { event.preventDefault(); if (query.trim()) router.push(`/app/recherche?q=${encodeURIComponent(query.trim())}`); }} />
    <Card title="Profils enregistrés" subtitle="Profils disponibles dans la base."
      action={<Link className="text-link" href="/app/talents">Voir tous les profils <ArrowRight size={14} /></Link>}>
      {data?.content.length ? <div className="admin-profiles recent-imports">{data.content.map((candidate) =>
        <div key={candidate.id}><Avatar name={candidate.name || "Nom non extrait"} color="blue" size="sm" />
          <div><Link className="text-link" href={`/app/talents/${candidate.id}`}>{candidate.name || "Nom non extrait"}</Link>
            <p>{candidate.city || "Localisation non extraite"}</p></div>
          <Badge>{candidate.eventCount} événement{candidate.eventCount === 1 ? "" : "s"}</Badge></div>)}</div>
        : data && <Empty title="Aucun profil enregistré" description="La base de candidats est vide." />}
    </Card>
  </div>;
}

export function BusinessDashboard() {
  if (apiCandidatesEnabled) return <ApiBusinessDashboard />;
  return <DemoBusinessDashboard />;
}

function DemoBusinessDashboard() {
  const { data, asOf } = useDemo();
  const router = useRouter();
  const [query, setQuery] = useState("");
  const recent = data.candidates
    .filter((candidate) =>
      ["CV déposé", "CV importé par le Conseiller", "Collecte démo"].includes(
        candidate.source,
      ),
    )
    .sort(
      (a, b) =>
        Date.parse(b.ingestedAt ?? b.updatedAt) -
        Date.parse(a.ingestedAt ?? a.updatedAt),
    )
    .slice(0, 4);

  return (
    <div className="business-dashboard">
      <PageHeader
        eyebrow="ESPACE CONSEILLER"
        title="Les bons profils pour chaque besoin."
        description="Retrouvez vos profils et recherchez les talents adaptés aux besoins transmis par les recruteurs."
        action={
          <ActionLink href="/app/importer-cv">
            <Upload size={17} />
            Importer un CV
          </ActionLink>
        }
      />
      <div className="stats-grid three">
        <StatCard
          label="Profils disponibles"
          value={data.candidates.length}
          detail="Dans votre base de talents"
          icon={UsersRound}
        />
        <StatCard
          label="CV importés"
          value={
            data.candidates.filter((candidate) =>
              ["CV déposé", "CV importé par le Conseiller"].includes(
                candidate.source,
              ),
            ).length
          }
          detail="Profils issus d’un dépôt de CV"
          icon={FileText}
          color="teal"
        />
        <StatCard
          label="Recherches réalisées"
          value={
            data.activities.filter((activity) => activity.kind === "search")
              .length
          }
          detail="Journal local · hors sauvegardes"
          icon={Search}
          color="violet"
        />
      </div>
      <SearchComposer
        dashboard
        heading="Quel profil recherche votre recruteur ?"
        description="Saisissez le besoin reçu : métier, compétences, expérience et localisation."
        inputLabel="Besoin transmis par le recruteur"
        value={query}
        onChange={setQuery}
        onSubmit={(event) => {
          event.preventDefault();
          if (query.trim())
            router.push(`/app/recherche?q=${encodeURIComponent(query.trim())}`);
        }}
      />
      <Card
        title="Derniers profils importés"
        subtitle="Les quatre derniers profils issus des CV et des collectes."
        action={
          <Link className="text-link" href="/app/talents">
            Voir tous les profils <ArrowRight size={14} />
          </Link>
        }
      >
        {recent.length ? (
          <div className="admin-profiles recent-imports">
            {recent.map((candidate) => (
              <div key={candidate.id}>
                <Avatar
                  name={candidate.name || "Nom non extrait"}
                  color={candidate.color}
                  size="sm"
                />
                <div>
                  <Link
                    className="text-link"
                    href={`/app/talents/${candidate.id}`}
                  >
                    {candidate.name || "Nom non extrait"}
                  </Link>
                  <p>
                    {candidate.title || "Titre non extrait"} ·{" "}
                    {candidate.city || "Localisation non extraite"}
                  </p>
                </div>
                <Badge>{sourceLabel(candidate.source)}</Badge>
                <time
                  dateTime={candidate.ingestedAt ?? candidate.updatedAt}
                  className="muted small"
                >
                  {candidate.ingestedAt ? "Importé le " : "Date historique : "}
                  {formatDate(
                    candidate.ingestedAt ?? candidate.updatedAt,
                    true,
                  )}
                </time>
              </div>
            ))}
          </div>
        ) : (
          <Empty
            title="Aucun profil importé pour le moment"
            description="Les profils issus d’un dépôt de CV ou d’une collecte apparaîtront ici."
          />
        )}
      </Card>
      <p className="muted small mt-4">
        État local au {formatDateTime(new Date(asOf).toISOString())} · Données
        de démonstration
      </p>
      <DemoNote>
        Recherche et scores simulés, sans décision automatisée de recrutement.
      </DemoNote>
    </div>
  );
}
