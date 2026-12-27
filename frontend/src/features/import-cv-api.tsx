"use client";

import { useEffect, useRef, useState } from "react";
import { useRouter } from "next/navigation";
import {
  ArrowRight,
  Check,
  CheckCircle2,
  ChevronDown,
  FileText,
  Lightbulb,
  MapPin,
  RotateCcw,
  Upload,
} from "lucide-react";
import { ActionLink, Badge, Button, Field } from "@/components/ui";
import { useDemoToast } from "@/components/demo-provider";
import { getCvJob, submitCvJob, type CvJobStatus } from "@/services/cv-jobs-api";
import type { ExtractionV2 } from "@/services/extraction-v2-types";

const statusMessages: Record<CvJobStatus, string> = {
  PENDING: "CV en attente de traitement…",
  RUNNING: "Lecture du PDF et structuration du profil en cours…",
  SUCCEEDED: "Profil analysé et enregistré dans votre base de talents.",
  FAILED: "L’importation du CV a échoué.",
};
const alreadyImportedMessage = "Ce PDF est déjà associé à un profil. Aucun doublon n’a été ajouté.";

const issueCodeLabelsFr: Record<string, string> = {
  ambiguous_numeric_date: "Date numérique ambiguë (format jour/mois à confirmer)",
  missing_end_date: "Date de fin non mentionnée dans le CV",
  missing_start_date: "Date de début non mentionnée dans le CV",
  unparseable_date: "Date exprimée dans un format non standard",
  reversed_date_range: "La date de fin précède la date de début",
  future_date: "Date située dans le futur",
  language_level_conflict: "Niveaux de langue différents mentionnés pour une même langue",
  residence_unconfirmed: "Ville de résidence actuelle non confirmée explicitement",
  unknown_skill_alias: "Compétence conservée telle quelle",
};

const CV_ANALYSIS_TIPS = [
  "Docling conserve la page et le bloc exact de chaque information extraite du CV.",
  "Les périodes d’expérience qui se chevauchent ne sont jamais comptées deux fois.",
  "L’empreinte SHA-256 du PDF évite automatiquement tout doublon si le fichier est renvoyé.",
  "Les compétences sont normalisées vers un référentiel commun tout en gardant le libellé d’origine.",
  "Dès la fin de l’analyse, le candidat devient immédiatement trouvable par recherche hybride.",
];

const CV_PIPELINE_STAGES = [
  {
    id: "queue",
    label: "Réception & SHA-256",
    headline: "CV en attente de traitement…",
    detail: "Validation du PDF, calcul de l’empreinte anti-doublon et mise en file.",
    badge: "SHA-256 vérifié",
  },
  {
    id: "docling",
    label: "Lecture PDF",
    headline: "Découpage du document avec Docling…",
    detail: "Repérage des titres, tableaux, colonnes et numéros de pages d’origine.",
    badge: "Blocs & pages lus",
  },
  {
    id: "extract",
    label: "Structuration V2",
    headline: "Extraction et normalisation des preuves…",
    detail: "Identification de l’identité, des expériences, compétences, formations et langues.",
    badge: "Faits V2 normalisés",
  },
  {
    id: "embed",
    label: "Indexation vectorielle",
    headline: "Vectorisation sémantique et enregistrement…",
    detail: "Génération des embeddings 4096-d et sauvegarde dans votre base de talents.",
    badge: "Index prêt",
  },
] as const;

function CvAnalysisLiveStage({
  status,
  alreadyProcessing,
  file,
}: {
  status: CvJobStatus;
  alreadyProcessing: boolean;
  file: File | null;
}) {
  const [elapsedMs, setElapsedMs] = useState(0);
  const [tipOffset, setTipOffset] = useState(0);

  useEffect(() => {
    const startedAt = Date.now();
    const timer = window.setInterval(() => {
      setElapsedMs(Date.now() - startedAt);
    }, 120);
    return () => window.clearInterval(timer);
  }, []);

  const elapsedSec = elapsedMs / 1000;
  let stageIndex = 0;
  if (status === "PENDING") {
    stageIndex = 0;
  } else if (elapsedSec < 4.5) {
    stageIndex = 1;
  } else if (elapsedSec < 11.5) {
    stageIndex = 2;
  } else {
    stageIndex = 3;
  }

  const stage = CV_PIPELINE_STAGES[stageIndex];
  const progressPct =
    status === "PENDING"
      ? Math.min(22, Math.round(10 + 12 * (1 - Math.exp(-elapsedSec / 2.5))))
      : Math.min(94, Math.round(24 + 70 * (1 - Math.exp(-elapsedSec / 11))));

  const autoTipStep = Math.floor(elapsedMs / 4000);
  const tipIndex = (autoTipStep + tipOffset) % CV_ANALYSIS_TIPS.length;
  const activeBlockHighlight = stageIndex; // 0..3 maps to visual PDF sections

  return (
    <div
      className="v2-import-processing v2-cv-live-stage"
      role="status"
      aria-live="polite"
      aria-label={alreadyProcessing ? "Ce PDF est déjà en cours d’analyse." : stage.headline}
    >
      <div className="v2-loader-progress-track" aria-hidden="true">
        <div className="v2-loader-progress-bar" style={{ width: `${progressPct}%` }} />
      </div>

      {/* Header with stage headline, file pill, and live timer */}
      <div className="v2-cv-live-head">
        <div className="v2-cv-live-title-group">
          <div className="v2-cv-live-meta-row">
            <span className="v2-cv-live-status-pill">
              <span className="v2-status-dot" aria-hidden="true" />
              {status === "PENDING" ? "File d’attente" : "Analyse en cours"}
            </span>
            {file && (
              <span className="v2-cv-live-file-pill">
                <FileText size={13} aria-hidden="true" />
                <span>{file.name}</span>
                <small>{Math.ceil(file.size / 1024)} Ko</small>
              </span>
            )}
          </div>
          <strong key={stage.id} className="v2-cv-live-headline">
            {status === "PENDING" ? statusMessages.PENDING : stage.headline}
          </strong>
          <p key={`${stage.id}-detail`} className="v2-cv-live-detail">
            {alreadyProcessing
              ? "Ce PDF est déjà en cours d’analyse. Suivi du traitement existant."
              : stage.detail}
          </p>
        </div>

        <span className="v2-loader-timer v2-cv-live-timer" aria-hidden="true">
          {elapsedSec.toFixed(1).replace(".", ",")} s
        </span>
      </div>

      {/* Hero Split Visual: Live PDF Scanner -> Flowing Data -> Building Candidate Dossier */}
      <div className="v2-cv-visual-theater" aria-hidden="true">
        {/* Left: Annotated PDF being scanned */}
        <div className="v2-cv-theater-doc">
          <span className="v2-cv-theater-caption">Document PDF</span>
          <div className="v2-cv-pdf-svg-wrap">
            <svg viewBox="0 0 132 162" width="132" height="162" fill="none">
              {/* Sheet with folded corner */}
              <path
                d="M12 8C12 4.68629 14.6863 2 18 2H92L120 30V154C120 157.314 117.314 160 114 160H18C14.6863 160 12 157.314 12 154V8Z"
                fill="#ffffff"
                stroke="#cbd8e8"
                strokeWidth="1.6"
              />
              <path
                d="M92 2V24C92 27.3137 94.6863 30 98 30H120"
                fill="#eef4fb"
                stroke="#cbd8e8"
                strokeWidth="1.5"
                strokeLinejoin="round"
              />

              {/* Block 1: Identity header */}
              <rect
                x="22"
                y="18"
                width="62"
                height="22"
                rx="5"
                className={`v2-pdf-block ${activeBlockHighlight >= 1 ? "is-lit-blue" : ""}`}
              />
              <circle cx="32" cy="29" r="5" fill="#bfd6fb" />
              <rect x="42" y="24" width="34" height="3.5" rx="1.75" fill="#89a8dc" />
              <rect x="42" y="31" width="24" height="2.8" rx="1.4" fill="#c5d6ed" />

              {/* Block 2: Experiences */}
              <rect
                x="22"
                y="48"
                width="88"
                height="38"
                rx="5"
                className={`v2-pdf-block ${activeBlockHighlight >= 2 ? "is-lit-indigo" : ""}`}
              />
              <rect x="29" y="55" width="38" height="3.2" rx="1.6" fill="#92add8" />
              <rect x="29" y="62.5" width="72" height="2.6" rx="1.3" fill="#cfdced" />
              <rect x="29" y="69" width="64" height="2.6" rx="1.3" fill="#cfdced" />
              <rect x="29" y="75.5" width="48" height="2.6" rx="1.3" fill="#dbe5f2" />

              {/* Block 3: Skills chips */}
              <rect
                x="22"
                y="94"
                width="88"
                height="28"
                rx="5"
                className={`v2-pdf-block ${activeBlockHighlight >= 2 ? "is-lit-green" : ""}`}
              />
              <rect x="29" y="101" width="22" height="6" rx="3" fill="#b7d2f8" />
              <rect x="55" y="101" width="28" height="6" rx="3" fill="#b7d2f8" />
              <rect x="87" y="101" width="16" height="6" rx="3" fill="#d3e3fa" />
              <rect x="29" y="111" width="30" height="5.5" rx="2.75" fill="#d3e3fa" />
              <rect x="63" y="111" width="20" height="5.5" rx="2.75" fill="#d3e3fa" />

              {/* Block 4: Education & Languages */}
              <rect
                x="22"
                y="130"
                width="88"
                height="20"
                rx="5"
                className={`v2-pdf-block ${activeBlockHighlight >= 3 ? "is-lit-amber" : ""}`}
              />
              <rect x="29" y="136.5" width="42" height="2.8" rx="1.4" fill="#c3d3e6" />
              <rect x="29" y="142.5" width="58" height="2.6" rx="1.3" fill="#d7e2f0" />

              {/* Sweeping Docling optical scan beam */}
              <g className="v2-pdf-scan-group">
                <rect x="14" y="14" width="104" height="14" fill="url(#v2PdfBeamGrad)" />
                <rect x="14" y="27" width="104" height="2.4" rx="1.2" fill="#2868ea" />
              </g>

              <defs>
                <linearGradient id="v2PdfBeamGrad" x1="66" y1="14" x2="66" y2="28" gradientUnits="userSpaceOnUse">
                  <stop stopColor="#2868ea" stopOpacity="0" />
                  <stop offset="1" stopColor="#2868ea" stopOpacity="0.2" />
                </linearGradient>
              </defs>
            </svg>
          </div>
        </div>

        {/* Center: Flowing extraction conduit */}
        <div className="v2-cv-theater-flow">
          <div className="v2-cv-flow-track">
            <span className="v2-cv-flow-dot v2-cv-flow-dot-1" />
            <span className="v2-cv-flow-dot v2-cv-flow-dot-2" />
            <span className="v2-cv-flow-dot v2-cv-flow-dot-3" />
          </div>
          <span className="v2-cv-flow-label">
            {stageIndex === 0
              ? "SHA-256"
              : stageIndex === 1
                ? "Docling"
                : stageIndex === 2
                  ? "Schéma V2"
                  : "4096-d"}
          </span>
        </div>

        {/* Right: Candidate Dossier assembling live */}
        <div className="v2-cv-theater-dossier">
          <span className="v2-cv-theater-caption">Fiche candidat en construction</span>
          <div className="v2-cv-dossier-card">
            <div className="v2-cv-dossier-head">
              <div className={`v2-cv-dossier-avatar ${stageIndex >= 1 ? "is-ready" : ""}`} />
              <div className="v2-cv-dossier-id">
                <div className={`v2-skel v2-cv-dossier-name ${stageIndex >= 1 ? "is-solid" : ""}`} />
                <div className={`v2-skel v2-cv-dossier-sub ${stageIndex >= 2 ? "is-solid" : ""}`} />
              </div>
              <span className={`v2-cv-dossier-state ${stageIndex >= 3 ? "is-ready" : ""}`}>
                {stageIndex >= 3 ? "Indexé" : "V2"}
              </span>
            </div>

            <div className="v2-cv-dossier-badges">
              {CV_PIPELINE_STAGES.map((st, idx) => (
                <span
                  key={st.id}
                  className={`v2-cv-dossier-check ${idx <= stageIndex ? "is-unlocked" : ""}`}
                >
                  {idx < stageIndex ? (
                    <Check size={11} strokeWidth={3} />
                  ) : (
                    <span className="v2-cv-dossier-mini-dot" />
                  )}
                  {st.badge}
                </span>
              ))}
            </div>

            <div className="v2-cv-dossier-chips">
              <span className={`v2-skel v2-cv-chip-pill ${stageIndex >= 2 ? "is-filled" : ""}`} />
              <span className={`v2-skel v2-cv-chip-pill v2-cv-chip-lg ${stageIndex >= 2 ? "is-filled" : ""}`} />
              <span className={`v2-skel v2-cv-chip-pill ${stageIndex >= 2 ? "is-filled" : ""}`} />
              <span className={`v2-skel v2-cv-chip-pill v2-cv-chip-md ${stageIndex >= 3 ? "is-filled" : ""}`} />
            </div>
          </div>
        </div>
      </div>

      {/* 4-Step Pipeline Rail */}
      <ol className="v2-loader-steps" aria-label="Étapes de l’analyse du CV">
        {CV_PIPELINE_STAGES.map((step, idx) => {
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

      {/* Interactive Rotating Tip */}
      <button
        type="button"
        className="v2-loader-tip"
        onClick={() => setTipOffset((prev) => prev + 1)}
        title="Cliquer pour voir une autre astuce"
      >
        <Lightbulb size={14} aria-hidden="true" className="v2-loader-tip-icon" />
        <span key={tipIndex} className="v2-loader-tip-text">
          {CV_ANALYSIS_TIPS[tipIndex]}
        </span>
        <span className="v2-loader-tip-counter" aria-hidden="true">
          {tipIndex + 1}/{CV_ANALYSIS_TIPS.length}
        </span>
      </button>
    </div>
  );
}

function humanizeIssueCode(code: string): string {
  return issueCodeLabelsFr[code] ?? code.replace(/_/g, " ");
}

function V2ExtractionSummaryCard({
  candidateId,
  extraction,
  onReset,
}: {
  candidateId: number;
  extraction: ExtractionV2;
  onReset: () => void;
}) {
  const { draft, normalized } = extraction;
  const candidateName = draft.name?.text || "Candidat";
  const residence = normalized.residence
    ? [normalized.residence.city_display, normalized.residence.country_display]
        .filter(Boolean)
        .join(", ")
    : null;
  const declaredTitles = draft.declared_titles.map((t) => t.text.trim()).filter(Boolean);
  const activeSkills = (normalized.skills ?? []).filter(
    (skill) => !skill.occurrences.every((occ) => occ.claim_flag === "negated"),
  );
  const issueCount = normalized.issues?.length ?? 0;

  const counts = [
    `${normalized.experiences.length} expérience${normalized.experiences.length > 1 ? "s" : ""}`,
    normalized.projects.length > 0
      ? `${normalized.projects.length} projet${normalized.projects.length > 1 ? "s" : ""}`
      : null,
    `${activeSkills.length} compétence${activeSkills.length > 1 ? "s" : ""}`,
    normalized.languages.length > 0
      ? `${normalized.languages.length} langue${normalized.languages.length > 1 ? "s" : ""}`
      : null,
    normalized.certifications.length > 0
      ? `${normalized.certifications.length} certification${normalized.certifications.length > 1 ? "s" : ""}`
      : null,
  ].filter(Boolean);

  return (
    <section className="v2-import-summary" aria-label="Résumé du profil importé">
      <div className="v2-import-summary-head">
        <div>
          <span className="v2-import-done-pill">
            <CheckCircle2 size={14} aria-hidden="true" />
            Profil enregistré
          </span>
          <h2>{candidateName}</h2>
          {declaredTitles.length > 0 && (
            <p className="v2-import-summary-subtitle">{declaredTitles.join(" · ")}</p>
          )}
          <p className="v2-import-summary-meta">
            <MapPin size={14} aria-hidden="true" />
            <span>{residence || "Ville non renseignée"}</span>
          </p>
        </div>
      </div>

      <p className="v2-import-summary-counts">{counts.join(" · ")}</p>

      {activeSkills.length > 0 && (
        <div className="v2-import-summary-skills">
          <h3>Compétences détectées</h3>
          <ul className="v2-import-skill-tags">
            {activeSkills.slice(0, 14).map((skill) => (
              <li key={skill.canonical_key}>{skill.display_name}</li>
            ))}
            {activeSkills.length > 14 && (
              <li className="is-more">+{activeSkills.length - 14}</li>
            )}
          </ul>
        </div>
      )}

      {issueCount > 0 && (
        <details className="v2-import-issues">
          <summary>
            <ChevronDown size={15} aria-hidden="true" className="v2-import-chevron" />
            <span>
              {issueCount} point{issueCount > 1 ? "s" : ""} à vérifier dans le CV
            </span>
          </summary>
          <ul>
            {normalized.issues.map((issue, idx) => (
              <li key={`${issue.code}-${issue.record_id ?? idx}`}>
                {humanizeIssueCode(issue.code)}
              </li>
            ))}
          </ul>
        </details>
      )}

      <div className="v2-import-summary-actions">
        <Button variant="secondary" onClick={onReset}>
          <RotateCcw size={15} aria-hidden="true" />
          Importer un autre CV
        </Button>
        <ActionLink href={`/app/talents/${candidateId}`} variant="primary">
          Ouvrir la fiche candidat
          <ArrowRight size={15} aria-hidden="true" />
        </ActionLink>
      </div>
    </section>
  );
}

export function ApiImportCVPage() {
  const router = useRouter();
  const toast = useDemoToast();
  const [file, setFile] = useState<File | null>(null);
  const [preview, setPreview] = useState<string | null>(null);
  const [dragging, setDragging] = useState(false);
  const [jobId, setJobId] = useState<string | null>(null);
  const [status, setStatus] = useState<CvJobStatus | null>(null);
  const [alreadyProcessing, setAlreadyProcessing] = useState(false);
  const [completedCandidateId, setCompletedCandidateId] = useState<number | null>(null);
  const [extractionResult, setExtractionResult] = useState<ExtractionV2 | null>(null);
  const [error, setError] = useState("");
  const [followUpError, setFollowUpError] = useState(false);
  const [retry, setRetry] = useState(0);
  const [busy, setBusy] = useState(false);
  const submitting = useRef(false);
  const submitController = useRef<AbortController | null>(null);

  useEffect(
    () => () => {
      submitController.current?.abort();
    },
    [],
  );

  useEffect(() => {
    if (!jobId) return;
    const controller = new AbortController();
    let timer: ReturnType<typeof setTimeout> | undefined;
    async function poll() {
      try {
        const job = await getCvJob(jobId!, controller.signal);
        if (controller.signal.aborted) return;
        setStatus(job.status);
        setFollowUpError(false);
        setError("");
        if (job.status === "SUCCEEDED") {
          if (!Number.isSafeInteger(job.candidateId) || !job.candidateId || job.candidateId < 1)
            throw new Error("Profil enregistré, mais son identifiant est absent.");
          setCompletedCandidateId(job.candidateId);
          setExtractionResult(job.result);
          if (job.alreadyImported) toast?.(alreadyImportedMessage);
          if (!job.result) {
            router.push(`/app/talents/${job.candidateId}`);
          }
          return;
        }
        if (job.status === "FAILED") {
          setError(job.error || statusMessages.FAILED);
          return;
        }
        timer = setTimeout(poll, 3000);
      } catch (reason) {
        if (!controller.signal.aborted) {
          setFollowUpError(true);
          setError(
            `Suivi interrompu : ${reason instanceof Error ? reason.message : "service indisponible."} Le job peut être encore en cours.`,
          );
        }
      }
    }
    void poll();
    return () => {
      controller.abort();
      if (timer) clearTimeout(timer);
    };
  }, [jobId, router, retry, toast]);

  useEffect(
    () => () => {
      if (preview) URL.revokeObjectURL(preview);
    },
    [preview],
  );

  function resetAll() {
    setFile(null);
    setPreview(null);
    setDragging(false);
    setJobId(null);
    setStatus(null);
    setAlreadyProcessing(false);
    setCompletedCandidateId(null);
    setExtractionResult(null);
    setError("");
    setFollowUpError(false);
  }

  function choose(next: File | undefined) {
    if (!next || busy || jobId) return;
    setError("");
    setAlreadyProcessing(false);
    if (!next.name.toLowerCase().endsWith(".pdf") || (next.type && next.type !== "application/pdf")) {
      setError("Choisissez un fichier PDF.");
      return;
    }
    if (next.size > 10 * 1024 * 1024) {
      setError("Le PDF dépasse 10 Mo.");
      return;
    }
    setFile(next);
    setPreview(URL.createObjectURL(next));
  }

  async function submit() {
    if (submitting.current || jobId) return;
    if (!file) {
      setError("Sélectionnez un CV PDF avant l’importation.");
      return;
    }
    submitting.current = true;
    setBusy(true);
    setError("");
    const controller = new AbortController();
    submitController.current = controller;
    try {
      const submission = await submitCvJob(file, controller.signal);
      if (!controller.signal.aborted) {
        if (submission.kind === "existing") {
          setStatus("SUCCEEDED");
          toast?.(alreadyImportedMessage);
          router.push(`/app/talents/${submission.candidateId}`);
        } else {
          setAlreadyProcessing(submission.alreadyProcessing);
          setStatus("PENDING");
          setJobId(submission.jobId);
        }
      }
    } catch (reason) {
      if (!controller.signal.aborted)
        setError(reason instanceof Error ? reason.message : "Importation indisponible.");
    } finally {
      submitting.current = false;
      setBusy(false);
    }
  }

  const isProcessing = status === "PENDING" || status === "RUNNING";

  return (
    <div className="v2-import-page">
      <header className="v2-import-header">
        <h1>Importer un CV</h1>
        <p>
          Déposez un CV au format PDF pour extraire automatiquement le parcours, les compétences
          et les langues du candidat.
        </p>
      </header>

      <ol className="v2-import-steps" aria-label="Étapes de l’importation">
        <li aria-current={!status ? "step" : undefined} className={status ? "is-done" : ""}>
          <span>1</span>Document PDF
        </li>
        <li
          aria-current={status && !extractionResult ? "step" : undefined}
          className={extractionResult ? "is-done" : ""}
        >
          <span>2</span>Analyse du CV
        </li>
        <li aria-current={extractionResult ? "step" : undefined}>
          <span>3</span>Résumé & fiche
        </li>
      </ol>

      {completedCandidateId && extractionResult ? (
        <V2ExtractionSummaryCard
          candidateId={completedCandidateId}
          extraction={extractionResult}
          onReset={resetAll}
        />
      ) : (
        <section className="v2-import-card" aria-label="Dépôt du CV PDF">
          {error && (
            <div className="v2-import-error" role="alert">
              <p>{error}</p>
              {jobId && followUpError && (
                <Button
                  variant="secondary"
                  onClick={() => {
                    setError("");
                    setFollowUpError(false);
                    setRetry((value) => value + 1);
                  }}
                >
                  Reprendre le suivi
                </Button>
              )}
              {jobId && !followUpError && status === "FAILED" && (
                <Button variant="secondary" onClick={resetAll}>
                  Importer un autre CV
                </Button>
              )}
            </div>
          )}

          {isProcessing && status && (
            <CvAnalysisLiveStage
              status={status}
              alreadyProcessing={alreadyProcessing}
              file={file}
            />
          )}

          {!isProcessing && (
            <form
              onSubmit={(event) => {
                event.preventDefault();
                void submit();
              }}
            >
              <fieldset className="import-fieldset" disabled={busy || !!jobId}>
                <div
                  className={`v2-dropzone api-import-upload ${file ? "has-file" : ""} ${dragging ? "is-dragging" : ""}`}
                  onDragOver={(event) => {
                    event.preventDefault();
                    setDragging(true);
                  }}
                  onDragLeave={() => setDragging(false)}
                  onDrop={(event) => {
                    event.preventDefault();
                    setDragging(false);
                    choose(event.dataTransfer.files[0]);
                  }}
                >
                  <span className="v2-dropzone-icon" aria-hidden="true">
                    <Upload size={22} />
                  </span>
                  <h2>{file ? "Document sélectionné" : "Déposez votre CV PDF ici"}</h2>
                  <p>Glissez le fichier dans cette zone ou cliquez pour le choisir · PDF, 10 Mo maximum</p>
                  <Field label={file ? "Remplacer le CV PDF" : "Choisir un CV PDF"}>
                    <input
                      type="file"
                      accept=".pdf,application/pdf"
                      onChange={(event) => {
                        choose(event.target.files?.[0]);
                        event.target.value = "";
                      }}
                    />
                  </Field>
                  {file && (
                    <div className="v2-file-pill">
                      <FileText size={15} aria-hidden="true" />
                      <strong>{file.name}</strong>
                      <span>{Math.ceil(file.size / 1024)} Ko</span>
                      <Badge tone="green">Prêt</Badge>
                    </div>
                  )}
                </div>

                {preview && (
                  <div className="v2-pdf-preview">
                    <div className="v2-pdf-preview-head">
                      <FileText size={15} aria-hidden="true" />
                      <span>Aperçu du document</span>
                    </div>
                    <iframe
                      src={preview}
                      title="Aperçu du CV PDF importé"
                      className="v2-pdf-frame"
                    />
                  </div>
                )}

                <div className="v2-import-footer">
                  <ActionLink href="/app" variant="secondary">
                    Tableau de bord
                  </ActionLink>
                  <Button type="submit" busy={busy}>
                    {busy ? "Envoi du CV…" : "Importer le CV"}
                    {!busy && <ArrowRight size={15} aria-hidden="true" />}
                  </Button>
                </div>
              </fieldset>
            </form>
          )}
        </section>
      )}
    </div>
  );
}
