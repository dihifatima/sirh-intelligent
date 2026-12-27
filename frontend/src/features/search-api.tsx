"use client";

import Link from "next/link";
import { useEffect, useState, type FormEvent } from "react";
import {
  ArrowRight,
  Check,
  ChevronDown,
  Lightbulb,
  MapPin,
  Search,
  X,
} from "lucide-react";
import { Avatar, Badge, Button, Empty } from "@/components/ui";
import type { SearchFilters } from "@/lib/types";
import {
  searchV2,
  type AtomResultV2,
  type AtomVerdictV2,
  type CandidateFinalStatusV2,
  type ClarificationAnswerV2,
  type ClarificationOptionV2,
  type DecisionMethodV2,
  type DurationAuditV2,
  type EvidenceReferenceV2,
  type OperationalStatusV2,
  type PlanAtomV2,
  type PlanGroupV2,
  type SearchPlanV2,
  type SearchV2Request,
  type VerifiedCandidateEntryV2,
  type VerifiedSearchV2Result,
} from "@/services/verified-search-api";

export function initialSearchText(query: string, filters?: SearchFilters): string {
  const parts = [query.trim()];
  if (filters?.skill) parts.push(`Compétence obligatoire : ${filters.skill}`);
  if (filters?.city) parts.push(`Réside à ${filters.city}`);
  if (filters?.minYears) parts.push(`Au moins ${filters.minYears} ans d'expérience professionnelle`);
  if (filters?.availability) parts.push(`Disponibilité : ${filters.availability}`);
  return parts.filter(Boolean).join(". ");
}

export function toSearchV2Request(
  query: string,
  options: Partial<Omit<SearchV2Request, "query">> = {},
): SearchV2Request {
  const req: SearchV2Request = {
    query: query.trim(),
    page: options.page ?? 0,
    size: options.size ?? 20,
  };
  if (options.clarifications && options.clarifications.length > 0) {
    req.clarifications = options.clarifications;
  }
  if (options.forceReady) {
    req.forceReady = true;
  }
  if (options.asOf && options.asOf.trim()) req.asOf = options.asOf.trim();
  if (options.maxCandidatesToVerify && options.maxCandidatesToVerify > 0) {
    req.maxCandidatesToVerify = options.maxCandidatesToVerify;
  }
  if (options.maxPaidModelCalls !== undefined && options.maxPaidModelCalls >= 0) {
    req.maxPaidModelCalls = options.maxPaidModelCalls;
  }
  return req;
}

export function toVerifiedRequest(query: string, page = 0): SearchV2Request {
  return toSearchV2Request(query, { page, size: 20 });
}

const quickExamples = [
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
  {
    label: "(Java + Spring) ou (Python + Django)",
    query:
      "Compétences en (Java et Spring Boot) ou (Python et Django), basé à Casablanca",
  },
  {
    label: "Docker & CI/CD · sans PHP",
    query: "Ingénieur DevOps avec Docker et CI/CD, sans PHP, anglais B2 minimum",
  },
  {
    label: "Junior React / TypeScript (EN)",
    query:
      "Junior React and TypeScript developer with project or internship experience, ideally PostgreSQL",
  },
];

const verdictLabels: Record<AtomVerdictV2, { label: string; tone: string }> = {
  satisfied: { label: "Établi", tone: "green" },
  not_established: { label: "Non établi", tone: "gray" },
  uncertain: { label: "À confirmer", tone: "amber" },
};

const decisionMethodLabels: Record<DecisionMethodV2, string> = {
  deterministic: "Déterministe",
  model_assisted: "Analyse contextuelle",
  skipped_short_circuit: "Court-circuité",
  unassessed_preference: "Préférence non évaluée",
  deferred_budget: "Reporté (budget)",
  unresolved_no_evidence: "Aucune preuve",
  technical_error: "Erreur technique",
};

const finalStatusMeta: Record<CandidateFinalStatusV2, { label: string; tone: string }> = {
  matched: { label: "Critères établis", tone: "green" },
  needs_review: { label: "À revoir", tone: "amber" },
  partial_match: { label: "Correspondance partielle", tone: "blue" },
  not_matched: { label: "Non retenu", tone: "gray" },
  incomplete: { label: "Évaluation incomplète", tone: "amber" },
};

const operationalStatusMeta: Record<OperationalStatusV2, { label: string; tone: string }> = {
  completed: { label: "Terminé", tone: "green" },
  deferred_budget: { label: "Reporté (budget)", tone: "amber" },
  technical_error: { label: "Incident technique", tone: "red" },
  stale_revision: { label: "Profil mis à jour", tone: "amber" },
  not_found: { label: "Profil introuvable", tone: "gray" },
  unauthorized: { label: "Accès refusé", tone: "red" },
  unprocessed: { label: "Non inspecté", tone: "gray" },
};

const clarificationReasonLabels: Record<string, string> = {
  ambiguous_experience_scope: "Périmètre d’expérience",
  ambiguous_location_origin_vs_residence: "Résidence ou origine",
  job_location_not_residence: "Lieu du poste vs résidence",
  unsupported_origin_criterion: "Origine non prise en charge",
  preferences_only: "Critère obligatoire requis",
  conflicting_constraints: "Critères contradictoires",
  no_valid_recruitment_criteria: "Critères à préciser",
  unsupported_criteria: "Critère non pris en charge",
  unsupported_fractional_duration: "Durée exacte requise",
  ambiguous_duration_pooling: "Durée séparée ou cumulée",
  ambiguous_negation: "Exclusion à préciser",
  complexity_limit_exceeded: "Requête trop complexe",
  ambiguous_query: "Demande ambiguë",
  underspecified_role: "Rôle à préciser",
};

const sectionLabels: Record<string, string> = {
  identity: "Identité",
  summary: "Résumé",
  experience: "Expérience",
  project: "Projet",
  skills: "Compétences",
  education: "Formation",
  languages: "Langues",
  certifications: "Certifications",
  other: "Autre",
};

const relationshipLabels: Record<string, string> = {
  employment: "Emploi salarié",
  internship: "Stage",
  apprenticeship: "Alternance",
  freelance: "Freelance",
};

const comparisonSymbols: Record<DurationAuditV2["comparison"], string> = {
  eq: "=",
  gte: "≥",
  gt: ">",
  lte: "≤",
  lt: "<",
};

function formatAtomLabel(atom: PlanAtomV2): string {
  const spanText = atom.source_spans
    .map((span) => span.text.trim())
    .filter(Boolean)
    .join(" · ");
  if (spanText) return spanText;
  const cond = atom.condition;
  const display =
    (typeof cond.display_name === "string" && cond.display_name) ||
    (typeof cond.subject_display === "string" && cond.subject_display) ||
    (typeof cond.normalized_text === "string" && cond.normalized_text) ||
    (typeof cond.city_display === "string" && cond.city_display) ||
    (typeof cond.canonical_key === "string" && cond.canonical_key);
  return display || atom.id;
}

function formatPages(pages: number[]): string {
  const unique = [...new Set(pages.filter((page) => Number.isInteger(page) && page > 0))].sort(
    (a, b) => a - b,
  );
  if (!unique.length) return "";
  return `page${unique.length > 1 ? "s" : ""} ${unique.join(", ")}`;
}

function formatEvidenceMeta(ref: EvidenceReferenceV2, showTechDetails: boolean): string {
  const parts = [sectionLabels[ref.section] ?? ref.section];
  if (ref.relationship && relationshipLabels[ref.relationship]) {
    parts.push(relationshipLabels[ref.relationship]);
  }
  const pageText = formatPages(ref.pages);
  if (pageText) parts.push(pageText);
  if (showTechDetails && ref.block_ids.length > 0) {
    parts.push(`bloc${ref.block_ids.length > 1 ? "s" : ""} #${ref.block_ids.join(", #")}`);
  }
  return parts.join(" · ");
}

function formatDurationAudit(audit: DurationAuditV2): string {
  const op = comparisonSymbols[audit.comparison] ?? audit.comparison;
  const possible =
    audit.possible_months !== null
      ? `${audit.possible_months} mois max.`
      : `≥ ${audit.known_possible_months} mois (dates partielles)`;
  return `Durée vérifiée : ${audit.guaranteed_months} mois (${possible}) · Exigé : ${op} ${audit.threshold_months} mois`;
}

const SEARCH_STAGES = [
  {
    id: "plan",
    label: "Lecture",
    headline: "Décryptage de votre demande…",
    detail: "Identification des critères obligatoires, préférences et règles logiques.",
    atMs: 0,
  },
  {
    id: "retrieve",
    label: "Exploration",
    headline: "Exploration de la base de talents…",
    detail: "Croisement des expériences, compétences et similarité sémantique.",
    atMs: 1700,
  },
  {
    id: "verify",
    label: "Preuves",
    headline: "Vérification sur les passages réels des CV…",
    detail: "Chaque critère est contrôlé mot pour mot avant d’être validé.",
    atMs: 3900,
  },
  {
    id: "rank",
    label: "Classement",
    headline: "Préparation des profils et justificatifs…",
    detail: "Tri final par pertinence avec les citations prêtes à lire.",
    atMs: 7000,
  },
] as const;

const SEARCH_WAITING_TIPS = [
  "Chaque critère validé est accompagné de la citation exacte tirée du CV ou du profil LinkedIn.",
  "Les stages, projets et emplois salariés sont toujours distingués dans le calcul des durées.",
  "Astuce : ajoutez « idéalement Docker » pour en faire un bonus sans écarter de bons profils.",
  "Les profils importés depuis LinkedIn et vos CV PDF sont comparés dans le même classement.",
  "Si une demande est ambiguë, vous pourrez affiner en un clic sans tout réécrire.",
];

const QUERY_STOP_WORDS = new Set([
  "je", "cherche", "recherche", "profil", "profils", "candidat", "candidats",
  "avec", "sans", "pour", "dans", "base", "basé", "basée", "minimum", "moins",
  "plus", "idealement", "idéalement", "serait", "experience", "expérience",
  "pratique", "salariee", "salariée", "professionnelle", "developpeur", "développeur",
  "developpeuse", "développeuse", "ingenieur", "ingénieur", "looking", "developer",
  "engineer", "with", "from", "that", "have", "years", "year", "ans", "mois",
]);

const KNOWN_PHRASE_PATTERNS: Array<{ re: RegExp; label: string }> = [
  { re: /\bspring\s*boot\b/i, label: "Spring Boot" },
  { re: /\bnext\.?js\b/i, label: "Next.js" },
  { re: /\breact\s+native\b/i, label: "React Native" },
  { re: /\bnode\.?js\b/i, label: "Node.js" },
  { re: /\bfull\s*-?\s*stack\b/i, label: "Full Stack" },
  { re: /\bback\s*-?\s*end\b/i, label: "Backend" },
  { re: /\bfront\s*-?\s*end\b/i, label: "Frontend" },
  { re: /\bpostgresql\b|\bpostgres\b/i, label: "PostgreSQL" },
  { re: /\btypescript\b/i, label: "TypeScript" },
  { re: /\bjavascript\b/i, label: "JavaScript" },
  { re: /\bpython\b/i, label: "Python" },
  { re: /\bkotlin\b/i, label: "Kotlin" },
  { re: /\bjava\b(?!script)/i, label: "Java" },
  { re: /\breact\b(?!\s+native)/i, label: "React" },
  { re: /\bdocker\b/i, label: "Docker" },
  { re: /\bkubernetes\b/i, label: "Kubernetes" },
  { re: /\bangular\b/i, label: "Angular" },
  { re: /\bvue\.?js\b|\bvue\b/i, label: "Vue.js" },
  { re: /\bdjango\b/i, label: "Django" },
  { re: /\bfastapi\b/i, label: "FastAPI" },
  { re: /\baws\b/i, label: "AWS" },
  { re: /\bci\s*\/\s*cd\b/i, label: "CI/CD" },
  { re: /\b\d+\s*(?:ans?|mois|years?|months?)\b/i, label: "" },
  { re: /\b[ABC][12]\b/, label: "" },
];

function extractQuerySignals(query: string): string[] {
  const found: string[] = [];
  const seen = new Set<string>();
  const push = (value: string) => {
    const clean = value.trim();
    const key = clean.toLowerCase();
    if (!clean || seen.has(key)) return;
    seen.add(key);
    found.push(clean);
  };

  for (const { re, label } of KNOWN_PHRASE_PATTERNS) {
    const match = query.match(re);
    if (match) {
      push(label || match[0]);
      if (found.length >= 5) return found;
    }
  }

  for (const token of query.split(/[\s,;()]+/)) {
    const clean = token.replace(/^[’'"«».:!?-]+|[’'"«».:!?-]+$/g, "");
    if (clean.length < 4) continue;
    if (QUERY_STOP_WORDS.has(clean.toLowerCase())) continue;
    push(clean);
    if (found.length >= 5) break;
  }
  return found;
}

function DossierScannerArt() {
  return (
    <div className="v2-scanner-art" aria-hidden="true">
      <svg viewBox="0 0 56 56" width="56" height="56" fill="none">
        {/* Back dossier card */}
        <rect
          x="14"
          y="7"
          width="30"
          height="38"
          rx="6"
          fill="#eef4ff"
          stroke="#c9dcfa"
          strokeWidth="1.5"
          className="v2-scanner-card-back"
        />
        {/* Front dossier card */}
        <g className="v2-scanner-card-front">
          <rect
            x="9"
            y="12"
            width="30"
            height="38"
            rx="6"
            fill="#ffffff"
            stroke="#2868ea"
            strokeWidth="1.6"
          />
          <circle cx="17.5" cy="21" r="3.2" fill="#dbeafe" />
          <rect x="23" y="18.8" width="11" height="2.4" rx="1.2" fill="#93b4f5" />
          <rect x="23" y="23" width="7.5" height="2" rx="1" fill="#d4e2f7" />
          <rect x="14" y="29.5" width="20" height="2.2" rx="1.1" fill="#e2eaf5" />
          <rect x="14" y="34.5" width="16" height="2.2" rx="1.1" fill="#e2eaf5" />
          <rect x="14" y="39.5" width="12" height="2.2" rx="1.1" fill="#e2eaf5" />
          {/* Moving scan line */}
          <rect
            x="11"
            y="16"
            width="26"
            height="2.4"
            rx="1.2"
            fill="#2868ea"
            className="v2-scanner-beam"
          />
        </g>
        {/* Live verified check dot */}
        <g className="v2-scanner-badge">
          <circle cx="42" cy="40" r="7.5" fill="#2868ea" />
          <path
            d="M38.8 40.1L41 42.3L45.4 37.9"
            stroke="#ffffff"
            strokeWidth="1.9"
            strokeLinecap="round"
            strokeLinejoin="round"
          />
        </g>
      </svg>
    </div>
  );
}

function SearchResultsSkeleton({ query }: { query: string }) {
  const [elapsedMs, setElapsedMs] = useState(0);
  const [tipOffset, setTipOffset] = useState(0);

  useEffect(() => {
    const startedAt = Date.now();
    const timer = window.setInterval(() => {
      setElapsedMs(Date.now() - startedAt);
    }, 120);
    return () => window.clearInterval(timer);
  }, [query]);

  let stageIndex = 0;
  for (let i = SEARCH_STAGES.length - 1; i >= 0; i--) {
    if (elapsedMs >= SEARCH_STAGES[i].atMs) {
      stageIndex = i;
      break;
    }
  }
  const stage = SEARCH_STAGES[stageIndex];
  const signals = extractQuerySignals(query);
  const elapsedSec = elapsedMs / 1000;
  const progressPct = Math.min(93, Math.round(94 * (1 - Math.exp(-elapsedSec / 4.8)) + 4));
  const seed = query.length % SEARCH_WAITING_TIPS.length;
  const autoTipStep = Math.floor(elapsedMs / 3600);
  const tipIndex = (seed + autoTipStep + tipOffset) % SEARCH_WAITING_TIPS.length;
  const scanningCardIdx = Math.floor(elapsedMs / 1700) % 3;

  return (
    <div
      className="v2-search-skeleton"
      role="status"
      aria-live="polite"
      aria-label={`${stage.headline} ${stage.detail}`}
    >
      <section className="v2-loader-stage-card">
        <div className="v2-loader-progress-track" aria-hidden="true">
          <div
            className="v2-loader-progress-bar"
            style={{ width: `${progressPct}%` }}
          />
        </div>

        <div className="v2-loader-top">
          <DossierScannerArt />
          <div className="v2-loader-copy">
            <div className="v2-loader-title-row">
              <strong key={stage.id} className="v2-loader-headline">
                {stage.headline}
              </strong>
              <span className="v2-loader-timer" aria-hidden="true">
                {elapsedSec.toFixed(1).replace(".", ",")} s
              </span>
            </div>
            <p key={`${stage.id}-detail`} className="v2-loader-detail">
              {stage.detail}
            </p>
          </div>
        </div>

        <ol className="v2-loader-steps" aria-label="Étapes de recherche">
          {SEARCH_STAGES.map((step, idx) => {
            const isDone = idx < stageIndex;
            const isActive = idx === stageIndex;
            return (
              <li
                key={step.id}
                className={`v2-loader-step ${isDone ? "is-done" : ""} ${isActive ? "is-active" : ""}`}
              >
                <span className="v2-loader-step-dot" aria-hidden="true">
                  {isDone ? <Check size={11} strokeWidth={3} /> : idx + 1}
                </span>
                <span>{step.label}</span>
              </li>
            );
          })}
        </ol>

        {signals.length > 0 && (
          <div className="v2-loader-signals" aria-label="Critères repérés dans votre demande">
            <span className="v2-loader-signals-label">Repérés :</span>
            {signals.map((signal, idx) => (
              <span
                key={signal}
                className="v2-loader-signal-pill"
                style={{ animationDelay: `${idx * 70}ms` }}
              >
                {signal}
              </span>
            ))}
          </div>
        )}

        <button
          type="button"
          className="v2-loader-tip"
          onClick={() => setTipOffset((prev) => prev + 1)}
          title="Cliquer pour voir une autre astuce"
        >
          <Lightbulb size={14} aria-hidden="true" className="v2-loader-tip-icon" />
          <span key={tipIndex} className="v2-loader-tip-text">
            {SEARCH_WAITING_TIPS[tipIndex]}
          </span>
          <span className="v2-loader-tip-counter" aria-hidden="true">
            {tipIndex + 1}/{SEARCH_WAITING_TIPS.length}
          </span>
        </button>
      </section>

      <div className="v2-skeleton-cards" aria-hidden="true">
        {[0, 1, 2].map((idx) => (
          <div
            key={idx}
            className={`v2-result-card v2-skel-card ${scanningCardIdx === idx ? "is-scanning" : ""}`}
            style={{ animationDelay: `${idx * 85}ms` }}
          >
            <div className="v2-result-head">
              <div className="v2-skel v2-skel-avatar" />
              <div className="v2-skel-identity">
                <div className="v2-skel v2-skel-name" />
                <div className="v2-skel v2-skel-city" />
              </div>
              <div className="v2-skel v2-skel-badge" />
            </div>
            <div className="v2-skel-rows">
              <div className="v2-skel-row">
                <div className="v2-skel v2-skel-line-md" />
                <div className="v2-skel v2-skel-line-lg" />
                <div className="v2-skel v2-skel-quote" />
              </div>
              <div className="v2-skel-row">
                <div className="v2-skel v2-skel-line-sm" />
                <div className="v2-skel v2-skel-line-md" />
              </div>
            </div>
          </div>
        ))}
      </div>
    </div>
  );
}

function PlanGroupRow({
  group,
  atomsById,
  preference,
}: {
  group: PlanGroupV2;
  atomsById: Map<string, PlanAtomV2>;
  preference: boolean;
}) {
  return (
    <li className="v2-criteria-item">
      <span className={`v2-criteria-kind ${preference ? "is-pref" : ""}`}>
        {preference ? "Souhaité" : "Obligatoire"}
      </span>
      <span className="v2-criteria-expr">
        {group.any_of.map((branch, branchIdx) => (
          <span key={`${group.id}-b-${branchIdx}`}>
            {branchIdx > 0 && <strong className="v2-logic-op"> ou </strong>}
            {branch.all_of.map((atomId, atomIdx) => {
              const atom = atomsById.get(atomId);
              return (
                <span key={`${group.id}-${branchIdx}-${atomId}`}>
                  {atomIdx > 0 && <strong className="v2-logic-op"> et </strong>}
                  {atom?.polarity === "exclude" ? "sans " : ""}
                  {atom ? formatAtomLabel(atom) : atomId}
                </span>
              );
            })}
          </span>
        ))}
      </span>
    </li>
  );
}

function UnderstoodCriteriaPanel({ plan }: { plan: SearchPlanV2 }) {
  const atomsById = new Map(plan.atoms.map((atom) => [atom.id, atom]));
  return (
    <section className="v2-criteria-strip" aria-label="Critères compris">
      <h2 className="v2-criteria-heading">Critères retenus pour cette recherche</h2>
      <ul className="v2-criteria-list">
        {plan.required_groups.map((group) => (
          <PlanGroupRow key={group.id} group={group} atomsById={atomsById} preference={false} />
        ))}
        {plan.preference_groups.map((group) => (
          <PlanGroupRow key={group.id} group={group} atomsById={atomsById} preference />
        ))}
      </ul>
      {plan.shared_activity_constraints.length > 0 && (
        <p className="v2-criteria-shared">
          <strong>Même expérience ou projet exigé :</strong>{" "}
          {plan.shared_activity_constraints
            .map((constraint) =>
              constraint.atom_ids
                .map((id) => {
                  const atom = atomsById.get(id);
                  return atom ? formatAtomLabel(atom) : id;
                })
                .join(" + "),
            )
            .join(" ; ")}
        </p>
      )}
    </section>
  );
}

function AtomVerdictRow({
  atomResult,
  atom,
  showTechDetails,
}: {
  atomResult: AtomResultV2;
  atom?: PlanAtomV2;
  showTechDetails: boolean;
}) {
  const verdict = atomResult.verdict
    ? verdictLabels[atomResult.verdict]
    : { label: "Non évalué", tone: "gray" };

  return (
    <li className="v2-verdict-row">
      <div className="v2-verdict-top">
        <span className="v2-verdict-label">{atom ? formatAtomLabel(atom) : atomResult.atom_id}</span>
        <div className="v2-verdict-badges">
          {showTechDetails && (
            <Badge tone="gray">
              {decisionMethodLabels[atomResult.decision_method] ?? atomResult.decision_method}
            </Badge>
          )}
          <Badge tone={verdict.tone}>{verdict.label}</Badge>
        </div>
      </div>
      <p className="v2-verdict-explanation">{atomResult.explanation}</p>
      {atomResult.duration_audit && (
        <p className="v2-verdict-duration">
          {formatDurationAudit(atomResult.duration_audit)}
          {atomResult.duration_audit.subject_limitation
            ? ` — ${atomResult.duration_audit.subject_limitation}`
            : ""}
        </p>
      )}
      {atomResult.evidence.length > 0 && (
        <div className="v2-excerpt-list">
          {atomResult.evidence.map((ref, idx) => (
            <blockquote key={`${ref.evidence_id}-${idx}`} className="v2-excerpt">
              <cite>{formatEvidenceMeta(ref, showTechDetails)}</cite>
              <p>{ref.quote}</p>
            </blockquote>
          ))}
        </div>
      )}
    </li>
  );
}

function V2CandidateCard({
  candidate,
  atomsById,
  showTechDetails,
}: {
  candidate: VerifiedCandidateEntryV2;
  atomsById: Map<string, PlanAtomV2>;
  showTechDetails: boolean;
}) {
  const isOperational = candidate.operationalStatus !== "completed";
  const badge =
    isOperational || !candidate.finalStatus
      ? operationalStatusMeta[candidate.operationalStatus]
      : finalStatusMeta[candidate.finalStatus];

  const summaryBits = [
    `${candidate.satisfiedRequiredGroups}/${candidate.totalRequiredGroups} critère${candidate.totalRequiredGroups > 1 ? "s" : ""} obligatoire${candidate.totalRequiredGroups > 1 ? "s" : ""}`,
    candidate.totalPreferenceGroups > 0
      ? `${candidate.satisfiedPreferenceGroups}/${candidate.totalPreferenceGroups} préférence${candidate.totalPreferenceGroups > 1 ? "s" : ""}`
      : null,
  ].filter(Boolean);

  return (
    <article className={`v2-result-card ${isOperational ? "is-operational" : ""}`}>
      <div className="v2-result-head">
        <Avatar name={candidate.candidateName || "?"} color="blue" />
        <div className="v2-result-identity">
          <h3>{candidate.candidateName || "Nom non renseigné"}</h3>
          <p className="v2-result-sub">
            <MapPin size={13} aria-hidden="true" />
            <span>{candidate.candidateCity || "Ville non précisée"}</span>
            <span aria-hidden="true">·</span>
            <span>{summaryBits.join(" · ")}</span>
          </p>
        </div>
        <div className="v2-result-actions">
          <Badge tone={badge.tone}>{badge.label}</Badge>
          <Link className="v2-profile-link" href={`/app/talents/${candidate.candidateId}`}>
            Voir le profil <ArrowRight size={14} aria-hidden="true" />
          </Link>
        </div>
      </div>

      {showTechDetails && (
        <p className="v2-result-tech">
          Position #{candidate.fusedPosition} · RRF {candidate.rrfScore.toFixed(4)}
          {candidate.retrievedBySql ? ` · SQL #${candidate.sqlRank ?? "—"}` : ""}
          {candidate.retrievedBySemantic ? ` · Sémantique #${candidate.semanticRank ?? "—"}` : ""}
          {candidate.paidModelAttempts > 0
            ? ` · ${candidate.paidModelAttempts} appel IA`
            : " · Vérification déterministe"}
          {candidate.evidenceTruncated
            ? ` · Preuves tronquées (${candidate.omittedEvidenceIds.length} omises)`
            : ""}
        </p>
      )}

      {isOperational && (
        <div className="v2-operational-note" role="status">
          <strong>Vérification interrompue :</strong>{" "}
          {candidate.errorMessage ||
            "L’analyse complète n’a pas pu aboutir ; aucun verdict négatif n’a été émis."}
        </div>
      )}

      {candidate.atomResults.length > 0 && (
        <ul className="v2-verdict-list">
          {candidate.atomResults.map((atomResult) => (
            <AtomVerdictRow
              key={atomResult.atom_id}
              atomResult={atomResult}
              atom={atomsById.get(atomResult.atom_id)}
              showTechDetails={showTechDetails}
            />
          ))}
        </ul>
      )}

      {candidate.sharedActivityResults.length > 0 && (
        <div className="v2-shared-results">
          <span className="v2-shared-title">Vérification sur une même activité</span>
          <ul>
            {candidate.sharedActivityResults.map((shared) => {
              const sharedVerdict = shared.verdict
                ? verdictLabels[shared.verdict]
                : { label: "Non évalué", tone: "gray" };
              return (
                <li key={shared.constraint_id}>
                  <Badge tone={sharedVerdict.tone}>{sharedVerdict.label}</Badge>
                  <span>{shared.explanation}</span>
                </li>
              );
            })}
          </ul>
        </div>
      )}
    </article>
  );
}

function CandidateBucketSection({
  title,
  candidates,
  atomsById,
  showTechDetails,
  operational = false,
}: {
  title: string;
  candidates: VerifiedCandidateEntryV2[];
  atomsById: Map<string, PlanAtomV2>;
  showTechDetails: boolean;
  operational?: boolean;
}) {
  if (candidates.length === 0) return null;
  return (
    <details className={`v2-bucket ${operational ? "is-operational" : ""}`}>
      <summary>
        <ChevronDown size={16} aria-hidden="true" className="v2-bucket-chevron" />
        <span>{title}</span>
        <span className="v2-bucket-count">{candidates.length}</span>
      </summary>
      <div className="v2-bucket-list">
        {candidates.map((candidate) => (
          <V2CandidateCard
            key={`${candidate.candidateId}-${candidate.fusedPosition}`}
            candidate={candidate}
            atomsById={atomsById}
            showTechDetails={showTechDetails}
          />
        ))}
      </div>
    </details>
  );
}

export function ApiSearchPage({
  initialQuery = "",
  initialFilters,
}: {
  initialQuery?: string;
  initialFilters?: SearchFilters;
}) {
  const [query, setQuery] = useState(() => initialSearchText(initialQuery, initialFilters));
  const [clarifications, setClarifications] = useState<ClarificationAnswerV2[]>([]);
  const [customClarification, setCustomClarification] = useState("");
  const [showTechDetails, setShowTechDetails] = useState(false);
  const [page, setPage] = useState(0);
  const [submitted, setSubmitted] = useState<SearchV2Request | null>(null);
  const [results, setResults] = useState<VerifiedSearchV2Result | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState("");

  useEffect(() => {
    if (!submitted) return;
    let active = true;
    searchV2(submitted)
      .then((value) => {
        if (active) {
          setResults(value);
          setPage(value.matchedPage.page ?? 0);
          setError("");
        }
      })
      .catch((reason) => {
        if (active) {
          setResults(null);
          setError(reason instanceof Error ? reason.message : "Recherche indisponible.");
        }
      })
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => {
      active = false;
    };
  }, [submitted]);

  function dispatchSearch(
    targetQuery: string,
    nextClarifications: ClarificationAnswerV2[],
    forceReady = false,
  ) {
    if (!targetQuery.trim()) {
      setError("Décrivez le profil recherché avant de lancer la recherche.");
      return;
    }
    setError("");
    setResults(null);
    setLoading(true);
    setPage(0);
    setCustomClarification("");
    setSubmitted(
      toSearchV2Request(targetQuery, {
        page: 0,
        size: 20,
        clarifications: nextClarifications,
        forceReady,
      }),
    );
  }

  function handleQueryChange(nextQuery: string) {
    setQuery(nextQuery);
    if (clarifications.length > 0) {
      setClarifications([]);
      setCustomClarification("");
    }
  }

  function run(event: FormEvent) {
    event.preventDefault();
    dispatchSearch(query, clarifications, false);
  }

  function selectClarificationOption(option: ClarificationOptionV2) {
    const activeClarification = results?.clarification;
    if (!activeClarification) return;
    const answer: ClarificationAnswerV2 = {
      reason_code: activeClarification.reason_code,
      question: activeClarification.question,
      selected_option: option.label.trim(),
      ...(option.value ? { option_value: option.value } : {}),
    };
    const next = [
      ...clarifications.filter((item) => item.reason_code !== answer.reason_code),
      answer,
    ];
    setClarifications(next);
    dispatchSearch(query, next, false);
  }

  function submitCustomClarification(event: FormEvent) {
    event.preventDefault();
    const cleaned = customClarification.trim();
    if (!cleaned) return;
    selectClarificationOption({ label: cleaned, value: null });
  }

  function removeClarification(reasonCode: string) {
    const next = clarifications.filter((item) => item.reason_code !== reasonCode);
    setClarifications(next);
    if (query.trim()) {
      dispatchSearch(query, next, false);
    }
  }

  function forceSearchAnyway() {
    dispatchSearch(query, clarifications, true);
  }

  const clarificationOptions: ClarificationOptionV2[] = results?.clarification
    ? results.clarification.structured_options && results.clarification.structured_options.length > 0
      ? results.clarification.structured_options
      : results.clarification.options.map((label) => ({ label, value: null }))
    : [];

  const atomsById = new Map((results?.plan?.atoms ?? []).map((atom) => [atom.id, atom]));
  const pageSize = results?.matchedPage.size || 20;
  const totalMatched = results
    ? Math.max(results.allMatched.length, results.matchedPage.totalElements)
    : 0;
  const totalPages = totalMatched > 0 ? Math.ceil(totalMatched / pageSize) : 0;
  const visibleMatched = results
    ? results.allMatched.length > 0
      ? results.allMatched.slice(page * pageSize, (page + 1) * pageSize)
      : results.matchedPage.items
    : [];

  return (
    <div className="v2-search-page">
      <header className="v2-search-header">
        <h1>Rechercher des talents</h1>
        <p>
          Décrivez le profil recherché en français ou en anglais. Chaque résultat s’appuie sur des
          extraits vérifiés du CV.
        </p>
      </header>

      <section className="v2-search-box" aria-label="Formulaire de recherche">
        <form onSubmit={run} className="v2-search-form">
          <div className="v2-search-input-wrap">
            <Search size={18} aria-hidden="true" className="v2-search-icon" />
            <input
              aria-label="Décrivez votre candidat idéal"
              required
              maxLength={1500}
              placeholder="Ex. Développeur backend à Marrakech, 2 ans d’expérience salariée en Java ou Kotlin, français B2…"
              value={query}
              onChange={(event) => handleQueryChange(event.target.value)}
              disabled={loading}
            />
            {query && (
              <button
                type="button"
                className="v2-clear-btn"
                aria-label="Effacer la requête"
                onClick={() => handleQueryChange("")}
                disabled={loading}
              >
                <X size={15} aria-hidden="true" />
              </button>
            )}
          </div>
          <Button type="submit" busy={loading} className="v2-search-submit">
            {loading ? "Recherche…" : "Rechercher"}
            {!loading && <ArrowRight size={15} aria-hidden="true" />}
          </Button>
        </form>

        <div className="v2-search-bar-footer">
          <div className="v2-examples-row" aria-label="Exemples de recherche">
            <span>Exemples :</span>
            {quickExamples.map((ex) => (
              <button
                key={ex.label}
                type="button"
                className="v2-example-btn"
                disabled={loading}
                onClick={() => handleQueryChange(ex.query)}
              >
                {ex.label}
              </button>
            ))}
          </div>
        </div>
      </section>

      {clarifications.length > 0 && (
        <div className="v2-active-clarifications" aria-label="Précisions appliquées">
          <span className="v2-active-clarifications-label">Précisions appliquées :</span>
          {clarifications.map((item) => (
            <span key={item.reason_code} className="v2-clarification-pill">
              <strong>{clarificationReasonLabels[item.reason_code] ?? item.reason_code} :</strong>{" "}
              {item.selected_option}
              <button
                type="button"
                aria-label={`Retirer la précision ${item.selected_option}`}
                onClick={() => removeClarification(item.reason_code)}
                disabled={loading}
              >
                ×
              </button>
            </span>
          ))}
        </div>
      )}

      {error && (
        <p role="alert" className="v2-search-error">
          {error}
        </p>
      )}

      {loading && <SearchResultsSkeleton query={query} />}

      {!loading && results && (
        <div className="v2-search-results">
          {results.overallStatus === "CLARIFICATION_REQUIRED" && (
            <section className="v2-clarification-card" role="status" aria-label="Précision nécessaire">
              <div className="v2-clarification-head">
                <h2>Précision nécessaire avant de lancer la recherche</h2>
                {results.clarification?.reason_code && (
                  <Badge tone="amber">
                    {clarificationReasonLabels[results.clarification.reason_code] ??
                      results.clarification.reason_code}
                  </Badge>
                )}
              </div>
              <p className="v2-clarification-question">
                {results.clarification?.question ||
                  "Pouvez-vous préciser vos critères obligatoires (rôle, technologies, ville ou durée) ?"}
              </p>
              {clarificationOptions.length > 0 && (
                <div className="v2-clarification-options">
                  {clarificationOptions.map((option) => (
                    <button
                      key={`${option.label}-${option.value ?? ""}`}
                      type="button"
                      className="v2-option-chip"
                      onClick={() => selectClarificationOption(option)}
                      disabled={loading}
                    >
                      {option.label}
                    </button>
                  ))}
                </div>
              )}
              <form className="v2-clarification-custom" onSubmit={submitCustomClarification}>
                <input
                  type="text"
                  aria-label="Autre précision"
                  placeholder="Ou saisir une autre précision…"
                  maxLength={300}
                  value={customClarification}
                  onChange={(event) => setCustomClarification(event.target.value)}
                  disabled={loading}
                />
                <Button type="submit" variant="secondary" disabled={loading || !customClarification.trim()}>
                  Appliquer
                </Button>
              </form>
              <div className="v2-clarification-footer">
                <button
                  type="button"
                  className="v2-escape-link"
                  onClick={forceSearchAnyway}
                  disabled={loading}
                >
                  Lancer la recherche sans préciser
                </button>
              </div>
            </section>
          )}

          {results.overallStatus === "RETRIEVAL_UNAVAILABLE" && (
            <div role="alert" className="v2-operational-note">
              <strong>Analyse impossible :</strong>{" "}
              {results.diagnosticMessage ||
                "Le moteur de recherche est temporairement indisponible. Réessayez dans quelques instants."}
            </div>
          )}

          {results.overallStatus !== "CLARIFICATION_REQUIRED" &&
            results.overallStatus !== "RETRIEVAL_UNAVAILABLE" && (
              <>
                {results.plan && <UnderstoodCriteriaPanel plan={results.plan} />}

                <div className="v2-results-bar">
                  <h2>
                    {totalMatched > 0
                      ? `${totalMatched} profil${totalMatched === 1 ? "" : "s"} vérifié${totalMatched === 1 ? "" : "s"}`
                      : "Aucun profil entièrement vérifié"}
                  </h2>
                  <span>Date de référence : {results.referenceDate}</span>
                </div>

                {results.overallStatus === "EMPTY_SHORTLIST" && (
                  <Empty
                    title="Aucun profil correspondant dans la base"
                    description="Aucun CV enregistré ne correspond à ces critères. Essayez d’élargir une condition ou de vérifier l’orthographe."
                  />
                )}

                {results.overallStatus === "NO_VERIFIED_MATCH_IN_WINDOW" && (
                  <Empty
                    title="Aucun profil ne valide tous les critères obligatoires"
                    description={
                      results.retrievalCoverage.sqlTruncated ||
                      results.retrievalCoverage.semanticTruncated
                        ? "Aucun profil vérifié dans la fenêtre inspectée. Consultez les profils à revoir ou partiels ci-dessous, ou affinez votre demande."
                        : "Aucun CV inspecté ne prouve l’ensemble des exigences obligatoires. Consultez les profils à revoir ou non retenus ci-dessous."
                    }
                  />
                )}

                {visibleMatched.length > 0 && (
                  <div className="v2-results-stack">
                    {visibleMatched.map((candidate) => (
                      <V2CandidateCard
                        key={`${candidate.candidateId}-${candidate.fusedPosition}`}
                        candidate={candidate}
                        atomsById={atomsById}
                        showTechDetails={showTechDetails}
                      />
                    ))}
                  </div>
                )}

                {totalPages > 1 && (
                  <div className="v2-pagination-bar">
                    <Button
                      variant="secondary"
                      disabled={page === 0}
                      onClick={() => setPage((value) => Math.max(0, value - 1))}
                    >
                      Précédent
                    </Button>
                    <span>
                      Page {page + 1} / {totalPages}
                    </span>
                    <Button
                      variant="secondary"
                      disabled={page + 1 >= totalPages}
                      onClick={() => setPage((value) => Math.min(totalPages - 1, value + 1))}
                    >
                      Suivant
                    </Button>
                  </div>
                )}

                <div className="v2-buckets-stack">
                  <CandidateBucketSection
                    title="Profils à revoir (preuves partielles ou à confirmer)"
                    candidates={results.needsReview}
                    atomsById={atomsById}
                    showTechDetails={showTechDetails}
                  />
                  <CandidateBucketSection
                    title="Correspondances partielles"
                    candidates={results.partialMatches}
                    atomsById={atomsById}
                    showTechDetails={showTechDetails}
                  />
                  <CandidateBucketSection
                    title="Profils non retenus · voir pourquoi"
                    candidates={results.notMatched}
                    atomsById={atomsById}
                    showTechDetails={showTechDetails}
                  />
                  <CandidateBucketSection
                    title="Évaluations incomplètes"
                    candidates={results.incomplete}
                    atomsById={atomsById}
                    showTechDetails={showTechDetails}
                  />
                  <CandidateBucketSection
                    title="Incidents techniques (aucun verdict négatif émis)"
                    candidates={results.operationalIssues}
                    atomsById={atomsById}
                    showTechDetails={showTechDetails}
                    operational
                  />
                </div>

                {results.unprocessedCandidateIds.length > 0 && (
                  <p className="v2-unprocessed-note">
                    {results.unprocessedCandidateIds.length} autre
                    {results.unprocessedCandidateIds.length > 1 ? "s" : ""} profil
                    {results.unprocessedCandidateIds.length > 1 ? "s" : ""} de la présélection
                    n’ont pas été inspectés dans cette fenêtre.
                  </p>
                )}

                <details className="v2-tech-drawer">
                  <summary>
                    <ChevronDown size={15} aria-hidden="true" className="v2-bucket-chevron" />
                    <span>Détails techniques de la recherche</span>
                  </summary>
                  <div className="v2-tech-body">
                    <label className="v2-tech-switch">
                      <input
                        type="checkbox"
                        checked={showTechDetails}
                        onChange={(event) => setShowTechDetails(event.target.checked)}
                      />
                      <span>Afficher les scores RRF, rangs SQL/sémantique et méthodes sur chaque carte</span>
                    </label>
                    <div className="v2-tech-metrics">
                      <span>
                        SQL : {results.retrievalCoverage.sqlWindowReturned}/
                        {results.retrievalCoverage.sqlSourceTotal}
                      </span>
                      <span>
                        Sémantique : {results.retrievalCoverage.semanticWindowReturned}/
                        {results.retrievalCoverage.semanticSourceTotal}
                      </span>
                      <span>
                        Union RRF (k={results.retrievalCoverage.rrfK}) :{" "}
                        {results.retrievalCoverage.unionSize}
                      </span>
                      <span>
                        Déterministe : {results.verificationCoverage.deterministicOnlyCount} ·
                        Contextuel IA : {results.verificationCoverage.modelAssistedCount}
                      </span>
                      <span>
                        Appels IA : {results.telemetry.plannerCalls} plan ·{" "}
                        {results.telemetry.paidVerificationAttempts} vérif. (
                        {results.telemetry.elapsedMs} ms)
                      </span>
                      {results.plan && <span>Modèle : {results.plan.planner_model}</span>}
                    </div>
                  </div>
                </details>
              </>
            )}
        </div>
      )}
    </div>
  );
}
