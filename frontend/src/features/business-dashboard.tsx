"use client";
import Link from "next/link";
import { useEffect, useState } from "react";
import { useRouter } from "next/navigation";
import {
  ArrowRight,
  FileText,
  MapPin,
  Search,
  Upload,
  UsersRound,
  X,
} from "lucide-react";
import { useDemo } from "@/components/demo-provider";
import {
  ActionLink,
  Avatar,
  Badge,
  Button,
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

const dashboardExamples = [
  {
    label: "Backend Java / Spring Boot",
    query: "Développeur backend avec Spring Boot et React, idéalement Docker",
  },
  {
    label: "2 ans Java ou Kotlin à Marrakech",
    query:
      "Développeur backend basé à Marrakech avec au moins 2 ans d’expérience salariée en Java ou Kotlin, français B2 minimum",
  },
  {
    label: "Full Stack Next.js / PostgreSQL",
    query: "Développeur Full Stack Next.js et PostgreSQL avec expérience pratique",
  },
];

function ApiBusinessDashboard() {
  const router = useRouter();
  const [query, setQuery] = useState("");
  const [data, setData] = useState<CandidatePage | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const [retryCount, setRetryCount] = useState(0);

  useEffect(() => {
    let active = true;
    getCandidates(0, 5)
      .then((value) => {
        if (active) setData(value);
      })
      .catch(() => {
        if (active) setError("Impossible de charger les profils pour le moment.");
      })
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => {
      active = false;
    };
  }, [retryCount]);

  function handleSearch(event: React.FormEvent) {
    event.preventDefault();
    if (!query.trim()) return;
    router.push(`/app/recherche?q=${encodeURIComponent(query.trim())}`);
  }

  return (
    <div className="v2-dashboard">
      <header className="v2-dashboard-header">
        <div>
          <h1>Tableau de bord</h1>
          <p>
            Recherchez un talent dans votre base ou importez un nouveau CV pour l’analyser.
          </p>
        </div>
        <ActionLink href="/app/importer-cv" variant="primary">
          <Upload size={16} aria-hidden="true" />
          Importer un CV
        </ActionLink>
      </header>

      <section className="v2-search-box v2-dashboard-search" aria-label="Recherche rapide de talents">
        <form onSubmit={handleSearch} className="v2-search-form">
          <div className="v2-search-input-wrap">
            <Search size={18} aria-hidden="true" className="v2-search-icon" />
            <input
              aria-label="Besoin transmis par le recruteur"
              required
              maxLength={1500}
              placeholder="Ex. Développeur backend à Marrakech, 2 ans d’expérience salariée en Java…"
              value={query}
              onChange={(event) => setQuery(event.target.value)}
            />
            {query && (
              <button
                type="button"
                className="v2-clear-btn"
                aria-label="Effacer la requête"
                onClick={() => setQuery("")}
              >
                <X size={15} aria-hidden="true" />
              </button>
            )}
          </div>
          <Button type="submit" className="v2-search-submit">
            Rechercher
            <ArrowRight size={15} aria-hidden="true" />
          </Button>
        </form>

        <div className="v2-search-bar-footer">
          <div className="v2-examples-row" aria-label="Exemples de recherche">
            <span>Exemples :</span>
            {dashboardExamples.map((ex) => (
              <button
                key={ex.label}
                type="button"
                className="v2-example-btn"
                onClick={() => setQuery(ex.query)}
              >
                {ex.label}
              </button>
            ))}
          </div>
        </div>
      </section>

      <section className="v2-dashboard-surface" aria-labelledby="v2-dash-profiles-heading">
        <div className="v2-dashboard-surface-head">
          <div className="v2-dashboard-title-group">
            <h2 id="v2-dash-profiles-heading">
              <UsersRound size={17} aria-hidden="true" />
              Profils dans la base
            </h2>
            {!loading && !error && data && (
              <span className="v2-dashboard-count">
                {data.totalElements} profil{data.totalElements > 1 ? "s" : ""}
              </span>
            )}
          </div>
          <Link className="v2-dashboard-all-link" href="/app/talents">
            Voir tous les profils <ArrowRight size={14} aria-hidden="true" />
          </Link>
        </div>

        {loading && (
          <div
            className="v2-dash-skeleton-list"
            role="status"
            aria-label="Chargement des profils…"
          >
            {[0, 1, 2, 3].map((idx) => (
              <div key={idx} className="v2-dash-skeleton-row" aria-hidden="true">
                <div className="v2-skel v2-dash-skel-avatar" />
                <div className="v2-dash-skel-text">
                  <div className="v2-skel v2-dash-skel-name" />
                  <div className="v2-skel v2-dash-skel-meta" />
                </div>
                <div className="v2-skel v2-dash-skel-action" />
              </div>
            ))}
            <span className="sr-only">Chargement des profils…</span>
          </div>
        )}

        {!loading && error && (
          <div className="v2-dash-error" role="alert">
            <p>{error}</p>
            <Button variant="secondary" onClick={() => {
              setLoading(true);
              setError("");
              setRetryCount((n) => n + 1);
            }}>
              Réessayer
            </Button>
          </div>
        )}

        {!loading && !error && data && data.content.length === 0 && (
          <Empty
            title="Aucun profil enregistré"
            description="Importez un premier CV PDF pour alimenter votre base de talents."
            action={
              <ActionLink href="/app/importer-cv" variant="primary">
                <Upload size={15} aria-hidden="true" />
                Importer un CV
              </ActionLink>
            }
          />
        )}

        {!loading && !error && data && data.content.length > 0 && (
          <ul className="v2-dash-profile-list">
            {data.content.map((candidate) => (
              <li key={candidate.id} className="v2-dash-profile-row">
                <Link href={`/app/talents/${candidate.id}`} className="v2-dash-profile-link">
                  <Avatar name={candidate.name || "?"} color="blue" size="sm" />
                  <div className="v2-dash-profile-info">
                    <strong>{candidate.name || "Nom non renseigné"}</strong>
                    <span>
                      <MapPin size={13} aria-hidden="true" />
                      {candidate.city || "Ville non renseignée"}
                    </span>
                  </div>
                  <span className="v2-dash-open">
                    Ouvrir <ArrowRight size={14} aria-hidden="true" />
                  </span>
                </Link>
              </li>
            ))}
          </ul>
        )}
      </section>
    </div>
  );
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
