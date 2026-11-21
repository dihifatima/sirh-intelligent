"use client";
import { useEffect, useRef, useState } from "react";
import {
  ArrowLeft,
  ArrowRight,
  CheckCircle2,
  FileText,
  Upload,
} from "lucide-react";
import { useDemo } from "@/components/demo-provider";
import {
  ActionLink,
  Badge,
  Button,
  Card,
  Field,
  Modal,
  PageHeader,
} from "@/components/ui";
import { CareerEditor } from "@/components/career-editor";
import { CareerPath } from "@/components/career-path";
import { ApiImportCVPage } from "@/features/import-cv-api";
import { apiCandidatesEnabled } from "@/features/talents-api";
import { parseSkills, uid } from "@/lib/utils";
import type { Candidate } from "@/lib/types";
import { analyzeCV } from "@/services/cv-analysis-client";
import { readCV, saveCV, validatePDF } from "@/services/cv-storage";
import { updateCandidateProfile } from "@/services/profiles";
import {
  appendImportedCandidate,
  blankImportDraft,
  candidateFromImport,
  importDraftErrors,
  probableDuplicates,
  reanalyzedCandidate,
  type CVImportDraft,
  type CVExtractionResult,
} from "@/services/cv-extraction";

export function ImportCVPage({ candidateId }: { candidateId?: string } = {}) {
  if (apiCandidatesEnabled) return <ApiImportCVPage />;
  return <DemoImportCVPage candidateId={candidateId} />;
}
function DemoImportCVPage({ candidateId }: { candidateId?: string } = {}) {
  const { data, update, ready } = useDemo();
  const [id] = useState(() => candidateId || uid());
  const original = candidateId
    ? data.candidates.find((c) => c.id === candidateId)
    : undefined;
  const originalFile = useRef<File | null>(null);
  const [step, setStep] = useState(0);
  const [file, setFile] = useState<File | null>(null);
  const [url, setUrl] = useState<string | null>(null);
  const [draft, setDraft] = useState(blankImportDraft);
  const [analysis, setAnalysis] = useState<CVExtractionResult | null>(null);
  const [analyzing, setAnalyzing] = useState(false);
  const controller = useRef<AbortController | null>(null);
  const [errors, setErrors] = useState<string[]>([]);
  const [busy, setBusy] = useState(false);
  const [fileBusy, setFileBusy] = useState(false);
  const [dragging, setDragging] = useState(false);
  const [confirmed, setConfirmed] = useState(false);
  const [duplicates, setDuplicates] = useState<Candidate[] | null>(null);
  const [saved, setSaved] = useState<{
    candidate: Candidate;
    persisted: boolean;
  } | null>(null);
  const heading = useRef<HTMLHeadingElement>(null);
  const errorBox = useRef<HTMLDivElement>(null);
  const uploadSequence = useRef(0);
  const saving = useRef(false);
  useEffect(() => {
    if (!candidateId || !ready) return;
    let active = true;
    void readCV(candidateId)
      .then((stored) => {
        if (!active || uploadSequence.current > 0) return;
        if (!stored) {
          setErrors([
            "Le PDF enregistré est indisponible. Sélectionnez-le à nouveau pour réanalyser ce même profil.",
          ]);
          return;
        }
        originalFile.current = stored;
        setFile(stored);
        setUrl(URL.createObjectURL(stored));
      })
      .catch(() => {
        if (active)
          setErrors([
            "Le PDF local est inaccessible. Vous pouvez le sélectionner à nouveau ; le profil existant est conservé.",
          ]);
      });
    return () => {
      active = false;
    };
  }, [candidateId, ready]);
  useEffect(() => {
    heading.current?.focus();
  }, [step]);
  useEffect(() => {
    if (errors.length) errorBox.current?.focus();
  }, [errors]);
  useEffect(
    () => () => {
      if (url) URL.revokeObjectURL(url);
    },
    [url],
  );
  useEffect(
    () => () => {
      uploadSequence.current++;
      controller.current?.abort();
    },
    [],
  );
  function patch(fields: Partial<CVImportDraft>) {
    setDraft((previous) => ({ ...previous, ...fields }));
    setConfirmed(false);
  }
  async function upload(files: File[]) {
    if (saving.current) return;
    if (files.length !== 1) {
      setErrors(["Sélectionnez un seul PDF à la fois."]);
      return;
    }
    const sequence = ++uploadSequence.current;
    setFileBusy(true);
    setErrors([]);
    try {
      const next = files[0],
        error = await validatePDF(next);
      if (sequence !== uploadSequence.current) return;
      if (error) {
        setErrors([error]);
        return;
      }
      controller.current?.abort();
      setAnalysis(null);
      setDraft(blankImportDraft());
      setFile(next);
      setUrl(URL.createObjectURL(next));
      setConfirmed(false);
    } catch {
      if (sequence === uploadSequence.current)
        setErrors([
          "Impossible de lire ce fichier. Sélectionnez un PDF accessible sur votre ordinateur.",
        ]);
    } finally {
      if (sequence === uploadSequence.current) setFileBusy(false);
    }
  }
  async function analyze() {
    if (!file || analyzing) {
      if (!file) setErrors(["Sélectionnez un CV PDF avant l’analyse."]);
      return;
    }
    const request = new AbortController();
    controller.current?.abort();
    controller.current = request;
    setAnalyzing(true);
    setErrors([]);
    const timeout = setTimeout(() => request.abort(), 30000);
    try {
      const result = await analyzeCV(file, request.signal);
      if (request.signal.aborted) return;
      setAnalysis(result);
      setDraft(result.draft);
      setConfirmed(false);
      setStep(2);
    } catch (error) {
      setErrors([
        request.signal.aborted
          ? "L’analyse a été interrompue ou a dépassé le délai autorisé. Vous pouvez réessayer."
          : error instanceof Error
            ? error.message
            : "Le document n’a pas pu être analysé.",
      ]);
    } finally {
      clearTimeout(timeout);
      setAnalyzing(false);
    }
  }
  function next() {
    const invalid = importDraftErrors(draft);
    setErrors(invalid);
    if (!invalid.length) setStep(2);
  }
  async function save(reviewedIds: string[] = []) {
    if (saving.current || saved) return;
    const invalid = importDraftErrors(draft);
    if (!file) invalid.push("Le CV PDF est obligatoire.");
    if (!analysis) invalid.push("Analysez le document avant de l’enregistrer.");
    if (candidateId && !original)
      invalid.push(
        "Le profil à réanalyser est introuvable. Aucun nouveau profil ne sera créé.",
      );
    if (invalid.length) {
      setErrors(invalid);
      return;
    }
    const matches = probableDuplicates(
      data.candidates.filter((c) => c.id !== candidateId),
      draft,
    );
    if (matches.some((c) => !reviewedIds.includes(c.id))) {
      setDuplicates(matches);
      return;
    }
    saving.current = true;
    setBusy(true);
    setErrors([]);
    setDuplicates(null);
    try {
      const extracted = candidateFromImport(
        draft,
        id,
        file!.name,
        "pdf-text",
        confirmed,
        analysis?.report,
      );
      const candidate = original
        ? reanalyzedCandidate(original, extracted)
        : extracted;
      if (!original) appendImportedCandidate(data, candidate, reviewedIds);
      if (file !== originalFile.current) await saveCV(id, file!);
      const persisted = update((state) => {
        if (!candidateId)
          return appendImportedCandidate(state, candidate, reviewedIds);
        const current = state.candidates.find((c) => c.id === candidateId);
        if (!current)
          throw new Error(
            "Le profil a été supprimé pendant l’analyse. Aucune création automatique.",
          );
        return updateCandidateProfile(
          state,
          reanalyzedCandidate(current, extracted),
        );
      });
      setSaved({ candidate, persisted });
    } catch (error) {
      setErrors([
        error instanceof Error
          ? error.message
          : "L’enregistrement a échoué. Votre brouillon est conservé dans cette page.",
      ]);
    } finally {
      saving.current = false;
      setBusy(false);
    }
  }
  if (saved)
    return (
      <div className="cv-import">
        <PageHeader
          eyebrow="ESPACE CONSEILLER"
          title={
            saved.persisted
              ? "Le profil a été enregistré"
              : "Le profil reste dans cet onglet"
          }
          description={
            saved.persisted
              ? "Le CV et le parcours sont disponibles dans votre base de talents locale."
              : "Le PDF est conservé, mais l’enregistrement des informations a échoué. Réessayez avant de quitter cette page."
          }
        />
        <Card className="import-success">
          <CheckCircle2 size={36} className="text-blue" />
          <h2>{saved.candidate.name || "Nom non extrait"}</h2>
          <Badge tone="blue">CV importé par le Conseiller</Badge>
          {saved.candidate.processingStatus === "Brut" && (
            <p role="status">
              Extraction du parcours incomplète. Le profil est conservé avec le
              statut « Brut », sans validation complète.
            </p>
          )}
          {!saved.persisted && (
            <>
              <p role="alert">
                Le profil peut disparaître à l’actualisation tant que la
                sauvegarde locale n’a pas réussi.
              </p>
              <Button
                onClick={() => {
                  const persisted = update((state) => ({ ...state }));
                  setSaved({ ...saved, persisted });
                }}
              >
                Réessayer la sauvegarde locale
              </Button>
            </>
          )}
          <div className="modal-actions">
            <ActionLink href={`/app/talents/${id}`}>
              Consulter le profil
              <ArrowRight size={16} />
            </ActionLink>
            <ActionLink href="/app" variant="secondary">
              Tableau de bord
            </ActionLink>
          </div>
        </Card>
      </div>
    );
  return (
    <div className="cv-import">
      <PageHeader
        eyebrow="ESPACE CONSEILLER"
        title={
          candidateId
            ? "Réanalyser le CV du candidat"
            : "Importer le CV d’un candidat"
        }
        description="Importez un CV, structurez les informations et visualisez le parcours professionnel du candidat."
      />
      {candidateId && (
        <p className="muted">
          Mise à jour de {original?.name || "ce profil"}. L’identifiant est
          conservé, aucun doublon n’est créé. Les champs non extraits et le
          parcours existant en cas d’extraction vide sont conservés.
        </p>
      )}
      <ol className="import-progress" aria-label="Progression de l’importation">
        {["Document PDF", "Parcours extrait"].map((label, i) => (
          <li
            key={label}
            aria-current={i === (step === 0 ? 0 : 1) ? "step" : undefined}
          >
            <span aria-hidden="true">
              {i < (step === 0 ? 0 : 1) ? <CheckCircle2 size={16} /> : i + 1}
            </span>
            {label}
          </li>
        ))}
      </ol>
      <Card className="import-surface">
        <p className="import-kicker">{step === 0 ? "01 / DOCUMENT" : step === 1 ? "02 / VÉRIFICATION FACULTATIVE" : "03 / PARCOURS"}</p>
        <h2 className="import-step-heading" ref={heading} tabIndex={-1}>
          {
            [
              "1. Choisir le document",
              "Corriger les informations extraites",
              draft.events.length
                ? "Parcours extrait du CV"
                : "Extraction du parcours incomplète",
            ][step]
          }
        </h2>
        {!!errors.length && (
          <div
            className="import-errors"
            role="alert"
            tabIndex={-1}
            ref={errorBox}
          >
            <strong>Quelques points à vérifier</strong>
            <ul>
              {errors.map((error, i) => (
                <li key={i}>{error}</li>
              ))}
            </ul>
          </div>
        )}
        <form
          noValidate
          onSubmit={(event) => {
            event.preventDefault();
            if (step === 0) void analyze();
            else if (step === 1) next();
            else void save();
          }}
        >
          <fieldset
            disabled={busy || fileBusy || analyzing}
            className="import-fieldset"
          >
            {step === 0 && (
              <>
                <div
                  className={`import-upload ${dragging ? "dragging" : ""}`}
                  onDragOver={(e) => {
                    e.preventDefault();
                    setDragging(true);
                  }}
                  onDragLeave={() => setDragging(false)}
                  onDrop={(e) => {
                    e.preventDefault();
                    setDragging(false);
                    void upload(Array.from(e.dataTransfer.files));
                  }}
                >
                  <span className="import-upload-icon" aria-hidden="true"><Upload size={29} /></span>
                  <h3>
                    {file
                      ? "Document prêt à être vérifié"
                      : "Déposez votre CV PDF ici"}
                  </h3>
                  <p className="muted small">
                    Glissez le fichier ici ou cliquez pour le choisir · PDF, 5 Mo et 30 pages maximum. Le document est
                    analysé par le serveur de cette application, sans service
                    externe.
                  </p>
                  <Field
                    label={file ? "Remplacer le CV PDF" : "Choisir un CV PDF"}
                  >
                    <input
                      type="file"
                      accept=".pdf,application/pdf"
                      onChange={(e) => {
                        const files = Array.from(e.target.files ?? []);
                        if (files.length) void upload(files);
                        e.target.value = "";
                      }}
                    />
                  </Field>
                  {file && (
                    <p className="import-document-name">
                      <FileText size={16} aria-hidden="true" /> {file.name} ·{" "}
                      {Math.ceil(file.size / 1024)} Ko
                    </p>
                  )}
                </div>
                <p className="muted small mt-4">
                  Cliquez sur « Analyser le CV » pour lire le texte réel et
                  générer le parcours automatiquement. Un document numérisé sans
                  texte nécessite un OCR. Remplacer le document efface les
                  résultats de l’analyse précédente.
                </p>
                {url && (
                  <>
                    <div className="import-preview"><div className="import-preview-heading"><FileText size={17} aria-hidden="true" /><strong>Aperçu du document sélectionné</strong></div><iframe
                      src={url}
                      title="Aperçu du CV PDF importé"
                      className="import-pdf"
                    /></div>
                    <p className="small muted">
                      Si le lecteur PDF est indisponible :{" "}
                      <a
                        className="text-link"
                        href={url}
                        target="_blank"
                        rel="noreferrer"
                      >
                        Ouvrir le document dans un nouvel onglet
                      </a>
                      .
                    </p>
                  </>
                )}
              </>
            )}
            {step === 1 && (
              <>
                <div className="import-mode">
                  <Badge tone="blue">
                    Correction facultative après extraction
                  </Badge>
                  <p className="muted small">
                    Les champs absents peuvent rester vides. Les valeurs
                    proposées proviennent du texte du PDF ; vérifiez les
                    ambiguïtés et les dates si nécessaire.
                  </p>
                </div>
                <div className="form-grid">
                  <Field label="Nom et prénom">
                    <input
                      value={draft.name}
                      onChange={(e) => patch({ name: e.target.value })}
                      autoComplete="off"
                    />
                  </Field>
                  <Field label="Titre professionnel">
                    <input
                      value={draft.title}
                      onChange={(e) => patch({ title: e.target.value })}
                    />
                  </Field>
                  <Field label="Localisation">
                    <input
                      value={draft.city}
                      onChange={(e) => patch({ city: e.target.value })}
                      placeholder="Ville si connue"
                    />
                  </Field>
                  <Field label="E-mail disponible">
                    <input
                      type="email"
                      value={draft.email}
                      onChange={(e) => patch({ email: e.target.value })}
                    />
                  </Field>
                  <Field
                    label="Autre contact disponible"
                    hint="Téléphone ou autre contact, si connu."
                  >
                    <input
                      value={draft.contact}
                      onChange={(e) => patch({ contact: e.target.value })}
                    />
                  </Field>
                  <Field
                    label="Années d’expérience déclarées"
                    hint="Total confirmé, sans additionner les périodes simultanées."
                  >
                    <input
                      type="number"
                      min="0"
                      max="60"
                      step="0.5"
                      value={draft.years}
                      onChange={(e) => patch({ years: e.target.value })}
                    />
                  </Field>
                  <Field label="Disponibilité">
                    <select
                      value={draft.availability}
                      onChange={(e) =>
                        patch({
                          availability: e.target
                            .value as CVImportDraft["availability"],
                        })
                      }
                    >
                      <option value="">Non extraite</option>
                      {["Immédiate", "Sous 1 mois", "Sous 3 mois"].map(
                        (value) => (
                          <option key={value}>{value}</option>
                        ),
                      )}
                    </select>
                  </Field>
                  <Field
                    label="Compétences principales"
                    hint="Séparées par des virgules ; utilisées par la recherche et le matching."
                  >
                    <input
                      defaultValue={draft.skills.join(", ")}
                      onChange={(e) =>
                        patch({ skills: parseSkills(e.target.value) })
                      }
                    />
                  </Field>
                  <Field label="Contrat souhaité">
                    <input
                      value={draft.contract}
                      onChange={(e) => patch({ contract: e.target.value })}
                    />
                  </Field>
                  <Field label="Mode de travail souhaité">
                    <input
                      value={draft.mode}
                      onChange={(e) => patch({ mode: e.target.value })}
                    />
                  </Field>
                  <Field label="Langues">
                    <input
                      defaultValue={draft.languages.join(", ")}
                      onChange={(e) =>
                        patch({ languages: parseSkills(e.target.value) })
                      }
                    />
                  </Field>
                  <Field label="Résumé professionnel" className="span-2">
                    <textarea
                      rows={3}
                      value={draft.bio}
                      onChange={(e) => patch({ bio: e.target.value })}
                    />
                  </Field>
                </div>
                <CareerEditor
                  events={draft.events}
                  onChange={(events) => patch({ events })}
                />
              </>
            )}
            {step === 2 && (
              <>
                <div className="import-review-summary">
                  <div>
                    <h3>{draft.name || "Nom non extrait"}</h3>
                    <p>
                      {draft.title || "Titre non extrait"}
                      {draft.city ? ` · ${draft.city}` : ""}
                    </p>
                    <p className="muted small">
                      {draft.skills.slice(0, 6).join(", ")}
                      {draft.skills.length > 6
                        ? ` +${draft.skills.length - 6}`
                        : ""}
                    </p>
                    <strong className="small">
                      {draft.events.length} étapes identifiées
                    </strong>
                    <p className="muted small">
                      {[draft.email, draft.contact]
                        .filter(Boolean)
                        .join(" · ") || "Contact non renseigné"}
                    </p>
                  </div>
                  <Badge tone={draft.events.length ? "blue" : "amber"}>
                    {draft.events.length
                      ? "Texte PDF analysé"
                      : "Extraction du parcours incomplète"}
                  </Badge>
                </div>
                <div className="analysis-summary" role="status">
                  {!draft.events.some((e) => e.start) && (
                    <strong>
                      Extraction du parcours incomplète : aucune chronologie
                      datée disponible.
                    </strong>
                  )}
                </div>
                <CareerPath events={draft.events} />
                {analysis && (
                  <details className="analysis-technical">
                    <summary>Détails de l’extraction</summary>
                    <div className="analysis-report">
                      {!draft.events.some((e) => e.start) && (
                        <p role="status">
                          <strong>Extraction du parcours incomplète.</strong>{" "}
                          Aucune étape datée exploitable : aucun schéma
                          chronologique n’a été généré. Le PDF et les
                          informations extraites sont conservés ; vous pouvez
                          réanalyser ou corriger facultativement.
                        </p>
                      )}
                      <p className="small muted">
                        {analysis.report.pageCount} page(s) lue(s) ·{" "}
                        {draft.events.length} étape(s) identifiée(s).
                        Structuration automatique par règles locales,
                        susceptible d’erreurs.
                      </p>
                      {!!analysis.report.missingFields.length && (
                        <p>
                          <strong>Non extraits à l’analyse :</strong>{" "}
                          {analysis.report.missingFields.join(" · ")}. Ces
                          champs peuvent rester inconnus.
                        </p>
                      )}
                      {!!analysis.report.warnings.length && (
                        <details>
                          <summary>
                            Points à vérifier ({analysis.report.warnings.length}
                            )
                          </summary>
                          <ul>
                            {analysis.report.warnings.map((warning, i) => (
                              <li key={i}>{warning}</li>
                            ))}
                          </ul>
                        </details>
                      )}
                      <details>
                        <summary>Consulter le texte réellement extrait</summary>
                        <pre className="extracted-text">{analysis.text}</pre>
                      </details>
                    </div>
                  </details>
                )}
                <div className="import-correction-action">
                  <Button variant="secondary" onClick={() => void analyze()}>
                    Réanalyser le CV
                  </Button>
                  <Button variant="secondary" onClick={() => setStep(1)}>
                    Corriger les informations (facultatif)
                  </Button>
                  <ActionLink href="/app/talents" variant="ghost">
                    Revenir à la Base de talents
                  </ActionLink>
                </div>
                <p className="muted small mt-4">
                  Les compétences des étapes décrivent le parcours. Vérifiez
                  leur présence dans les compétences principales si elles
                  doivent être utilisées par le matching.
                </p>
                <label className="check-label mt-4">
                  <input
                    type="checkbox"
                    checked={confirmed}
                    onChange={(e) => setConfirmed(e.target.checked)}
                  />
                  J’ai vérifié les informations, les compétences et les dates du
                  profil (facultatif).
                </label>
              </>
            )}
            <div className="import-navigation">
              {step > 0 ? (
                <Button
                  variant="secondary"
                  onClick={() => {
                    setErrors([]);
                    setStep(step === 1 ? 2 : 0);
                  }}
                >
                  <ArrowLeft size={16} />
                  {step === 1 ? "Revenir au parcours" : "Changer de PDF"}
                </Button>
              ) : (
                <ActionLink href="/app" variant="secondary">
                  Tableau de bord
                </ActionLink>
              )}
              <Button type="submit" busy={busy || fileBusy || analyzing}>
                {step === 2
                  ? candidateId
                    ? "Mettre à jour ce profil"
                    : "Enregistrer le profil"
                  : step === 1
                    ? "Actualiser le parcours"
                    : analyzing
                      ? "Analyse du PDF…"
                      : "Analyser le CV"}
                <ArrowRight size={16} />
              </Button>
            </div>
          </fieldset>
        </form>
        {analyzing && (
          <div role="status" className="analysis-progress">
            <p>Lecture du PDF et identification des étapes en cours…</p>
            <Button
              variant="secondary"
              onClick={() => controller.current?.abort()}
            >
              Annuler l’analyse
            </Button>
          </div>
        )}
      </Card>
      <p className="muted small mt-4">
        Prototype local : utilisez des données fictives. Le brouillon reste dans
        cette page jusqu’à l’enregistrement. Ce stockage ne remplace pas un
        système sécurisé de production.
      </p>
      {duplicates && (
        <Modal
          title="Vérifier les doublons probables"
          onClose={() => setDuplicates(null)}
        >
          <p>
            Un nom, un e-mail ou un contact similaire existe déjà. Vérifiez les
            fiches avant de{" "}
            {candidateId
              ? "mettre à jour ce profil"
              : "créer un profil distinct"}
            .
          </p>
          <ul className="import-duplicates">
            {duplicates.map((c) => (
              <li key={c.id}>
                <strong>{c.name}</strong>
                <p>
                  {c.title} · {c.email || c.contact || "Contact non renseigné"}
                </p>
                <a
                  className="text-link"
                  href={`/app/talents/${c.id}`}
                  target="_blank"
                  rel="noreferrer"
                >
                  Consulter la fiche (nouvel onglet)
                </a>
              </li>
            ))}
          </ul>
          <p className="small muted">
            {candidateId
              ? "La mise à jour conserve l’identifiant de ce profil et ne modifie pas les autres fiches."
              : "Créer un profil distinct conserve intégralement les profils existants."}
          </p>
          <div className="modal-actions">
            <Button variant="secondary" onClick={() => setDuplicates(null)}>
              Revenir à la vérification
            </Button>
            <Button onClick={() => void save(duplicates.map((c) => c.id))}>
              {candidateId
                ? "Mettre à jour ce profil après vérification"
                : "Créer un profil distinct après vérification"}
            </Button>
          </div>
        </Modal>
      )}
    </div>
  );
}
