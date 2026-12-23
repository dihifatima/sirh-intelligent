"use client";
import Link from "next/link";
import { useEffect, useId, useState } from "react";
import {
  ArrowLeft,
  ArrowRight,
  BriefcaseBusiness,
  Check,
  CheckCircle2,
  Clock3,
  FileText,
  GraduationCap,
  MapPin,
  Search,
  ShieldCheck,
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
  Modal,
  PageHeader,
  Score,
  StatusBadge,
} from "@/components/ui";
import { sourceLabel, profileStatus } from "@/services/profiles";
import type { Candidate, CareerEvent, Match, Role, SearchFilters } from "@/lib/types";
import { formatDate, normalize } from "@/lib/utils";
import {
  cities,
  knownSkills,
  parseQuery,
  scoreCandidate,
} from "@/services/matching";
import { searchContext } from "@/services/search-context";
import { readCV } from "@/services/cv-storage";
import { CareerPath } from "@/components/career-path";
import { careerKinds, eventPeriod, orderCareerEvents } from "@/services/career";
import { apiCandidatesEnabled, ApiTalentsPage, ApiTalentPage } from "@/features/talents-api";

export function uniqueDisplaySkills(skills: string[]): string[] {
  const seen = new Set<string>();
  return skills.filter((skill) => {
    const key = skill.trim().replace(/\s+/g, " ").toLocaleLowerCase();
    if (seen.has(key)) return false;
    seen.add(key);
    return true;
  });
}

export function TalentRow({
  match,
  onSelect,
  selected,
  href,
}: {
  match: Match;
  onSelect?: () => void;
  selected?: boolean;
  href?: string;
}) {
  const c = match.candidate;
  return (
    <article className={`talent-row ${selected ? "talent-selected" : ""}`}>
      <Avatar name={c.name} color={c.color} />
      <div className="talent-row-info">
        <div className="name-line">
          <h3>{c.name || "Nom non extrait"}</h3>
          {c.cvValidated && (
            <ShieldCheck
              size={15}
              className="text-teal"
              aria-label={
                c.source === "CV importé par le Conseiller"
                  ? "CV vérifié par le Conseiller"
                  : "CV validé par le candidat"
              }
            />
          )}
        </div>
        <p>{c.title || "Titre non extrait"}</p>
        <div className="talent-meta">
          <span>
            <MapPin size={12} />
            {c.city}
          </span>
          <span>
            {c.experienceYearsKnown === false
              ? "Expérience non extraite"
              : `${c.years} ans d’expérience`}
          </span>
        </div>
        <div className="skill-list">
          {c.skills.slice(0, 3).map((skill) => (
            <Badge key={skill} tone="blue">
              {skill}
            </Badge>
          ))}
          {c.skills.length > 3 && <Badge>+{c.skills.length - 3}</Badge>}
        </div>
        <p className="result-provenance">{sourceLabel(c.source)}</p>
        <p className="small match-row-summary">
          <span>
            Correspondances :{" "}
            {match.matched.join(", ") || "Aucune compétence demandée"}
          </span>
          <span>
            Écarts :{" "}
            {match.missing.join(", ") || "Aucun sur les compétences demandées"}
          </span>
        </p>
      </div>
      <div className="talent-row-actions">
        <Score value={match.score} small />
        {href ? (
          <Link className="text-link" href={href}>
            Voir le profil <ArrowRight size={13} />
          </Link>
        ) : (
          <button
            className="text-link"
            onClick={onSelect}
            aria-label={`Voir le profil de ${c.name}`}
          >
            Voir le profil <ArrowRight size={13} />
          </button>
        )}
      </div>
    </article>
  );
}
export function CVViewer({
  candidate,
  onClose,
}: {
  candidate: Candidate;
  onClose: () => void;
}) {
  const [url, setUrl] = useState<string | null>(null);
  const [error, setError] = useState("");
  useEffect(() => {
    let active = true;
    let objectUrl: string | null = null;
    readCV(candidate.id)
      .then((file) => {
        if (!active) return;
        if (file) {
          objectUrl = URL.createObjectURL(file);
          setUrl(objectUrl);
        } else
          setError(
            "Aucun fichier PDF n’est disponible pour ce profil. Les profils préchargés contiennent uniquement des données de démonstration.",
          );
      })
      .catch(() => {
        if (active)
          setError(
            "Le fichier local est inaccessible. Vous pouvez le déposer à nouveau depuis le formulaire public de dépôt.",
          );
      });
    return () => {
      active = false;
      if (objectUrl) URL.revokeObjectURL(objectUrl);
    };
  }, [candidate.id]);
  return (
    <Modal wide title={`CV de ${candidate.name}`} onClose={onClose}>
      {error ? (
        <Empty title="PDF indisponible" description={error} />
      ) : url ? (
        <>
          <p className="muted small mb-4">Fichier local · {candidate.cvName}</p>
          <iframe
            className="pdf-preview"
            src={url}
            title={`Aperçu du CV de ${candidate.name}`}
          />
          <a className="text-link mt-4" href={url} download={candidate.cvName}>
            Télécharger le PDF
          </a>
        </>
      ) : (
        <p role="status">Chargement du fichier…</p>
      )}
    </Modal>
  );
}
function ProfileEvent({ event, number, overlaps, uncertain }: { event: CareerEvent; number?: number; overlaps?: boolean; uncertain?: boolean }) {
  return <li className={`candidate-step candidate-step-${event.kind}`}>
    <span className="candidate-step-number" aria-hidden="true">{number}</span>
    <div className="candidate-step-content">
      <div className="candidate-step-meta"><span className="candidate-step-kind">{careerKinds[event.kind]}</span><time>{eventPeriod(event)}</time></div>
      <h4>{event.title || "Intitulé non renseigné"}</h4>
      {event.organization && <p className="candidate-step-org">{event.organization}</p>}
      {event.description && <p className="candidate-step-description">{event.description}</p>}
      {(overlaps || uncertain) && <p className="candidate-step-caution">{overlaps ? "Période simultanée possible" : "Ordre relatif incertain"}</p>}
      {event.evidence && <details className="candidate-step-proof"><summary>Preuve PDF · page {event.evidence.page}{event.evidence.block === undefined ? "" : ` · bloc ${event.evidence.block}`}</summary><pre className="extracted-text">{event.evidence.text}</pre></details>}
    </div>
  </li>;
}

function CandidateOverview({ candidate, apiReadOnly = false }: { candidate: Candidate; apiReadOnly?: boolean }) {
  const timeline = orderCareerEvents(candidate.careerEvents ?? []);
  const events = [...timeline.dated.map(({ event }) => event), ...timeline.undated];
  const work = events.filter((event) => event.kind === "employment" || event.kind === "internship");
  const education = events.filter((event) => event.kind === "education");
  const other = events.filter((event) => event.kind === "project" || event.kind === "certification");
  const skills = uniqueDisplaySkills(candidate.skills).filter((skill) => skill.trim());
  return <div className="candidate-overview-full">
    <div className="candidate-overview-summary" aria-label="Résumé du profil">
      <div><strong>{work.length || candidate.experiences.length}</strong><span>étapes professionnelles documentées</span></div>
      <div><strong>{education.length || (candidate.education ? 1 : 0)}</strong><span>formation{education.length === 1 ? "" : "s"} renseignée{education.length === 1 ? "" : "s"}</span></div>
      <div><strong>{skills.length}</strong><span>compétence{skills.length === 1 ? "" : "s"} renseignée{skills.length === 1 ? "" : "s"}</span></div>
    </div>
    <div className="candidate-overview-grid">
      <section className="candidate-info-card candidate-info-wide">
        <h3><BriefcaseBusiness size={17} /> Expériences et stages</h3>
        {work.length ? <ul className="candidate-facts">{work.map((event) => <li key={event.id}><strong>{event.title}</strong><span>{[event.organization, eventPeriod(event)].filter(Boolean).join(" · ")}</span></li>)}</ul>
          : candidate.experiences.length ? <ul className="candidate-facts">{candidate.experiences.map((item, index) => <li key={`${item.title}-${index}`}><strong>{item.title || "Fonction non renseignée"}</strong><span>{[item.company, item.period].filter(Boolean).join(" · ")}</span></li>)}</ul>
          : <p className="candidate-unknown">Aucune expérience documentée dans ce profil.</p>}
        {candidate.experienceYearsKnown !== false && <p className="candidate-fact-note">{candidate.years} ans d’expérience renseignés.</p>}
      </section>
      <section className="candidate-info-card">
        <h3><GraduationCap size={17} /> Formations</h3>
        {education.length ? <ul className="candidate-facts">{education.map((event) => <li key={event.id}><strong>{event.title}</strong><span>{[event.organization, eventPeriod(event)].filter(Boolean).join(" · ")}</span></li>)}</ul>
          : candidate.education ? <p>{candidate.education}</p> : <p className="candidate-unknown">Formation non renseignée.</p>}
      </section>
      <section className="candidate-info-card">
        <h3><ShieldCheck size={17} /> Compétences</h3>
        {skills.length ? <div className="candidate-skills">{skills.map((skill) => <Badge key={skill} tone="blue">{skill}</Badge>)}</div> : <p className="candidate-unknown">Compétences non renseignées.</p>}
      </section>
      {!!other.length && <section className="candidate-info-card candidate-info-wide">
        <h3><FileText size={17} /> Projets et certifications</h3>
        <ul className="candidate-facts candidate-facts-columns">{other.map((event) => <li key={event.id}><strong>{event.title}</strong><span>{[careerKinds[event.kind], event.organization, eventPeriod(event)].filter(Boolean).join(" · ")}</span></li>)}</ul>
      </section>}
      <section className="candidate-info-card candidate-info-wide">
        <h3><MapPin size={17} /> Coordonnées et disponibilités</h3>
        <div className="candidate-contact-grid">
          {candidate.city && <p><span>Localisation</span><strong>{candidate.city}</strong></p>}
          {(apiReadOnly || candidate.email) && <p><span>E-mail</span><strong>{candidate.email || "Non disponible"}</strong></p>}
          {(apiReadOnly || candidate.contact) && <p><span>Téléphone</span><strong>{candidate.contact || "Non disponible"}</strong></p>}
          {candidate.availability !== "Non renseignée" && <p><span>Disponibilité</span><strong>{candidate.availability}</strong></p>}
          {candidate.contract && <p><span>Contrat</span><strong>{candidate.contract}</strong></p>}
          {candidate.mode && <p><span>Mode de travail</span><strong>{candidate.mode}</strong></p>}
          {!!candidate.languages.length && <p><span>Langues</span><strong>{candidate.languages.join(" · ")}</strong></p>}
          {!apiReadOnly && !candidate.city && !candidate.email && !candidate.contact && candidate.availability === "Non renseignée" && !candidate.contract && !candidate.mode && !candidate.languages.length && <p className="candidate-unknown">Aucune coordonnée ou disponibilité renseignée.</p>}
        </div>
      </section>
      {candidate.bio.trim() && <section className="candidate-info-card candidate-info-wide"><h3>À propos</h3><p>{candidate.bio}</p></section>}
    </div>
  </div>;
}

function CandidateRoute({ candidate }: { candidate: Candidate }) {
  const timeline = orderCareerEvents(candidate.careerEvents ?? []);
  const rows = [...timeline.dated.map(({ event }) => event), ...timeline.undated];
  return <section className="candidate-route-list" aria-label="Parcours du candidat">
    <div className="candidate-route-heading"><div><span className="candidate-kicker">PARCOURS DOCUMENTÉ</span><h3>Les étapes du parcours</h3></div><span>{rows.length || candidate.experiences.length} étape{(rows.length || candidate.experiences.length) === 1 ? "" : "s"}</span></div>
    {rows.length ? <>
      <ol className="candidate-steps">{timeline.dated.map(({ event, overlaps, uncertain }, index) => <ProfileEvent key={event.id} event={event} number={index + 1} overlaps={overlaps} uncertain={uncertain} />)}</ol>
      {!!timeline.undated.length && <div className="candidate-undated"><h4>Dates à préciser</h4><p>Ces étapes sont conservées sans date de début inventée.</p><ol className="candidate-steps">{timeline.undated.map((event, index) => <ProfileEvent key={event.id} event={event} number={timeline.dated.length + index + 1} />)}</ol></div>}
    </> : candidate.experiences.length || candidate.education ? <div className="candidate-legacy-route">
      {candidate.experiences.map((item, index) => <article key={`${item.title}-${index}`} className="candidate-step-content"><span className="candidate-step-kind">Expérience</span><h4>{item.title || "Fonction non renseignée"}</h4><p>{[item.company, item.period].filter(Boolean).join(" · ")}</p>{item.description && <p className="candidate-step-description">{item.description}</p>}</article>)}
      {candidate.education && <article className="candidate-step-content"><span className="candidate-step-kind">Formation</span><p>{candidate.education}</p></article>}
    </div> : <p className="candidate-unknown">Aucune étape renseignée.</p>}
  </section>;
}

export function TalentDetail({
  candidate,
  match,
  compact = false,
  detailHref,
  showMatching = true,
  apiReadOnly = false,
  initialTab = "overview",
}: {
  candidate: Candidate;
  match: Match;
  role: Role;
  compact?: boolean;
  detailHref?: string;
  showMatching?: boolean;
  apiReadOnly?: boolean;
  initialTab?: "overview" | "career";
}) {
  const [tab, setTab] = useState<string>(initialTab);
  const [cv, setCv] = useState(false);
  const tabId = useId();
  const evaluated = match.breakdown.filter((part) => part.evaluated);
  const evaluatedPoints = evaluated.reduce((sum, part) => sum + part.points, 0);
  const evaluatedWeight = evaluated.reduce((sum, part) => sum + part.max, 0);
  return (
    <div
      className={`card talent-detail ${compact ? "talent-detail-compact" : ""}`}
    >
      <div className={compact ? "profile-top" : "candidate-hero"}>
        <Avatar name={candidate.name} color={candidate.color} size="lg" />
        <div className={compact ? "" : "candidate-hero-identity"}>
          {!compact && <span className="candidate-kicker">PROFIL CANDIDAT · PARCOURS DOCUMENTÉ</span>}
          <div className="name-line">
            <h2>{candidate.name || "Nom non extrait"}</h2>
            {candidate.cvValidated && (
              <CheckCircle2
                size={16}
                className="text-blue"
                aria-label={
                  candidate.source === "CV importé par le Conseiller"
                    ? "CV vérifié par le Conseiller"
                    : "CV validé par le candidat"
                }
              />
            )}
          </div>
          <p>{candidate.title || "Titre non extrait"}</p>
          <span className={compact ? "profile-location" : "candidate-hero-location"}>
            <MapPin size={15} />
            {candidate.city || "Localisation non extraite"}
            {compact && candidate.city && candidate.importMode !== "pdf-text" ? ", Maroc" : ""}
          </span>
          {!compact && <span className="candidate-hero-count">{candidate.careerEvents?.length ?? candidate.experiences.length} étape{(candidate.careerEvents?.length ?? candidate.experiences.length) === 1 ? "" : "s"} du parcours</span>}
        </div>
        {showMatching && <Score value={match.score} />}
      </div>
      <div className={compact ? "profile-actions" : "candidate-hero-actions"}>
        {(compact || candidate.availability !== "Non renseignée") && <StatusBadge status={candidate.availability} />}
        {!apiReadOnly && <Button variant="secondary" onClick={() => setCv(true)}>
          <FileText size={15} />
          Voir le CV
        </Button>}
      </div>
      <div className="tabs" role="tablist" aria-label="Informations candidat">
        {[
          ["overview", "Vue d’ensemble"],
          ...(showMatching ? [["matching", "Matching explicable"]] : []),
          ["experience", "Parcours"],
          ["career", "Parcours professionnel"],
        ].map(([value, label]) => (
          <button
            role="tab"
            id={`${tabId}-tab-${value}`}
            aria-controls={`${tabId}-panel-${value}`}
            aria-selected={tab === value}
            tabIndex={tab === value ? 0 : -1}
            key={value}
            onClick={() => setTab(value)}
            onKeyDown={(event) => {
              const tabs = showMatching
                ? ["overview", "matching", "experience", "career"]
                : ["overview", "experience", "career"];
              const index = tabs.indexOf(value);
              const next =
                event.key === "ArrowRight"
                  ? (index + 1) % tabs.length
                  : event.key === "ArrowLeft"
                    ? (index + tabs.length - 1) % tabs.length
                    : event.key === "Home"
                      ? 0
                      : event.key === "End"
                        ? tabs.length - 1
                        : -1;
              if (next < 0) return;
              event.preventDefault();
              setTab(tabs[next]);
              document.getElementById(`${tabId}-tab-${tabs[next]}`)?.focus();
            }}
          >
            {label}
          </button>
        ))}
      </div>
      <div
        role="tabpanel"
        id={`${tabId}-panel-${tab}`}
        aria-labelledby={`${tabId}-tab-${tab}`}
        tabIndex={0}
        className="profile-body"
      >
        {tab === "career" && (
          <CareerPath events={candidate.careerEvents ?? []} />
        )}
        {candidate.importMode === "pdf-text" && (
          <p className="muted small">
            Informations issues du texte PDF.{" "}
            {apiReadOnly ? "Preuves disponibles dans le parcours." : candidate.cvValidated
              ? "Vérifiées par le Conseiller."
              : "Non vérifiées par le Conseiller."}{" "}
            Les champs non extraits restent inconnus.
          </p>
        )}
        {tab === "overview" && (
          compact ? <>
            <div className="profile-overview">
              <div>
                <h3>Informations principales</h3>
                <ul className="info-list">
                  <li>
                    <BriefcaseBusiness />
                    {candidate.experienceYearsKnown === false
                      ? "Expérience non extraite"
                      : `${candidate.years} ans d’expérience`}
                  </li>
                  <li>
                    <MapPin />
                    {candidate.city || "Localisation non extraite"}
                    {candidate.importMode !== "pdf-text" ? ", Maroc" : ""}
                  </li>
                  <li>
                    <Clock3 />
                    Disponibilité : {candidate.availability.toLowerCase()}
                  </li>
                  <li>
                    <FileText />
                    {[candidate.contract, candidate.mode]
                      .filter(Boolean)
                      .join(" · ") || "Préférences non extraites"}
                  </li>
                </ul>
              </div>
              <div className="about-box">
                <h3>À propos</h3>
                <p>{candidate.bio}</p>
              </div>
            </div>
            <h3>Compétences principales</h3>
            <div className="skill-list spacious">
              {uniqueDisplaySkills(candidate.skills).map((skill) => (
                <Badge
                  key={skill}
                  tone={match.matched.includes(skill) ? "teal" : "blue"}
                >
                  {skill}
                </Badge>
              ))}
            </div>
            <h3>Formation & langues</h3>
            <p className="muted small leading-relaxed">{candidate.education}</p>
            <p className="muted small mt-2">
              {candidate.languages.join(" · ")}
            </p>
          </> : <CandidateOverview candidate={candidate} apiReadOnly={apiReadOnly} />
        )}
        {tab === "matching" && (
          <>
            <div className="matching-intro">
              <SparkIcon />
              <p>
                Indicateur d’adéquation simulé :{" "}
                <strong>{match.score} %</strong>. Ce score n’est pas une
                probabilité d’embauche.
              </p>
            </div>
            <p className="matching-summary" role="status">
              <strong>
                {evaluatedPoints} / {evaluatedWeight} points sur les critères
                évalués
              </strong>
              <span>
                {" "}
                + {100 - evaluatedWeight} points neutres pour les critères non
                précisés.
              </span>
              {evaluatedWeight === 0 && (
                <span>
                  {" "}
                  Aucun critère de matching n’est évalué pour cette recherche
                  textuelle.
                </span>
              )}
              <span>
                {" "}
                Règle demo-rules-1.0 · pondération 60 / 20 / 10 / 10 conservée.
              </span>
            </p>
            <div className="score-breakdown">
              {match.breakdown.map((part) => (
                <div
                  key={part.label}
                  className={
                    part.evaluated ? "criterion-evaluated" : "criterion-neutral"
                  }
                >
                  <div>
                    <strong>{part.label}</strong>
                    <span>
                      {part.evaluated
                        ? `${part.points} / ${part.max} points obtenus`
                        : `${part.points} points neutres`}
                    </span>
                  </div>
                  <div className="progress-track" aria-hidden="true">
                    <span
                      style={{ width: `${(part.points / part.max) * 100}%` }}
                    />
                  </div>
                  <p>
                    {part.evaluated ? "Évalué" : "Non précisé — non évalué"} ·{" "}
                    {candidate.experienceYearsKnown === false &&
                    part.label === "Expérience"
                      ? "Expérience non extraite : aucun point d’expérience si un minimum est demandé."
                      : part.explanation}
                  </p>
                </div>
              ))}
            </div>
            <div className="match-skills">
              <div>
                <h3>
                  <Check size={15} />
                  Compétences correspondantes
                </h3>
                <div className="skill-list">
                  {match.matched.length ? (
                    match.matched.map((s) => (
                      <Badge key={s} tone="green">
                        {s}
                      </Badge>
                    ))
                  ) : (
                    <span className="muted small">
                      Aucune compétence correspondante précisée.
                    </span>
                  )}
                </div>
              </div>
              <div>
                <h3>
                  <X size={15} />
                  Compétences à compléter
                </h3>
                <div className="skill-list">
                  {match.missing.length ? (
                    match.missing.map((s) => (
                      <Badge key={s} tone="amber">
                        {s}
                      </Badge>
                    ))
                  ) : (
                    <span className="muted small">
                      Aucun écart sur les compétences demandées.
                    </span>
                  )}
                </div>
              </div>
            </div>
            <DemoNote />
          </>
        )}
        {tab === "experience" && (
          compact ? <>
            <h3>Expérience professionnelle</h3>
            <div className="experience-timeline">
              {candidate.experiences.map((experience, i) => (
                <div key={i}>
                  <span className="timeline-dot" />
                  <div>
                    <div className="flex-between">
                      <strong>{experience.company}</strong>
                      <small>{experience.period}</small>
                    </div>
                    <p className="experience-title">{experience.title}</p>
                    <p className="muted small leading-relaxed">
                      {experience.description}
                    </p>
                  </div>
                </div>
              ))}
            </div>
            <h3>
              <GraduationCap size={16} className="inline-icon" />
              Formation
            </h3>
            <p className="muted small">{candidate.education}</p>
          </> : <CandidateRoute candidate={candidate} />
        )}
        <div className="provenance">
          <span>
            <ShieldCheck size={14} />
            Provenance : <strong>{apiReadOnly ? "Profil enregistré" : sourceLabel(candidate.source)}</strong>
            {candidate.importMode === "demonstration" && (
              <Badge tone="amber">Exemple fictif</Badge>
            )}
          </span>
          {!apiReadOnly && <span>
            Date de collecte ou dépôt :{" "}
            {formatDate(candidate.ingestedAt ?? candidate.updatedAt, true)}
          </span>}
          <StatusBadge status={profileStatus(candidate)} />
          {candidate.sourceUrl && (
            <span className="break-all">
              Profil LinkedIn :{" "}
              {/^https?:\/\//i.test(candidate.sourceUrl) ? (
                <a href={candidate.sourceUrl} target="_blank" rel="noopener noreferrer">{candidate.sourceUrl}</a>
              ) : candidate.sourceUrl}
            </span>
          )}
        </div>
        {compact && (
          <ActionLink
            variant="ghost"
            href={detailHref ?? `/app/talents/${candidate.id}`}
          >
            Ouvrir la fiche complète <ArrowRight size={15} />
          </ActionLink>
        )}
      </div>
      {cv && <CVViewer candidate={candidate} onClose={() => setCv(false)} />}
    </div>
  );
}
function SparkIcon() {
  return <span className="spark-letter">✦</span>;
}
export function TalentsPage({
  initialQuery = "",
}: {
  role: Role;
  initialQuery?: string;
}) {
  if (apiCandidatesEnabled) return <ApiTalentsPage />;
  return <DemoTalentsPage initialQuery={initialQuery} />;
}
function DemoTalentsPage({ initialQuery }: { initialQuery: string }) {
  const { data } = useDemo();
  const [query, setQuery] = useState(initialQuery);
  const [city, setCity] = useState("");
  const [source, setSource] = useState("");
  const [skill, setSkill] = useState("");
  const [minYears, setMinYears] = useState(0);
  const [status, setStatus] = useState("");
  const candidates = data.candidates.filter(
    (c) =>
      normalize(`${c.name} ${c.title} ${c.skills.join(" ")}`).includes(
        normalize(query),
      ) &&
      (!city || c.city === city) &&
      (!source || c.source === source) &&
      (!skill || c.skills.some((s) => normalize(s) === normalize(skill))) &&
      c.years >= minYears &&
      (!status ||
        (status === "CV vérifié"
          ? c.cvValidated
          : profileStatus(c) === status)),
  );
  return (
    <div className="demo-talents-page">
      <PageHeader
        eyebrow="VOTRE VIVIER DE COMPÉTENCES"
        title="La base de talents"
        description="Explorez les profils de démonstration et leurs parcours."
        action={
          <div className="directory-heading-actions"><span className="directory-total"><strong>{data.candidates.length}</strong><span>profils</span></span><ActionLink href={`/app/recherche`}><Search size={17} />Recherche intelligente</ActionLink></div>
        }
      />
      <Card className="directory-surface">
        <div className="filter-toolbar">
          <div className="input-with-icon">
            <Search size={17} />
            <input
              aria-label="Rechercher dans les talents"
              placeholder="Nom, métier ou compétence…"
              value={query}
              onChange={(e) => setQuery(e.target.value)}
            />
          </div>
          <select
            aria-label="Filtrer les talents par ville"
            value={city}
            onChange={(e) => setCity(e.target.value)}
          >
            <option value="">Toutes les villes</option>
            {cities.map((c) => (
              <option key={c}>{c}</option>
            ))}
          </select>
          <select
            aria-label="Filtrer par provenance"
            value={source}
            onChange={(e) => setSource(e.target.value)}
          >
            <option value="">Toutes les provenances</option>
            {[
              "CV déposé",
              "CV importé par le Conseiller",
              "Collecte démo",
              "Profil direct",
            ].map((s) => (
              <option key={s} value={s}>
                {sourceLabel(s as Candidate["source"])}
              </option>
            ))}
          </select>
          <select
            aria-label="Filtrer les talents par compétence"
            value={skill}
            onChange={(e) => setSkill(e.target.value)}
          >
            <option value="">Toutes les compétences</option>
            {Array.from(
              new Set([
                ...knownSkills,
                ...data.candidates.flatMap((c) => c.skills),
              ]),
            )
              .sort()
              .map((s) => (
                <option key={s}>{s}</option>
              ))}
          </select>
          <select
            aria-label="Filtrer les talents par expérience"
            value={minYears}
            onChange={(e) => setMinYears(Number(e.target.value))}
          >
            <option value={0}>Toutes les expériences</option>
            {[1, 2, 3, 5, 8].map((n) => (
              <option key={n} value={n}>
                {n} ans minimum
              </option>
            ))}
          </select>
          <select
            aria-label="Filtrer les talents par statut"
            value={status}
            onChange={(e) => setStatus(e.target.value)}
          >
            <option value="">Tous les statuts</option>
            <option>Normalisé</option>
            <option>CV vérifié</option>
          </select>
        </div>
        <div className="results-caption">
          <strong>
            {candidates.length} talent{candidates.length !== 1 ? "s" : ""}
          </strong>
          <span>Profils de démonstration</span>
        </div>
        <div className="talent-grid">
          {candidates.map((c) => (
            <article className="talent-card" key={c.id}>
              <div className="directory-card-head"><Avatar name={c.name} color={c.color} /><div className="directory-identity"><h3>{c.name || "Nom non extrait"}</h3><p>{c.title || "Titre non extrait"}</p></div><Badge tone={c.availability === "Immédiate" ? "green" : "gray"}>{c.availability}</Badge></div>
              <div className="talent-meta">
                <span>
                  <MapPin size={13} />
                  {c.city}
                </span>
                <span>
                  {c.experienceYearsKnown === false
                    ? "Expérience non extraite"
                    : `${c.years} ans d’expérience`}
                </span>
              </div>
              <div className="skill-list">
                {uniqueDisplaySkills(c.skills).slice(0, 4).map((skill) => (
                  <Badge key={skill} tone="blue">
                    {skill}
                  </Badge>
                ))}
              </div>
              <div className="talent-card-footer">
                <span>{sourceLabel(c.source)}</span>
                <Link className="text-link" href={`/app/talents/${c.id}`}>
                  Voir le profil <ArrowRight size={14} />
                </Link>
              </div>
            </article>
          ))}
        </div>
        {!candidates.length && (
          <Empty
            description="Essayez une autre ville, un autre mot-clé ou une autre provenance."
            action={
              <Button
                variant="secondary"
                onClick={() => {
                  setQuery("");
                  setCity("");
                  setSource("");
                  setSkill("");
                  setMinYears(0);
                  setStatus("");
                }}
              >
                Réinitialiser les filtres
              </Button>
            }
          />
        )}
      </Card>
    </div>
  );
}
export function TalentPage({
  role,
  id,
  initialQuery,
  searchFilters,
}: {
  role: Role;
  id: string;
  initialQuery?: string;
  initialJobId?: string;
  searchFilters?: SearchFilters;
}) {
  if (apiCandidatesEnabled) return <ApiTalentPage id={id} role={role} />;
  return <DemoTalentPage role={role} id={id} initialQuery={initialQuery} searchFilters={searchFilters} />;
}
function DemoTalentPage({ role, id, initialQuery, searchFilters }: {
  role: Role; id: string; initialQuery?: string; searchFilters?: SearchFilters;
}) {
  const { data } = useDemo();
  const candidate = data.candidates.find((c) => c.id === id);
  if (!candidate)
    return (
      <Empty
        title="Profil introuvable"
        description="Ce profil n’existe pas dans cette démonstration locale."
        action={<ActionLink href="/app/talents">Retour aux talents</ActionLink>}
      />
    );
  return (
    <div className="candidate-detail-page">
      <Link
        href={
          initialQuery
            ? `/app/recherche?${searchContext(initialQuery, searchFilters)}`
            : "/app/talents"
        }
        className="back-link"
      >
        <ArrowLeft size={16} />
        {initialQuery ? "Retour aux résultats" : "Retour à la base de talents"}
      </Link>
      <PageHeader
        title="Fiche candidat"
        description="Un parcours professionnel, une provenance traçable."
      />
      {candidate.cvName && (
        <ActionLink
          href={`/app/importer-cv?reanalyze=${encodeURIComponent(candidate.id)}`}
          variant="secondary"
        >
          Réanalyser le CV
        </ActionLink>
      )}
      {candidate.importMode === "pdf-text" &&
        (!candidate.careerEvents?.length ||
          candidate.processingStatus === "Brut") && (
          <p role="status">
            Extraction du parcours incomplète. Réanalysez le PDF pour compléter
            le parcours de ce même profil.
          </p>
        )}
      <div className="profile-context">
        <p className="muted">
          {initialQuery
            ? `Contexte de recherche : ${initialQuery}`
            : "Consultation du profil · Aucune recherche active, aucun critère évalué."}
        </p>
        <DemoNote />
      </div>
      <TalentDetail
        candidate={candidate}
        match={scoreCandidate(candidate, parseQuery(initialQuery ?? ""))}
        role={role}
        showMatching={!!initialQuery}
      />
    </div>
  );
}
