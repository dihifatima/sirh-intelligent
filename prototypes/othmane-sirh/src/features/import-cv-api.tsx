"use client";
import { useEffect, useRef, useState } from "react";
import { useRouter } from "next/navigation";
import { ArrowRight, FileText, Upload } from "lucide-react";
import { ActionLink, Button, Card, Field, PageHeader } from "@/components/ui";
import { getCvJob, submitCvJob, type CvJobStatus } from "@/services/cv-jobs-api";

const statusMessages: Record<CvJobStatus, string> = {
  PENDING: "CV en attente de traitement…", RUNNING: "Extraction du CV en cours…",
  SUCCEEDED: "Profil enregistré. Ouverture de la fiche…", FAILED: "L’importation du CV a échoué.",
};
export function ApiImportCVPage() {
  const router = useRouter();
  const [file, setFile] = useState<File | null>(null);
  const [preview, setPreview] = useState<string | null>(null);
  const [jobId, setJobId] = useState<string | null>(null);
  const [status, setStatus] = useState<CvJobStatus | null>(null);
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
      const id = await submitCvJob(file, controller.signal);
      if (!controller.signal.aborted) { setStatus("PENDING"); setJobId(id); }
    } catch (reason) {
      if (!controller.signal.aborted) setError(reason instanceof Error ? reason.message : "Importation indisponible.");
    } finally { submitting.current = false; setBusy(false); }
  }
  return <div className="api-import-page">
    <PageHeader eyebrow="IMPORTER UN CV" title="Importer un CV" description="Déposez un PDF pour créer un profil candidat." />
    <ol className="import-progress" aria-label="Progression de l’importation"><li aria-current={!status ? "step" : undefined}><span>1</span>Document PDF</li><li aria-current={status ? "step" : undefined}><span>2</span>Parcours extrait</li></ol>
    <Card>
      <h2 className="import-step-heading">1. Choisir le document</h2>
      {error && <div className="import-errors" role="alert"><strong>Importation du CV</strong><ul><li>{error}</li></ul></div>}
      <form onSubmit={(event) => { event.preventDefault(); void submit(); }}>
        <fieldset className="import-fieldset" disabled={busy || !!jobId}>
          <div className="import-upload api-import-upload" onDragOver={(event) => event.preventDefault()}
            onDrop={(event) => { event.preventDefault(); choose(event.dataTransfer.files[0]); }}>
            <Upload size={32} className="text-blue" />
            <h3>{file ? "Document prêt à être vérifié" : "Déposez votre CV PDF ici"}</h3>
            <p className="muted small">Un fichier PDF de 10 Mo maximum.</p>
            <Field label={file ? "Remplacer le CV PDF" : "Choisir un CV PDF"}>
              <input type="file" accept=".pdf,application/pdf" onChange={(event) => { choose(event.target.files?.[0]); event.target.value = ""; }} />
            </Field>
            {file && <p className="import-document-name"><FileText size={16} aria-hidden="true" /> <strong>{file.name}</strong> · {Math.ceil(file.size / 1024)} Ko</p>}
          </div>
          {preview && <iframe src={preview} title="Aperçu du CV PDF importé" className="import-pdf" />}
          <div className="import-navigation"><ActionLink href="/app" variant="secondary">Tableau de bord</ActionLink>
            <Button type="submit" busy={busy}>{busy ? "Envoi du CV…" : "Importer le CV"}<ArrowRight size={16} /></Button>
          </div>
        </fieldset>
      </form>
      {status && <div role="status" className={`analysis-progress api-import-status api-import-status-${status.toLowerCase()}`}><p>{statusMessages[status]}</p></div>}
      {error && jobId && (followUpError
        ? <Button variant="secondary" onClick={() => { setError(""); setFollowUpError(false); setRetry((value) => value + 1); }}>Reprendre le suivi</Button>
        : status === "FAILED" && <Button variant="secondary" onClick={() => { setJobId(null); setStatus(null); setError(""); }}>Importer un autre CV</Button>)}
    </Card>
  </div>;
}
