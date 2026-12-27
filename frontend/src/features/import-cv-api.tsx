"use client";

import { useEffect, useRef, useState } from "react";
import { useRouter } from "next/navigation";
import {
  ArrowRight,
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
import { CvJobApiError, getCvJob, submitCvJob, type CvJobStatus } from "@/services/cv-jobs-api";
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
  const queued = status === "PENDING";
  const headline = queued ? statusMessages.PENDING : statusMessages.RUNNING;
  const detail = queued
    ? "Le PDF est accepté et attend son traitement."
    : "Le serveur analyse le document. L’enregistrement n’est confirmé qu’à la fin du traitement.";
  const tipIndex = (Math.floor(elapsedMs / 4000) + tipOffset) % CV_ANALYSIS_TIPS.length;

  return (
    <div
      className="v2-import-processing v2-cv-live-stage"
      role="status"
      aria-live="polite"
      aria-label={alreadyProcessing ? "Ce PDF est déjà en cours d’analyse." : headline}
    >
      <progress aria-label="Analyse du CV, progression indéterminée" className="w-full" />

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
          <strong className="v2-cv-live-headline">
            {status === "PENDING" ? statusMessages.PENDING : headline}
          </strong>
          <p className="v2-cv-live-detail">
            {alreadyProcessing
              ? "Ce PDF est déjà en cours d’analyse. Suivi du traitement existant."
              : detail}
          </p>
        </div>

        <span className="v2-loader-timer v2-cv-live-timer" aria-hidden="true">
          {elapsedSec.toFixed(1).replace(".", ",")} s
        </span>
      </div>

      <ol className="v2-loader-steps" aria-label="États confirmés de l’analyse du CV">
        <li className={queued ? "v2-loader-step is-active" : "v2-loader-step is-done"}>En attente</li>
        <li className={queued ? "v2-loader-step" : "v2-loader-step is-active"}>Traitement</li>
        <li className="v2-loader-step">Résultat</li>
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
  const [trackingLost, setTrackingLost] = useState(false);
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
          if (reason instanceof CvJobApiError && reason.status === 404) {
            setStatus(null);
            setTrackingLost(true);
            setFollowUpError(false);
            setError("Ce suivi n’est plus disponible (redémarrage ou expiration du job). Vérifiez la base de talents ou importez à nouveau le même PDF : les profils déjà enregistrés sont détectés.");
            return;
          }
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
    setTrackingLost(false);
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
              {jobId && !followUpError && (status === "FAILED" || trackingLost) && (
                <Button variant="secondary" onClick={resetAll}>
                  Importer un autre CV
                </Button>
              )}
            </div>
          )}

          {isProcessing && status && !followUpError && (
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
