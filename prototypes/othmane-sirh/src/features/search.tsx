"use client";
import Link from "next/link";
import { useState, type FormEvent } from "react";
import {
  ArrowRight,
  Bookmark,
  Check,
  Clock3,
  MapPin,
  RotateCcw,
  Search,
  SlidersHorizontal,
  Sparkles,
  Trash2,
  X,
} from "lucide-react";
import { useDemo, withActivity } from "@/components/demo-provider";
import {
  ActionLink,
  Badge,
  Button,
  Card,
  DemoNote,
  Empty,
  Field,
  PageHeader,
} from "@/components/ui";
import type { Role, SearchFilters } from "@/lib/types";
import { formatDate, today, uid } from "@/lib/utils";
import {
  cities,
  defaultQuery,
  emptyFilters,
  knownSkills,
  MATCHING_VERSION,
  parseQuery,
  searchCandidates,
} from "@/services/matching";
import { searchContext } from "@/services/search-context";
import { simulateDelay } from "@/services/mock";
import { TalentDetail, TalentRow } from "./talents";
import { apiCandidatesEnabled } from "./talents-api";
import { ApiSearchPage } from "./search-api";

export const searchExamples = [
  { label: "Frontend React", query: defaultQuery },
  {
    label: "Data Analyst",
    query: "Data Analyst Python SQL avec 2 ans d’expérience à Casablanca",
  },
  {
    label: "Ingénieur DevOps",
    query: "Ingénieur DevOps Docker Kubernetes AWS avec 4 ans d’expérience",
  },
  { label: "Designer UX/UI", query: "Designer UX UI Figma à Marrakech" },
];
export function SearchComposer({
  value,
  onChange,
  onSubmit,
  busy = false,
  dashboard = false,
  heading,
  description,
  inputLabel = "Décrivez votre candidat idéal",
}: {
  value: string;
  onChange: (value: string) => void;
  onSubmit: (event: FormEvent) => void;
  busy?: boolean;
  dashboard?: boolean;
  heading?: string;
  description?: string;
  inputLabel?: string;
}) {
  return (
    <section
      className={`search-composer ${dashboard ? "search-composer-dashboard" : ""}`}
    >
      <div className="search-composer-heading">
        <span className="ai-icon">
          <Sparkles size={24} />
        </span>
        <div>
          <h2>
            {heading ??
              (dashboard
                ? "Votre prochain talent commence par une recherche."
                : "Décrivez votre candidat idéal")}
          </h2>
          <p>
            {description ??
              "Un métier, des compétences, une ville… exprimez simplement votre besoin."}
          </p>
        </div>
        <Badge tone="teal">RECHERCHE IA</Badge>
      </div>
      <form onSubmit={onSubmit} className="natural-search">
        <div>
          <Search size={19} />
          <input
            aria-label={inputLabel}
            required
            maxLength={500}
            placeholder="Ex. Développeur React et TypeScript, 3 ans d’expérience à Marrakech…"
            value={value}
            onChange={(e) => onChange(e.target.value)}
            disabled={busy}
          />
          {value && (
            <button
              type="button"
              aria-label="Effacer la requête"
              onClick={() => onChange("")}
              disabled={busy}
            >
              <X size={15} />
            </button>
          )}
        </div>
        <Button type="submit" busy={busy}>
          {!busy && <Sparkles size={17} />}
          {busy ? "Analyse en cours…" : "Rechercher des talents"}
          <ArrowRight size={16} />
        </Button>
      </form>
      <div className="search-examples">
        <span>Essayez par exemple</span>
        {searchExamples.map((e) => (
          <button
            type="button"
            disabled={busy}
            key={e.label}
            onClick={() => onChange(e.query)}
          >
            {e.label}
            <ArrowRight size={11} />
          </button>
        ))}
      </div>
    </section>
  );
}
export function SearchPage({
  role,
  initialQuery,
  savedId,
  initialFilters,
}: {
  role: Role;
  initialQuery?: string;
  savedId?: string;
  initialFilters?: SearchFilters;
}) {
  if (apiCandidatesEnabled) return <ApiSearchPage initialQuery={initialQuery} initialFilters={initialFilters} />;
  return <DemoSearchPage role={role} initialQuery={initialQuery} savedId={savedId} initialFilters={initialFilters} />;
}
function DemoSearchPage({ role, initialQuery, savedId, initialFilters }: {
  role: Role; initialQuery?: string; savedId?: string; initialFilters?: SearchFilters;
}) {
  const { data, update, toast } = useDemo();
  const saved = data.searches.find((s) => s.id === savedId);
  const [query, setQuery] = useState(
    saved?.query ?? initialQuery ?? defaultQuery,
  );
  const [executed, setExecuted] = useState(query);
  const [filters, setFilters] = useState<SearchFilters>(
    saved?.filters ?? initialFilters ?? { ...emptyFilters },
  );
  const [advanced, setAdvanced] = useState(true);
  const [loading, setLoading] = useState(false);
  const [selected, setSelected] = useState("");
  const [sort, setSort] = useState("score");
  const [error, setError] = useState("");
  const criteria = parseQuery(executed);
  const matches = searchCandidates(data.candidates, criteria, filters);
  const displayed =
    sort === "experience"
      ? [...matches].sort(
          (a, b) => b.candidate.years - a.candidate.years || b.score - a.score,
        )
      : matches;
  const match =
    displayed.find((m) => m.candidate.id === selected) ?? displayed[0];
  const isSaved = data.searches.some(
    (s) =>
      s.saved &&
      s.query === executed &&
      JSON.stringify(s.filters) === JSON.stringify(filters),
  );
  const setFilter = <K extends keyof SearchFilters>(
    key: K,
    value: SearchFilters[K],
  ) => setFilters((f) => ({ ...f, [key]: value }));
  async function run(event: FormEvent) {
    event.preventDefault();
    if (!query.trim()) {
      setError("Décrivez le profil recherché avant de lancer la recherche.");
      return;
    }
    setError("");
    setLoading(true);
    const next = query.trim();
    await simulateDelay();
    setExecuted(next);
    setSelected("");
    setLoading(false);
    const count = searchCandidates(
      data.candidates,
      parseQuery(next),
      filters,
    ).length;
    update((s) =>
      withActivity(
        {
          ...s,
          searches: [
            {
              id: uid(),
              query: next,
              filters: { ...filters },
              date: today(),
              count,
              saved: false,
            },
            ...s.searches.filter((record) => record.saved),
            ...s.searches.filter((record) => !record.saved).slice(0, 99),
          ],
        },
        "Recherche effectuée",
        `${count} profils · ${next}`,
        "search",
      ),
    );
  }
  function save() {
    if (isSaved) {
      toast("Cette recherche est déjà enregistrée.");
      return;
    }
    update((s) => ({
      ...s,
      searches: [
        {
          id: uid(),
          query: executed,
          filters: { ...filters },
          date: today(),
          count: matches.length,
          saved: true,
        },
        ...s.searches,
      ],
    }));
    toast("Recherche et filtres enregistrés.");
  }
  return (
    <div className="intelligent-search-page">
      <PageHeader
        eyebrow="DE LA RECHERCHE À LA RENCONTRE"
        title="Trouvez les talents qui vous correspondent."
        description="Exprimez votre besoin. Explorez les profils. Comprenez chaque correspondance."
        action={
          <ActionLink href={`/app/recherches`} variant="secondary">
            <Bookmark size={16} />
            Mes recherches
          </ActionLink>
        }
      />
      <SearchComposer
        value={query}
        onChange={setQuery}
        onSubmit={run}
        busy={loading}
      />
      {error && (
        <p className="form-error" role="alert">
          {error}
        </p>
      )}
      <div className="criteria-summary">
        <span>
          <Sparkles size={15} />
          Critères identifiés
        </span>
        {criteria.profession && (
          <Badge tone="teal">{criteria.profession}</Badge>
        )}
        {criteria.skills.map((s) => (
          <Badge tone="blue" key={s}>
            {s}
          </Badge>
        ))}
        {criteria.minYears > 0 && (
          <Badge>{criteria.minYears} ans minimum</Badge>
        )}
        {criteria.city && (
          <Badge>
            <MapPin size={12} />
            {criteria.city}
          </Badge>
        )}
        {criteria.availability && (
          <Badge tone="green">{criteria.availability}</Badge>
        )}
        {!criteria.skills.length &&
          !criteria.profession &&
          !criteria.city &&
          !criteria.minYears &&
          !criteria.availability && (
            <span className="muted small">
              Recherche textuelle dans les noms, métiers et compétences.
            </span>
          )}
        <button
          className="text-link criteria-filter-button"
          onClick={() => setAdvanced(!advanced)}
          aria-expanded={advanced}
        >
          <SlidersHorizontal size={15} />
          Filtres
        </button>
      </div>
      {advanced && (
        <div className="card advanced-filters">
          <Field label="Localisation">
            <select
              value={filters.city}
              onChange={(e) => setFilter("city", e.target.value)}
            >
              <option value="">Toutes les villes</option>
              {cities.map((c) => (
                <option key={c}>{c}</option>
              ))}
            </select>
          </Field>
          <Field label="Expérience minimale">
            <select
              value={filters.minYears}
              onChange={(e) => setFilter("minYears", Number(e.target.value))}
            >
              <option value={0}>Toutes les expériences</option>
              {[1, 2, 3, 5, 8].map((n) => (
                <option key={n} value={n}>
                  {n} ans et plus
                </option>
              ))}
            </select>
          </Field>
          <Field label="Compétence obligatoire">
            <select
              value={filters.skill}
              onChange={(e) => setFilter("skill", e.target.value)}
            >
              <option value="">Toutes les compétences</option>
              {knownSkills.map((s) => (
                <option key={s}>{s}</option>
              ))}
            </select>
          </Field>
          <Field label="Disponibilité">
            <select
              value={filters.availability}
              onChange={(e) => setFilter("availability", e.target.value)}
            >
              <option value="">Toutes les disponibilités</option>
              {["Immédiate", "Sous 1 mois", "Sous 3 mois"].map((s) => (
                <option key={s}>{s}</option>
              ))}
            </select>
          </Field>
          <button
            className="icon-button filter-reset"
            title="Réinitialiser les filtres"
            aria-label="Réinitialiser les filtres"
            onClick={() => setFilters({ ...emptyFilters })}
          >
            <RotateCcw size={17} />
          </button>
        </div>
      )}
      <div className="search-results-heading">
        <div>
          <h2>
            {matches.length} talent{matches.length !== 1 ? "s" : ""} trouvé
            {matches.length !== 1 ? "s" : ""}
            <span className="result-dot">•</span>
            <span className="muted small">
              {sort === "experience"
                ? "Classés par expérience"
                : "Classés par correspondance"}
            </span>
          </h2>
          <DemoNote>
            Simulation déterministe · {MATCHING_VERSION} · Pondération 60 / 20 /
            10 / 10
          </DemoNote>
        </div>
        <Button
          variant="secondary"
          disabled={loading || isSaved}
          onClick={save}
        >
          {isSaved ? <Check size={15} /> : <Bookmark size={15} />}
          {isSaved ? "Enregistrée" : "Enregistrer"}
        </Button>
      </div>
      {loading ? (
        <div className="card search-loading" role="status">
          <span className="loading-ring" />
          <h3>Nous analysons votre besoin…</h3>
          <p>
            Identification des critères et calcul des correspondances simulées.
          </p>
        </div>
      ) : !matches.length ? (
        <Card>
          <Empty
            title="Aucun profil pour cette recherche"
            description="Essayez moins de filtres ou une compétence présente dans la base, comme React, Python ou Figma."
            action={
              <Button
                variant="secondary"
                onClick={() => setFilters({ ...emptyFilters })}
              >
                Réinitialiser les filtres
              </Button>
            }
          />
        </Card>
      ) : (
        <div className="search-split">
          <section className="results-list" aria-label="Résultats de recherche">
            <div className="sort-control">
              <span>Votre sélection de talents</span>
              <select
                aria-label="Trier les résultats"
                value={sort}
                onChange={(e) => setSort(e.target.value)}
              >
                <option value="score">Pertinence</option>
                <option value="experience">Expérience</option>
              </select>
            </div>
            {displayed.map((m) => (
              <TalentRow
                key={m.candidate.id}
                match={m}
                selected={m.candidate.id === match?.candidate.id}
                onSelect={() => setSelected(m.candidate.id)}
              />
            ))}
          </section>
          {match && (
            <TalentDetail
              key={match.candidate.id}
              candidate={match.candidate}
              match={match}
              role={role}
              compact
              detailHref={`/app/talents/${match.candidate.id}?${searchContext(executed, filters)}`}
            />
          )}
        </div>
      )}
    </div>
  );
}
export function SearchesPage({}: { role: Role }) {
  const { data, update, toast } = useDemo();
  const [tab, setTab] = useState("saved");
  const records = data.searches.filter((s) =>
    tab === "history" ? !s.saved : s.saved,
  );
  return (
    <>
      <PageHeader
        title="Vos recherches, toujours à portée de main."
        description="Retrouvez vos besoins et relancez une recherche sur les profils à jour."
        action={
          <ActionLink href={`/app/recherche`}>
            <Search size={16} />
            Nouvelle recherche
          </ActionLink>
        }
      />
      <div className="tabs standalone-tabs">
        <button
          onClick={() => setTab("saved")}
          aria-pressed={tab === "saved"}
          className={tab === "saved" ? "active" : ""}
        >
          <Bookmark size={16} />
          Sauvegardées ({data.searches.filter((s) => s.saved).length})
        </button>
        <button
          onClick={() => setTab("history")}
          aria-pressed={tab === "history"}
          className={tab === "history" ? "active" : ""}
        >
          <Clock3 size={16} />
          Historique
        </button>
      </div>
      <Card>
        {!records.length ? (
          <Empty
            title={
              tab === "saved"
                ? "Vos prochaines recherches commencent ici"
                : "Aucune recherche dans l’historique"
            }
            description="Lancez une recherche puis enregistrez-la pour retrouver vos critères en un clic."
            action={
              <ActionLink href={`/app/recherche`}>
                Explorer les talents <ArrowRight size={16} />
              </ActionLink>
            }
          />
        ) : (
          <div className="saved-search-list">
            {records.map((s) => (
              <article key={s.id}>
                <span className="icon-tile blue">
                  <Bookmark size={20} />
                </span>
                <div>
                  <h3>{s.query}</h3>
                  <p>
                    {formatDate(s.date, true)} · {s.count} profils au dernier
                    calcul
                  </p>
                  <div className="skill-list">
                    {Object.values(s.filters)
                      .filter(Boolean)
                      .map((f, i) => (
                        <Badge key={i}>
                          {typeof f === "number" ? `${f} ans minimum` : f}
                        </Badge>
                      ))}
                  </div>
                </div>
                <Link
                  className="btn btn-secondary"
                  href={`/app/recherche?saved=${s.id}`}
                >
                  Relancer <RotateCcw size={15} />
                </Link>
                <button
                  className="icon-button"
                  aria-label={`Supprimer la recherche ${s.query}`}
                  onClick={() => {
                    update((state) => ({
                      ...state,
                      searches: state.searches.filter((r) => r.id !== s.id),
                    }));
                    toast("Recherche supprimée.");
                  }}
                >
                  <Trash2 size={17} />
                </button>
              </article>
            ))}
          </div>
        )}
      </Card>
    </>
  );
}
