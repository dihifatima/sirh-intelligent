"use client";

import Link from "next/link";
import { useEffect, useState } from "react";
import {
  ArrowLeft,
  ArrowRight,
  Award,
  BriefcaseBusiness,
  Check,
  ChevronDown,
  Copy,
  ExternalLink,
  FolderKanban,
  GraduationCap,
  Languages,
  Mail,
  MapPin,
  Phone,
  Search,
  Sparkles,
  Upload,
  X,
} from "lucide-react";
import { TalentDetail } from "@/features/talents";
import { ActionLink, Avatar, Badge, Button, Empty, PageHeader } from "@/components/ui";
import {
  getCandidate,
  getCandidates,
  toCareerEvents,
  type CandidatePage,
  type CandidateProfile,
} from "@/services/candidates-api";
import {
  buildExtractionSearchableText,
  formatDateRangeFr,
  isExtractionV2,
  resolveDraftFact,
  type EmploymentRelationship,
  type ExtractionV2,
  type ProjectCategory,
  type SkillContextKind,
} from "@/services/extraction-v2-types";
import type { Candidate, Match, Role } from "@/lib/types";
import { normalize } from "@/lib/utils";

export const apiCandidatesEnabled = process.env.NEXT_PUBLIC_CANDIDATES_MODE === "api";

const relationshipLabels: Record<EmploymentRelationship, string> = {
  employment: "Emploi salarié",
  internship: "Stage",
  apprenticeship: "Alternance",
  freelance: "Freelance",
  unknown: "",
};

const contractTypeLabels: Record<string, string> = {
  cdi: "CDI",
  cdd: "CDD",
  permanent: "CDI",
  fixed_term: "CDD",
};

const projectCategoryLabels: Record<ProjectCategory, string> = {
  academic: "Projet académique",
  personal: "Projet personnel",
  open_source: "Open-source",
  professional: "Projet professionnel",
  unknown: "",
};

const issueCodeLabelsFr: Record<string, string> = {
  ambiguous_numeric_date: "Date numérique ambiguë (format jour/mois à confirmer)",
  missing_end_date: "Date de fin non mentionnée dans le CV",
  missing_start_date: "Date de début non mentionnée dans le CV",
  unparseable_date: "Date exprimée dans un format non standard",
  reversed_date_range: "La date de fin précède la date de début",
  future_date: "Date située dans le futur",
  language_level_conflict: "Niveaux de langue différents mentionnés pour une même langue",
  residence_unconfirmed: "Ville de résidence actuelle non confirmée explicitement",
  unknown_skill_alias: "Compétence conservée telle quelle (libellé hors dictionnaire)",
};

const EXPERIENCE_SKILL_CONTEXTS = new Set<SkillContextKind>([
  "employment",
  "internship",
  "apprenticeship",
  "freelance",
  "unknown_experience",
]);

function humanizeIssueCode(code: string): string {
  return issueCodeLabelsFr[code] ?? code.replace(/_/g, " ");
}

export function professionalTitle(profile: CandidateProfile): string | null {
  if (isExtractionV2(profile.analysis)) {
    const declared = profile.analysis.draft.declared_titles?.[0]?.text?.trim();
    if (declared) return declared;
    for (const exp of profile.analysis.normalized.experiences ?? []) {
      const pos = resolveDraftFact(profile.analysis.draft, exp.position_ref?.json_pointer)?.text?.trim();
      if (pos) return pos;
    }
  }
  return (
    profile.events.find((event) => event.type === "EXPERIENCE" && event.title.trim())?.title.trim() ??
    profile.events.find((event) => event.type === "INTERNSHIP" && event.title.trim())?.title.trim() ??
    null
  );
}

export function displaySkills(profile: CandidateProfile): string[] {
  const seen = new Set<string>();
  const rawNames = isExtractionV2(profile.analysis)
    ? profile.analysis.normalized.skills
        .filter((s) => !s.occurrences.every((occ) => occ.claim_flag === "negated"))
        .map((s) => s.display_name)
    : profile.skills.map((skill) => skill.name);
  return rawNames
    .map((name) => name.trim())
    .filter((name) => {
      const key = name.replace(/\s+/g, " ").toLocaleLowerCase("fr-FR");
      if (!isSkillLabel(name) || seen.has(key)) return false;
      seen.add(key);
      return true;
    });
}

function isSkillLabel(name: string): boolean {
  return /\p{L}/u.test(name) && !/^(?:v(?:ersion)?\s*)\d+(?:[.,_-]\d+)*[.+]?$/i.test(name.trim());
}

export function toDisplayCandidate(profile: CandidateProfile): Candidate {
  const events = toCareerEvents(profile);
  const v2 = isExtractionV2(profile.analysis) ? profile.analysis : null;
  return {
    id: `api-${profile.id}`,
    name: profile.name ?? v2?.draft.name?.text ?? "",
    email: profile.email ?? v2?.draft.email?.text ?? "",
    city: (v2 ? v2.normalized.residence?.city_display : profile.city) ?? "",
    title: professionalTitle(profile) ?? "",
    years: 0,
    experienceYearsKnown: false,
    skills: displaySkills(profile),
    availability: "Non renseignée",
    contract: "",
    mode: "",
    bio: "",
    languages: v2
      ? v2.normalized.languages.map((l) =>
          [l.display_name, ...l.cefr_levels, ...l.descriptive_levels].filter(Boolean).join(" "),
        )
      : [],
    education: profile.events
      .filter((event) => event.type === "EDUCATION")
      .map((event) => event.title)
      .join(" · "),
    experiences: profile.events
      .filter((event) => event.type === "EXPERIENCE" || event.type === "INTERNSHIP")
      .map((event) => ({
        company: event.organization ?? "",
        title: event.title,
        period: [event.startDate, event.endDate].filter(Boolean).join(" → "),
        description: event.description ?? "",
      })),
    source: profile.source === "APIFY" ? "LinkedIn" : "CV déposé",
    updatedAt: "",
    color: "blue",
    importMode: "pdf-text",
    careerEvents: events,
    contact: profile.phone ?? v2?.draft.phone?.text ?? "",
    sourceUrl: profile.sourceUrl ?? undefined,
  };
}

interface DirectoryDetail {
  title: string | null;
  residence: string | null;
  skills: string[];
  experienceCount: number;
  projectCount: number;
  languageCount: number;
  searchableText: string;
}

export function ApiTalentsPage() {
  const [page, setPage] = useState(0);
  const [data, setData] = useState<CandidatePage | null>(null);
  const [error, setError] = useState("");
  const [loading, setLoading] = useState(true);
  const [retry, setRetry] = useState(0);
  const [query, setQuery] = useState("");
  const [city, setCity] = useState("");
  const [details, setDetails] = useState<Record<number, DirectoryDetail>>({});
  const [contextReady, setContextReady] = useState(false);
  useEffect(() => {
    let active = true;
    let stored: { page?: unknown; query?: unknown; city?: unknown } | null = null;
    try {
      stored = JSON.parse(window.sessionStorage.getItem("talents-context") || "null");
    } catch {
      // Storage may be unavailable; start with the default view.
    }
    queueMicrotask(() => {
      if (!active) return;
      if (typeof stored?.page === "number" && Number.isSafeInteger(stored.page) && stored.page >= 0) setPage(stored.page);
      if (typeof stored?.query === "string") setQuery(stored.query);
      if (typeof stored?.city === "string") setCity(stored.city);
      setContextReady(true);
    });
    return () => { active = false; };
  }, []);
  useEffect(() => {
    if (!contextReady) return;
    try {
      window.sessionStorage.setItem("talents-context", JSON.stringify({ page, query, city }));
    } catch {
      // Keep the current view usable if storage is blocked.
    }
  }, [contextReady, page, query, city]);

  useEffect(() => {
    if (!contextReady) return;
    let active = true;
    getCandidates(page)
      .then((value) => {
        if (active) {
          setData(value);
          setError("");
          setDetails({});
        }
        return Promise.allSettled(value.content.map((candidate) => getCandidate(candidate.id)));
      })
      .then((profiles) => {
        if (!active) return;
        const next: Record<number, DirectoryDetail> = {};
        for (const profile of profiles) {
          if (profile.status !== "fulfilled") continue;
          const p = profile.value;
          const v2 = isExtractionV2(p.analysis) ? p.analysis : null;
          next[p.id] = {
            title: professionalTitle(p),
            residence: v2 ? v2.normalized.residence?.city_display ?? null : p.city,
            skills: displaySkills(p),
            experienceCount: v2
              ? v2.normalized.experiences.length
              : p.events.filter((e) => e.type === "EXPERIENCE" || e.type === "INTERNSHIP").length,
            projectCount: v2
              ? v2.normalized.projects.length
              : p.events.filter((e) => e.type === "PROJECT").length,
            languageCount: v2 ? v2.normalized.languages.length : 0,
            searchableText: v2
              ? buildExtractionSearchableText(v2)
              : p.events.map((e) => `${e.title} ${e.organization ?? ""}`).join(" "),
          };
        }
        setDetails(next);
      })
      .catch(() => {
        if (active) {
          setData(null);
          setError("Impossible de charger les candidats. Réessayez plus tard.");
        }
      })
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => {
      active = false;
    };
  }, [page, retry, contextReady]);

  const pageCandidates = data?.content ?? [];
  const cities = [
    ...new Set(
      pageCandidates
        .map((candidate) => candidate.id in details ? details[candidate.id].residence : candidate.city)
        .filter((value): value is string => !!value),
    ),
  ].sort((a, b) => a.localeCompare(b, "fr"));

  const visibleCandidates = pageCandidates.filter((candidate) => {
    const detail = details[candidate.id];
    const effectiveCity = (detail ? detail.residence : candidate.city) ?? "";
    return (
      (!city || normalize(effectiveCity) === normalize(city)) &&
      (!query ||
        normalize(
          [
            candidate.name,
            effectiveCity,
            detail?.title,
            detail?.searchableText,
            ...(detail?.skills ?? []),
          ]
            .filter(Boolean)
            .join(" "),
        ).includes(normalize(query)))
    );
  });

  return (
    <div className="v2-talents-page">
      <header className="v2-talents-header">
        <div>
          <div className="v2-talents-title-row">
            <h1>Base de talents</h1>
            {!loading && !error && data && (
              <span className="v2-talents-total" aria-label="Nombre total de profils">
                {data.totalElements}
              </span>
            )}
          </div>
          <p>Consultez les profils enregistrés et ouvrez leur parcours complet.</p>
        </div>
        <div className="v2-talents-actions">
          <ActionLink href="/app/recherche" variant="secondary">
            <Search size={15} aria-hidden="true" />
            Rechercher
          </ActionLink>
          <ActionLink href="/app/importer-cv" variant="primary">
            <Upload size={15} aria-hidden="true" />
            Importer un CV
          </ActionLink>
        </div>
      </header>

      <section className="v2-talents-toolbar" aria-label="Filtres de la base de talents">
        <div className="v2-talents-search">
          <Search size={17} aria-hidden="true" />
          <input
            aria-label="Filtrer les talents sur cette page"
            placeholder="Filtrer par nom, métier, projet ou compétence…"
            value={query}
            onChange={(event) => setQuery(event.target.value)}
          />
          {query && (
            <button
              type="button"
              className="v2-clear-btn"
              aria-label="Effacer le filtre"
              onClick={() => setQuery("")}
            >
              <X size={15} aria-hidden="true" />
            </button>
          )}
        </div>
        <div className="v2-talents-city">
          <label className="sr-only" htmlFor="v2-city-filter">
            Filtrer par ville sur cette page
          </label>
          <MapPin size={15} aria-hidden="true" />
          <select
            id="v2-city-filter"
            aria-label="Filtrer par ville sur cette page"
            value={city}
            onChange={(event) => setCity(event.target.value)}
          >
            <option value="">Toutes les villes</option>
            {cities.map((value) => (
              <option key={value}>{value}</option>
            ))}
          </select>
        </div>
      </section>

      {!loading && !error && (
        <div className="v2-talents-meta-bar">
          <span>
            {query || city
              ? `${visibleCandidates.length} profil${visibleCandidates.length === 1 ? "" : "s"} affiché${visibleCandidates.length === 1 ? "" : "s"} sur cette page`
              : `${data?.totalElements ?? 0} profil${data?.totalElements === 1 ? "" : "s"} enregistré${data?.totalElements === 1 ? "" : "s"}`}
          </span>
          {(query || city) && (
            <button
              type="button"
              className="v2-text-toggle"
              onClick={() => {
                setQuery("");
                setCity("");
              }}
            >
              Effacer les filtres
            </button>
          )}
        </div>
      )}

      {loading && (
        <div
          className="v2-talents-grid"
          role="status"
          aria-label="Chargement des candidats…"
        >
          {[0, 1, 2, 3].map((idx) => (
            <div key={idx} className="v2-talent-card v2-talent-skel" aria-hidden="true">
              <div className="v2-talent-card-head">
                <div className="v2-skel v2-skel-avatar" />
                <div className="v2-skel-identity">
                  <div className="v2-skel v2-skel-name" />
                  <div className="v2-skel v2-skel-city" />
                </div>
              </div>
              <div className="v2-skel v2-skel-line-md" />
              <div className="v2-talent-skel-tags">
                <div className="v2-skel v2-talent-skel-tag" />
                <div className="v2-skel v2-talent-skel-tag" />
                <div className="v2-skel v2-talent-skel-tag" />
              </div>
            </div>
          ))}
          <span className="sr-only">Chargement des candidats…</span>
        </div>
      )}

      {error && (
        <div className="v2-dash-error" role="alert">
          <p>{error}</p>
          <Button
            variant="secondary"
            onClick={() => {
              setLoading(true);
              setRetry((value) => value + 1);
            }}
          >
            Réessayer
          </Button>
        </div>
      )}

      {!loading && !error && data?.content.length === 0 && (
        <Empty
          title="Aucun candidat enregistré"
          description="Importez un premier CV PDF pour alimenter la base de talents."
          action={
            <ActionLink href="/app/importer-cv" variant="primary">
              <Upload size={15} aria-hidden="true" />
              Importer un CV
            </ActionLink>
          }
        />
      )}

      {!loading && !error && !!data?.content.length && !visibleCandidates.length && (
        <Empty
          title="Aucun profil sur cette page"
          description="Essayez un autre nom, métier, compétence ou une autre ville."
          action={
            <Button
              variant="secondary"
              onClick={() => {
                setQuery("");
                setCity("");
              }}
            >
              Effacer les filtres
            </Button>
          }
        />
      )}

      {!loading && !error && visibleCandidates.length > 0 && (
        <div className="v2-talents-grid">
          {visibleCandidates.map((candidate) => {
            const detail = details[candidate.id];
            const effectiveCity = detail ? detail.residence : candidate.city;
            return (
              <article className="v2-talent-card" key={candidate.id}>
                <div className="v2-talent-card-head">
                  <Avatar name={candidate.name ?? ""} color="blue" />
                  <div className="v2-talent-identity">
                    <h2>{candidate.name || "Nom non renseigné"}</h2>
                    <p>{detail?.title || "Poste non précisé"}</p>
                  </div>
                  <Link className="v2-talent-open" href={`/app/talents/${candidate.id}`}>
                    Voir <ArrowRight size={14} aria-hidden="true" />
                  </Link>
                </div>

                <div className="v2-talent-meta">
                  <span>
                    <MapPin size={14} aria-hidden="true" />
                    {effectiveCity || "Ville non renseignée"}
                  </span>
                  <span>
                    <BriefcaseBusiness size={14} aria-hidden="true" />
                    {detail
                      ? `${detail.experienceCount} exp. · ${detail.projectCount} projet${detail.projectCount === 1 ? "" : "s"}`
                      : `${candidate.eventCount} étape${candidate.eventCount === 1 ? "" : "s"}`}
                  </span>
                </div>

                {!!detail?.skills.length && (
                  <ul className="v2-talent-skills" aria-label="Compétences principales">
                    {detail.skills.slice(0, 6).map((skill) => (
                      <li key={skill.toLocaleLowerCase("fr-FR")}>{skill}</li>
                    ))}
                    {detail.skills.length > 6 && (
                      <li className="is-more">+{detail.skills.length - 6}</li>
                    )}
                  </ul>
                )}
              </article>
            );
          })}
        </div>
      )}

      {!loading && !error && data && data.totalPages > 1 && (
        <div className="v2-pagination-bar">
          <Button
            variant="secondary"
            onClick={() => {
              setLoading(true);
              setPage(page - 1);
            }}
            disabled={page === 0}
          >
            Précédent
          </Button>
          <span>
            Page {page + 1} / {data.totalPages}
          </span>
          <Button
            variant="secondary"
            onClick={() => {
              setLoading(true);
              setPage(page + 1);
            }}
            disabled={page + 1 >= data.totalPages}
          >
            Suivant
          </Button>
        </div>
      )}
    </div>
  );
}

function V2CandidateDetailView({
  profile,
  extraction,
}: {
  profile: CandidateProfile;
  extraction: ExtractionV2;
}) {
  const { draft, normalized } = extraction;
  const [skillFilter, setSkillFilter] = useState("");
  const [showAllSkills, setShowAllSkills] = useState(false);
  const [showSources, setShowSources] = useState(false);
  const [expandedActivities, setExpandedActivities] = useState<Record<string, boolean>>({});
  const [copiedContact, setCopiedContact] = useState<"email" | "phone" | null>(null);

  const displayName = profile.name || draft.name?.text || "Candidat";
  const email = profile.email || draft.email?.text || null;
  const phone = profile.phone || draft.phone?.text || null;
  const residence = normalized.residence;
  const residenceLabel = residence
    ? [residence.city_display, residence.country_display].filter(Boolean).join(", ")
    : null;
  const subtitle = draft.declared_titles.map((t) => t.text.trim()).filter(Boolean).join(" · ");

  const namedSkills = normalized.skills.filter((skill) => isSkillLabel(skill.display_name));
  const activeSkills = namedSkills.filter(
    (skill) => !skill.occurrences.every((occ) => occ.claim_flag === "negated"),
  );
  const negatedSkills = namedSkills.filter((skill) =>
    skill.occurrences.every((occ) => occ.claim_flag === "negated"),
  );

  const filteredSkills = skillFilter.trim()
    ? activeSkills.filter((skill) => normalize(skill.display_name).includes(normalize(skillFilter)))
    : activeSkills;

  const experienceSkills = filteredSkills.filter((skill) =>
    skill.contexts.some((ctx) => EXPERIENCE_SKILL_CONTEXTS.has(ctx)),
  );
  const otherSkills = filteredSkills.filter(
    (skill) => !skill.contexts.some((ctx) => EXPERIENCE_SKILL_CONTEXTS.has(ctx)),
  );

  const SKILL_PREVIEW_LIMIT = 14;
  const orderedSkills = [...experienceSkills, ...otherSkills];
  const visibleSkillSet = new Set(
    showAllSkills || skillFilter.trim()
      ? orderedSkills.map((s) => s.canonical_key)
      : orderedSkills.slice(0, SKILL_PREVIEW_LIMIT).map((s) => s.canonical_key),
  );
  const visibleExperienceSkills = experienceSkills.filter((s) => visibleSkillSet.has(s.canonical_key));
  const visibleOtherSkills = otherSkills.filter((s) => visibleSkillSet.has(s.canonical_key));
  const hiddenSkillCount = Math.max(0, orderedSkills.length - visibleSkillSet.size);

  const summaryFacts = [
    normalized.experiences.length > 0
      ? `${normalized.experiences.length} expérience${normalized.experiences.length > 1 ? "s" : ""}`
      : null,
    normalized.projects.length > 0
      ? `${normalized.projects.length} projet${normalized.projects.length > 1 ? "s" : ""}`
      : null,
    activeSkills.length > 0
      ? `${activeSkills.length} compétence${activeSkills.length > 1 ? "s" : ""}`
      : null,
    normalized.languages.length > 0
      ? `${normalized.languages.length} langue${normalized.languages.length > 1 ? "s" : ""}`
      : null,
    normalized.education.length > 0
      ? `${normalized.education.length} formation${normalized.education.length > 1 ? "s" : ""}`
      : null,
  ].filter(Boolean);

  function copyValue(kind: "email" | "phone", value: string) {
    if (typeof navigator !== "undefined" && navigator.clipboard) {
      void navigator.clipboard.writeText(value);
    }
    setCopiedContact(kind);
    window.setTimeout(() => setCopiedContact((cur) => (cur === kind ? null : cur)), 2000);
  }

  function toggleActivityBullets(id: string) {
    setExpandedActivities((prev) => ({ ...prev, [id]: !prev[id] }));
  }

  return (
    <div className="candidate-detail-page cv-v2-detail-page">
      <nav aria-label="Fil d’Ariane" className="v2-breadcrumb">
        <Link href="/app/talents" className="v2-back-link">
          <ArrowLeft size={16} aria-hidden="true" />
          Retour à la base de talents
        </Link>
      </nav>

      <header className="v2-profile-header">
        <div className="v2-header-top">
          <Avatar name={displayName} color="blue" size="lg" />
          <div className="v2-header-identity">
            <div className="v2-header-name-row">
              <h1>{displayName}</h1>
              {profile.source === "APIFY" && (
                <span className="v2-source-pill">LinkedIn</span>
              )}
            </div>
            {subtitle && <p className="v2-header-subtitle">{subtitle}</p>}
            <div className="v2-header-contacts">
              <span className="v2-contact-item">
                <MapPin size={15} aria-hidden="true" />
                {residenceLabel || "Ville non renseignée"}
                {showSources && residence && (
                  <span className="v2-source-tag">bloc #{residence.city_ref.block_id}</span>
                )}
              </span>
              {email ? (
                <span className="v2-contact-item">
                  <Mail size={15} aria-hidden="true" />
                  <a href={`mailto:${email}`} className="v2-contact-link">
                    {email}
                  </a>
                  <button
                    type="button"
                    className="v2-copy-btn"
                    onClick={() => copyValue("email", email)}
                    aria-label="Copier l’adresse courriel"
                    title="Copier le courriel"
                  >
                    {copiedContact === "email" ? (
                      <Check size={13} aria-hidden="true" />
                    ) : (
                      <Copy size={13} aria-hidden="true" />
                    )}
                  </button>
                </span>
              ) : profile.source === "APIFY" ? (
                <span className="v2-contact-item v2-contact-muted">
                  <Mail size={15} aria-hidden="true" />
                  Courriel non disponible
                </span>
              ) : null}
              {phone ? (
                <span className="v2-contact-item">
                  <Phone size={15} aria-hidden="true" />
                  <a href={`tel:${phone.replace(/\s+/g, "")}`} className="v2-contact-link">
                    {phone}
                  </a>
                  <button
                    type="button"
                    className="v2-copy-btn"
                    onClick={() => copyValue("phone", phone)}
                    aria-label="Copier le numéro de téléphone"
                    title="Copier le téléphone"
                  >
                    {copiedContact === "phone" ? (
                      <Check size={13} aria-hidden="true" />
                    ) : (
                      <Copy size={13} aria-hidden="true" />
                    )}
                  </button>
                </span>
              ) : profile.source === "APIFY" ? (
                <span className="v2-contact-item v2-contact-muted">
                  <Phone size={15} aria-hidden="true" />
                  Téléphone non disponible
                </span>
              ) : null}
              {profile.sourceUrl && /^https?:\/\//i.test(profile.sourceUrl.trim()) && (
                <span className="v2-contact-item">
                  <ExternalLink size={15} aria-hidden="true" />
                  <a
                    href={profile.sourceUrl.trim()}
                    target="_blank"
                    rel="noopener noreferrer"
                    className="v2-contact-link"
                  >
                    Profil LinkedIn
                  </a>
                </span>
              )}
            </div>
            {copiedContact && (
              <span className="sr-only" role="status">
                {copiedContact === "email" ? "Courriel copié." : "Numéro de téléphone copié."}
              </span>
            )}
          </div>
        </div>
        {summaryFacts.length > 0 && (
          <p className="v2-header-summary">{summaryFacts.join(" · ")}</p>
        )}
      </header>

      <div className="v2-editorial-layout">
        <div className="v2-main-column">
          <section className="v2-surface" aria-labelledby="v2-heading-experiences">
            <div className="v2-surface-head">
              <h2 id="v2-heading-experiences">
                <BriefcaseBusiness size={18} aria-hidden="true" />
                Expériences
              </h2>
              <span className="v2-count">{normalized.experiences.length}</span>
            </div>

            {normalized.experiences.length === 0 ? (
              <p className="v2-empty-copy">Aucune expérience renseignée dans ce CV.</p>
            ) : (
              <div className="v2-entry-list">
                {normalized.experiences.map((exp) => {
                  const draftExp = draft.sections[exp.section_index]?.experience;
                  const position =
                    resolveDraftFact(draft, exp.position_ref?.json_pointer)?.text ??
                    draftExp?.position?.text ??
                    "Poste non précisé";
                  const company =
                    resolveDraftFact(draft, exp.company_ref?.json_pointer)?.text ??
                    draftExp?.company?.text ??
                    null;
                  const dateLabel = formatDateRangeFr(exp.date_range, draft);
                  const relLabel = relationshipLabels[exp.relationship];
                  const contractLabel = exp.contract_type
                    ? (contractTypeLabels[exp.contract_type] ?? exp.contract_type.toUpperCase())
                    : null;
                  const metaLine = [company, exp.work_city_display, relLabel, contractLabel]
                    .filter(Boolean)
                    .join(" · ");
                  const responsibilities = draftExp?.responsibilities ?? [];
                  const expanded = !!expandedActivities[exp.id];
                  const visibleBullets =
                    expanded || responsibilities.length <= 5
                      ? responsibilities
                      : responsibilities.slice(0, 4);
                  const hiddenBullets = responsibilities.length - visibleBullets.length;

                  return (
                    <article key={exp.id} className="v2-entry">
                      <div className="v2-entry-head">
                        <div className="v2-entry-title-group">
                          <h3>{position}</h3>
                          {metaLine && <p className="v2-entry-meta">{metaLine}</p>}
                        </div>
                        <div className="v2-entry-date">
                          <time>{dateLabel}</time>
                          {exp.date_range.status === "incomplete" && (
                            <span className="v2-inline-note">Dates partielles</span>
                          )}
                        </div>
                      </div>

                      {visibleBullets.length > 0 && (
                        <ul className="v2-prose-list">
                          {visibleBullets.map((resp, idx) => (
                            <li key={`${exp.id}-r-${idx}`}>
                              {resp.text}
                              {showSources && (
                                <span className="v2-source-tag">bloc #{resp.block_id}</span>
                              )}
                            </li>
                          ))}
                        </ul>
                      )}

                      {responsibilities.length > 5 && (
                        <button
                          type="button"
                          className="v2-text-toggle"
                          onClick={() => toggleActivityBullets(exp.id)}
                        >
                          {expanded
                            ? "Afficher moins"
                            : `Afficher ${hiddenBullets} mission${hiddenBullets > 1 ? "s" : ""} supplémentaire${hiddenBullets > 1 ? "s" : ""}`}
                        </button>
                      )}

                      {draftExp && draftExp.technologies.length > 0 && (
                        <p className="v2-entry-stack">
                          <span>Technologies :</span>{" "}
                          {draftExp.technologies.map((tech) => tech.text).join(", ")}
                        </p>
                      )}
                    </article>
                  );
                })}
              </div>
            )}
          </section>

          {normalized.projects.length > 0 && (
            <section className="v2-surface" aria-labelledby="v2-heading-projects">
              <div className="v2-surface-head">
                <h2 id="v2-heading-projects">
                  <FolderKanban size={18} aria-hidden="true" />
                  Projets
                </h2>
                <span className="v2-count">{normalized.projects.length}</span>
              </div>

              <div className="v2-entry-list">
                {normalized.projects.map((proj) => {
                  const draftProj = draft.sections[proj.section_index]?.project;
                  const name =
                    resolveDraftFact(draft, proj.name_ref?.json_pointer)?.text ??
                    draftProj?.name?.text ??
                    "Projet";
                  const dateLabel = formatDateRangeFr(proj.date_range, draft);
                  const categoryLabel = projectCategoryLabels[proj.category];
                  const activities = draftProj?.activities ?? [];
                  const expanded = !!expandedActivities[proj.id];
                  const visibleActivities =
                    expanded || activities.length <= 5 ? activities : activities.slice(0, 4);
                  const hiddenActivities = activities.length - visibleActivities.length;

                  return (
                    <article key={proj.id} className="v2-entry">
                      <div className="v2-entry-head">
                        <div className="v2-entry-title-group">
                          <h3>{name}</h3>
                          {categoryLabel && <p className="v2-entry-meta">{categoryLabel}</p>}
                        </div>
                        {dateLabel !== "Dates non précisées" && (
                          <div className="v2-entry-date">
                            <time>{dateLabel}</time>
                          </div>
                        )}
                      </div>

                      {visibleActivities.length > 0 && (
                        <ul className="v2-prose-list">
                          {visibleActivities.map((act, idx) => (
                            <li key={`${proj.id}-a-${idx}`}>
                              {act.text}
                              {showSources && (
                                <span className="v2-source-tag">bloc #{act.block_id}</span>
                              )}
                            </li>
                          ))}
                        </ul>
                      )}

                      {activities.length > 5 && (
                        <button
                          type="button"
                          className="v2-text-toggle"
                          onClick={() => toggleActivityBullets(proj.id)}
                        >
                          {expanded
                            ? "Afficher moins"
                            : `Afficher ${hiddenActivities} détail${hiddenActivities > 1 ? "s" : ""} supplémentaire${hiddenActivities > 1 ? "s" : ""}`}
                        </button>
                      )}

                      {draftProj && draftProj.technologies.length > 0 && (
                        <p className="v2-entry-stack">
                          <span>Technologies :</span>{" "}
                          {draftProj.technologies.map((tech) => tech.text).join(", ")}
                        </p>
                      )}
                    </article>
                  );
                })}
              </div>
            </section>
          )}

          {normalized.education.length > 0 && (
            <section className="v2-surface" aria-labelledby="v2-heading-education">
              <div className="v2-surface-head">
                <h2 id="v2-heading-education">
                  <GraduationCap size={18} aria-hidden="true" />
                  Formations
                </h2>
                <span className="v2-count">{normalized.education.length}</span>
              </div>

              <div className="v2-entry-list">
                {normalized.education.map((edu) => {
                  const qualification = resolveDraftFact(draft, edu.qualification_ref?.json_pointer);
                  const institution = resolveDraftFact(draft, edu.institution_ref?.json_pointer);
                  const period = resolveDraftFact(draft, edu.dates_ref?.json_pointer);
                  const title = qualification?.text || edu.qualification_label || institution?.text || "Formation";
                  const source = qualification ?? institution ?? period;
                  const page = source && extraction.block_pages?.[String(source.block_id)]?.[0];
                  return (
                    <article key={edu.id} className="v2-entry v2-entry-compact">
                      <div className="v2-entry-head">
                        <div className="v2-entry-title-group">
                          <h3>{title}</h3>
                          {institution && institution.text !== title && <p className="v2-entry-meta">{institution.text}</p>}
                          {showSources && source && (
                            <span className="v2-source-tag">{page ? `p. ${page} · ` : ""}bloc #{source.block_id}</span>
                          )}
                        </div>
                        {period && (
                          <div className="v2-entry-date">
                            <time>{period.text}</time>
                          </div>
                        )}
                      </div>
                    </article>
                  );
                })}
              </div>
            </section>
          )}
        </div>

        <aside className="v2-summary-rail" aria-label="Synthèse des compétences, langues et diplômes">
          <section className="v2-surface" aria-labelledby="v2-heading-skills">
            <div className="v2-surface-head">
              <h2 id="v2-heading-skills">
                <Sparkles size={17} aria-hidden="true" />
                Compétences
              </h2>
              <span className="v2-count">{activeSkills.length}</span>
            </div>

            {activeSkills.length === 0 ? (
              <p className="v2-empty-copy">Aucune compétence listée dans ce CV.</p>
            ) : (
              <>
                {activeSkills.length > 14 && (
                  <div className="v2-skill-search">
                    <label className="sr-only" htmlFor="v2-skill-filter">
                      Filtrer les compétences du candidat
                    </label>
                    <Search size={14} aria-hidden="true" />
                    <input
                      id="v2-skill-filter"
                      type="search"
                      placeholder="Filtrer une compétence…"
                      value={skillFilter}
                      onChange={(event) => setSkillFilter(event.target.value)}
                    />
                  </div>
                )}

                {filteredSkills.length === 0 ? (
                  <p className="v2-empty-copy">Aucune compétence ne correspond à « {skillFilter} ».</p>
                ) : (
                  <div className="v2-skill-groups">
                    {visibleExperienceSkills.length > 0 && (
                      <div className="v2-skill-group">
                        <h3>Utilisées en expérience</h3>
                        <ul className="v2-tag-cloud">
                          {visibleExperienceSkills.map((skill) => (
                            <li key={skill.canonical_key} className="v2-tag v2-tag-proven">
                              {skill.display_name}
                            </li>
                          ))}
                        </ul>
                      </div>
                    )}

                    {visibleOtherSkills.length > 0 && (
                      <div className="v2-skill-group">
                        <h3>
                          {visibleExperienceSkills.length > 0
                            ? "Projets et compétences déclarées"
                            : "Compétences mentionnées"}
                        </h3>
                        <ul className="v2-tag-cloud">
                          {visibleOtherSkills.map((skill) => (
                            <li key={skill.canonical_key} className="v2-tag">
                              {skill.display_name}
                            </li>
                          ))}
                        </ul>
                      </div>
                    )}
                  </div>
                )}

                {!skillFilter.trim() && orderedSkills.length > SKILL_PREVIEW_LIMIT && (
                  <button
                    type="button"
                    className="v2-text-toggle v2-skill-toggle"
                    onClick={() => setShowAllSkills((value) => !value)}
                  >
                    {showAllSkills
                      ? "Réduire la liste"
                      : `Voir les ${hiddenSkillCount} autres compétences`}
                  </button>
                )}

                {negatedSkills.length > 0 && (
                  <p className="v2-quiet-note">
                    Non maîtrisées selon le CV :{" "}
                    {negatedSkills.map((skill) => skill.display_name).join(", ")}
                  </p>
                )}
              </>
            )}
          </section>

          <section className="v2-surface" aria-labelledby="v2-heading-languages">
            <div className="v2-surface-head">
              <h2 id="v2-heading-languages">
                <Languages size={17} aria-hidden="true" />
                Langues
              </h2>
              <span className="v2-count">{normalized.languages.length}</span>
            </div>

            {normalized.languages.length === 0 ? (
              <p className="v2-empty-copy">Aucune langue précisée dans ce CV.</p>
            ) : (
              <ul className="v2-kv-list">
                {normalized.languages.map((lang) => {
                  const levelParts = [...lang.cefr_levels, ...lang.descriptive_levels];
                  return (
                    <li key={lang.code}>
                      <span className="v2-kv-key">{lang.display_name}</span>
                      <span className="v2-kv-val">
                        {levelParts.length > 0 ? levelParts.join(" · ") : "Niveau non précisé"}
                        {lang.has_conflict && (
                          <Badge tone="amber">À confirmer</Badge>
                        )}
                      </span>
                    </li>
                  );
                })}
              </ul>
            )}
          </section>

          {normalized.certifications.length > 0 && (
            <section className="v2-surface" aria-labelledby="v2-heading-certs">
              <div className="v2-surface-head">
                <h2 id="v2-heading-certs">
                  <Award size={17} aria-hidden="true" />
                  Certifications
                </h2>
                <span className="v2-count">{normalized.certifications.length}</span>
              </div>
              <ul className="v2-cert-list">
                {normalized.certifications.map((cert) => {
                  const name = resolveDraftFact(draft, cert.name_ref.json_pointer)?.text ?? cert.label;
                  const issuer = resolveDraftFact(draft, cert.issuer_ref?.json_pointer)?.text;
                  const dateRaw = resolveDraftFact(draft, cert.date_ref?.json_pointer)?.text;
                  const sub = [issuer, dateRaw].filter(Boolean).join(" · ");
                  return (
                    <li key={cert.id}>
                      <strong>{name}</strong>
                      {sub && <span>{sub}</span>}
                    </li>
                  );
                })}
              </ul>
            </section>
          )}
        </aside>
      </div>

      <details className="v2-audit-drawer">
        <summary>
          <ChevronDown size={15} aria-hidden="true" className="v2-drawer-chevron" />
          <span>Sources du CV et détails d’analyse</span>
          {normalized.issues.length > 0 && (
            <span className="v2-audit-badge">
              {normalized.issues.length} point{normalized.issues.length > 1 ? "s" : ""} à vérifier
            </span>
          )}
        </summary>
        <div className="v2-audit-body">
          <label className="v2-source-switch">
            <input
              type="checkbox"
              checked={showSources}
              onChange={(event) => setShowSources(event.target.checked)}
            />
            <span>Afficher les numéros de blocs du CV à côté de chaque élément</span>
          </label>

          {normalized.issues.length > 0 && (
            <div className="v2-audit-issues">
              <h3>Points signalés lors de la lecture du CV</h3>
              <ul>
                {normalized.issues.map((issue, idx) => (
                  <li key={`${issue.code}-${issue.record_id ?? idx}`}>
                    {humanizeIssueCode(issue.code)}
                    {issue.evidence_ref ? ` (bloc #${issue.evidence_ref.block_id})` : ""}
                  </li>
                ))}
              </ul>
            </div>
          )}

          <p className="v2-audit-meta">
            Extraction : {extraction.schema_version} · Modèle : {extraction.model}
          </p>
        </div>
      </details>
    </div>
  );
}

function CandidateProfileSkeleton() {
  return (
    <div
      className="candidate-detail-page cv-v2-detail-page"
      role="status"
      aria-label="Chargement du profil…"
    >
      <div className="v2-skeleton v2-skeleton-back" />
      <div className="v2-profile-header">
        <div className="v2-header-top">
          <div className="v2-skeleton v2-skeleton-avatar" />
          <div className="v2-skeleton-lines">
            <div className="v2-skeleton v2-skeleton-h1" />
            <div className="v2-skeleton v2-skeleton-sub" />
            <div className="v2-skeleton v2-skeleton-meta" />
          </div>
        </div>
        <div className="v2-skeleton v2-skeleton-summary" />
      </div>
      <div className="v2-editorial-layout" aria-hidden="true">
        <div className="v2-main-column">
          <div className="v2-surface v2-skeleton-section">
            <div className="v2-skeleton v2-skeleton-heading" />
            {[0, 1].map((idx) => (
              <div key={idx} className="v2-skeleton-entry">
                <div className="v2-skeleton-entry-head">
                  <div className="v2-skeleton v2-skeleton-role" />
                  <div className="v2-skeleton v2-skeleton-date" />
                </div>
                <div className="v2-skeleton v2-skeleton-org" />
                <div className="v2-skeleton v2-skeleton-bullet" />
                <div className="v2-skeleton v2-skeleton-bullet-short" />
              </div>
            ))}
          </div>
        </div>
        <div className="v2-summary-rail">
          <div className="v2-surface v2-skeleton-section">
            <div className="v2-skeleton v2-skeleton-heading" />
            <div className="v2-skeleton-chips">
              <div className="v2-skeleton v2-skeleton-chip" />
              <div className="v2-skeleton v2-skeleton-chip v2-skeleton-chip-lg" />
              <div className="v2-skeleton v2-skeleton-chip" />
              <div className="v2-skeleton v2-skeleton-chip v2-skeleton-chip-sm" />
              <div className="v2-skeleton v2-skeleton-chip v2-skeleton-chip-lg" />
              <div className="v2-skeleton v2-skeleton-chip" />
            </div>
          </div>
          <div className="v2-surface v2-skeleton-section">
            <div className="v2-skeleton v2-skeleton-heading" />
            <div className="v2-skeleton v2-skeleton-kv" />
            <div className="v2-skeleton v2-skeleton-kv" />
          </div>
        </div>
      </div>
      <span className="sr-only">Chargement du profil…</span>
    </div>
  );
}

export function ApiTalentPage({ id, role }: { id: string; role: Role }) {
  const [retryCount, setRetryCount] = useState(0);
  const [result, setResult] = useState<{
    id: string;
    attempt: number;
    profile: CandidateProfile | null;
    error: string;
    notFound: boolean;
  } | null>(null);
  const parsed = Number(id);
  const valid = Number.isSafeInteger(parsed) && parsed > 0;

  useEffect(() => {
    if (!valid) return;
    let active = true;
    getCandidate(parsed)
      .then((value) => {
        if (active) setResult({ id, attempt: retryCount, profile: value, error: "", notFound: false });
      })
      .catch((reason) => {
        if (active) {
          const notFound = reason?.status === 404;
          setResult({
            id, attempt: retryCount, profile: null, notFound,
            error: notFound ? "Profil introuvable." : "Impossible de charger ce profil pour le moment.",
          });
        }
      });
    return () => {
      active = false;
    };
  }, [id, parsed, valid, retryCount]);

  if (valid && (result?.id !== id || result.attempt !== retryCount)) return <CandidateProfileSkeleton />;
  const profile = valid ? result?.profile : null;
  const error = valid ? result?.error : "Profil introuvable.";
  const notFound = !valid || result?.notFound === true;
  if (error || !profile) {
    return (
      <div className="candidate-detail-page cv-v2-detail-page">
        <h1 className="sr-only">{error || "Profil introuvable"}</h1>
        <Empty
          title={error || "Profil introuvable"}
          description={
            notFound
              ? "Ce profil n’existe pas ou a été retiré de la base de talents."
              : "Le service n’a pas répondu. Vous pouvez réessayer ou revenir à la liste."
          }
          action={
            <div className="v2-error-actions">
              {!notFound && (
                <Button variant="primary" onClick={() => setRetryCount((n) => n + 1)}>
                  Réessayer
                </Button>
              )}
              <ActionLink href="/app/talents" variant={notFound ? "primary" : "secondary"}>
                Retour à la base de talents
              </ActionLink>
            </div>
          }
        />
      </div>
    );
  }

  if (isExtractionV2(profile.analysis)) {
    return <V2CandidateDetailView profile={profile} extraction={profile.analysis} />;
  }

  const candidate = toDisplayCandidate(profile);
  const match: Match = { candidate, score: 0, matched: [], missing: [], breakdown: [] };
  return (
    <div className="candidate-detail-page">
      <Link href="/app/talents" className="back-link">
        <ArrowLeft size={16} />
        Retour à la base de talents
      </Link>
      <PageHeader title="Fiche candidat" description="Un parcours professionnel, une provenance traçable." />
      <TalentDetail candidate={candidate} match={match} role={role} showMatching={false} apiReadOnly initialTab="career" />
    </div>
  );
}
