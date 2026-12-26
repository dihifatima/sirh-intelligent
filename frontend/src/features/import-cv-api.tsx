"use client";
import { useEffect, useRef, useState } from "react";
import { useRouter } from "next/navigation";
import { ArrowRight, CheckCircle2, FileText, ScanText, Upload } from "lucide-react";
import { ActionLink, Button, Card, Field, PageHeader } from "@/components/ui";
import { getCvJob, submitCvJob, type CvJobStatus } from "@/services/cv-jobs-api";

const statusMessages: Record<CvJobStatus, string> = {
  PENDING: "CV en attente de traitement…", RUNNING: "Extraction du CV en cours…",
  SUCCEEDED: "Profil enregistré. Ouverture de la fiche…", FAILED: "L’importation du CV a échoué.",
  NEEDS_REVIEW: "Le CV nécessite une vérification. Vous pouvez continuer avec un autre document.",
};
export function ApiImportCVPage() {
  const router = useRouter();
  const [file, setFile] = useState<File | null>(null);
  const [preview, setPreview] = useState<string | null>(null);
  const [jobId, setJobId] = useState<string | null>(null);
  const [status, setStatus] = useState<CvJobStatus | null>(null);
  const [alreadyProcessing, setAlreadyProcessing] = useState(false);
  const [error, setError] = useState("");
  const [followUpError, setFollowUpError] = useState(false);
  const [retry, setRetry] = useState(0);
  const [busy, setBusy] = useState(false);
  const submitting = useRef(false);
  const submitController = useRef<AbortController | null>(null);
  useEffect(() => () => { submitController.current?.abort(); }, []);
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
          router.push(`/app/talents/${job.candidateId}`);
          return;
        }
        if (job.status === "FAILED") { setError(job.error || statusMessages.FAILED); return; }
        if (job.status === "NEEDS_REVIEW") return;
        timer = setTimeout(poll, 3000);
      } catch (reason) {
        if (!controller.signal.aborted) { setFollowUpError(true); setError(`Suivi interrompu : ${reason instanceof Error ? reason.message : "service indisponible."} Le job peut être encore en cours.`); }
      }
    }
    void poll();
    return () => { controller.abort(); if (timer) clearTimeout(timer); };
  }, [jobId, router, retry]);
  useEffect(() => () => { if (preview) URL.revokeObjectURL(preview); }, [preview]);
  function choose(next: File | undefined) {
    if (!next || busy || jobId) return;
    setError("");
    setAlreadyProcessing(false);
    if (!next.name.toLowerCase().endsWith(".pdf") || (next.type && next.type !== "application/pdf")) {
      setError("Choisissez un fichier PDF."); return;
    }
    if (next.size > 10 * 1024 * 1024) { setError("Le PDF dépasse 10 Mo."); return; }
    setFile(next);
    setPreview(URL.createObjectURL(next));
  }
  async function submit() {
    if (submitting.current || jobId) return;
    if (!file) { setError("Sélectionnez un CV PDF avant l’importation."); return; }
    submitting.current = true;
    setBusy(true);
    setError("");
    const controller = new AbortController(); submitController.current = controller;
    try {
      const submission = await submitCvJob(file, controller.signal);
      if (!controller.signal.aborted) {
        if (submission.kind === "existing") {
          setStatus("SUCCEEDED");
          router.push(`/app/talents/${submission.candidateId}`);
        } else {
          setAlreadyProcessing(submission.alreadyProcessing);
          setStatus("PENDING");
          setJobId(submission.jobId);
        }
      }
    } catch (reason) {
      if (!controller.signal.aborted) setError(reason instanceof Error ? reason.message : "Importation indisponible.");
    } finally { submitting.current = false; setBusy(false); }
  }
  return <div className="api-import-page">
    <PageHeader eyebrow="IMPORTER UN CV" title="Du PDF au parcours, automatiquement" description="Déposez un CV : ses informations et ses preuves seront organisées dans la fiche candidat, sans formulaire à remplir." />
    <ol className="import-progress" aria-label="Progression de l’importation"><li aria-current={!status ? "step" : undefined}><span>1</span>Document PDF</li><li aria-current={status ? "step" : undefined}><span>2</span>Parcours extrait</li></ol>
    <Card className="import-surface">
      <div className="import-surface-heading"><div><p className="import-kicker">01 / DOCUMENT</p><h2 className="import-step-heading">Choisir le document</h2><p className="muted small">L’extraction démarre après l’envoi. Le suivi reste visible ici jusqu’à l’ouverture du profil.</p></div><span className="import-heading-icon" aria-hidden="true"><ScanText size={25} /></span></div>
      {error && <div className="import-errors" role="alert"><strong>Importation du CV</strong><ul><li>{error}</li></ul></div>}
      <form onSubmit={(event) => { event.preventDefault(); void submit(); }}>
        <fieldset className="import-fieldset" disabled={busy || !!jobId}>
          <div className={`import-upload api-import-upload ${file ? "has-file" : ""}`} onDragOver={(event) => event.preventDefault()}
            onDrop={(event) => { event.preventDefault(); choose(event.dataTransfer.files[0]); }}>
            <span className="import-upload-icon" aria-hidden="true"><Upload size={29} /></span>
            <h3>{file ? "Document prêt à être vérifié" : "Déposez votre CV PDF ici"}</h3>
            <p className="muted small">Glissez le fichier ici ou cliquez pour le choisir · PDF, 10 Mo maximum</p>
            <Field label={file ? "Remplacer le CV PDF" : "Choisir un CV PDF"}>
              <input type="file" accept=".pdf,application/pdf" onChange={(event) => { choose(event.target.files?.[0]); event.target.value = ""; }} />
            </Field>
            {file && <p className="import-document-name"><FileText size={16} aria-hidden="true" /> <strong>{file.name}</strong> · {Math.ceil(file.size / 1024)} Ko</p>}
          </div>
          {preview && <div className="import-preview"><div className="import-preview-heading"><FileText size={17} aria-hidden="true" /><strong>Aperçu du document sélectionné</strong></div><iframe src={preview} title="Aperçu du CV PDF importé" className="import-pdf" /></div>}
          <div className="import-navigation"><ActionLink href="/app" variant="secondary">Tableau de bord</ActionLink>
            <Button type="submit" busy={busy}>{busy ? "Envoi du CV…" : "Importer le CV"}<ArrowRight size={16} /></Button>
          </div>
        </fieldset>
      </form>
      {status && <div role="status" className={`analysis-progress api-import-status api-import-status-${status.toLowerCase()}`}><span className="import-status-icon" aria-hidden="true">{status === "SUCCEEDED" ? <CheckCircle2 size={20} /> : <ScanText size={20} />}</span><div><strong>{status === "PENDING" ? "Dans la file d’attente" : status === "RUNNING" ? "Analyse en cours" : status === "SUCCEEDED" ? "Extraction terminée" : status === "NEEDS_REVIEW" ? "Vérification nécessaire" : "Traitement interrompu"}</strong><p>{alreadyProcessing && (status === "PENDING" || status === "RUNNING") ? "Ce PDF est déjà en cours d’analyse. Suivi du traitement existant." : statusMessages[status]}</p></div></div>}
      {status === "NEEDS_REVIEW" && <Button variant="secondary" onClick={() => {
        setJobId(null); setStatus(null); setFile(null); setPreview(null);
      }}>Importer un autre CV</Button>}
      {error && jobId && (followUpError
        ? <Button variant="secondary" onClick={() => { setError(""); setFollowUpError(false); setRetry((value) => value + 1); }}>Reprendre le suivi</Button>
        : status === "FAILED" && <Button variant="secondary" onClick={() => { setJobId(null); setStatus(null); setError(""); }}>Importer un autre CV</Button>)}
    </Card>
    <div className="import-assurance" aria-label="Étapes de l’extraction"><div><span>01</span><strong>Déposer</strong><p>Un seul document PDF.</p></div><div><span>02</span><strong>Extraire</strong><p>Parcours, dates et compétences détectés dans le CV.</p></div><div><span>03</span><strong>Consulter</strong><p>Chronologie et preuves sur la fiche enregistrée.</p></div></div>
  </div>;
}
