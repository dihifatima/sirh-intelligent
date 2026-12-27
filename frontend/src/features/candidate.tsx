"use client";
import { useEffect, useRef, useState, type FormEvent } from "react";
import {
  ArrowRight,
  Check,
  CheckCircle2,
  FileText,
  Save,
  ShieldCheck,
  Sparkles,
  Upload,
} from "lucide-react";
import { useDemo, withActivity } from "@/components/demo-provider";
import {
  ActionLink,
  Avatar,
  Badge,
  Button,
  Card,
  DemoNote,
  Field,
  PageHeader,
  StatusBadge,
} from "@/components/ui";
import type { Availability, Candidate } from "@/lib/types";
import { parseSkills, today } from "@/lib/utils";
import { cities } from "@/services/matching";
import { readCV, saveCV, validatePDF } from "@/services/cv-storage";
import { isReadablePDF } from "@/services/pdf-structure";
import { simulateExtraction } from "@/services/mock";
import {
  createPublicDraft,
  upsertPublicProfile,
  mainCandidate,
  updateCandidateProfile,
} from "@/services/profiles";

export function ProfileFields({
  candidate,
  extraction = false,
}: {
  candidate: Candidate;
  extraction?: boolean;
}) {
  return (
    <>
      <Field label="Nom complet *">
        <input
          name="name"
          required
          maxLength={80}
          defaultValue={candidate.name}
          autoComplete="name"
        />
      </Field>
      <Field label="Titre professionnel *">
        <input
          name="title"
          required
          maxLength={100}
          defaultValue={candidate.title}
        />
      </Field>
      <Field label="Adresse e-mail *">
        <input
          name="email"
          type="email"
          required
          maxLength={120}
          defaultValue={candidate.email}
          autoComplete="email"
        />
      </Field>
      <Field label="Ville *">
        <select name="city" defaultValue={candidate.city}>
          {cities.map((c) => (
            <option key={c}>{c}</option>
          ))}
        </select>
      </Field>
      <Field label="Années d’expérience *">
        <input
          name="years"
          type="number"
          min={0}
          max={50}
          required
          defaultValue={candidate.years}
        />
      </Field>
      <Field label="Disponibilité">
        <select name="availability" defaultValue={candidate.availability}>
          {["Immédiate", "Sous 1 mois", "Sous 3 mois"].map((v) => (
            <option key={v}>{v}</option>
          ))}
        </select>
      </Field>
      <Field
        label="Compétences *"
        className="span-2"
        hint="Séparez les compétences par des virgules."
      >
        <input
          name="skills"
          required
          maxLength={500}
          defaultValue={candidate.skills.join(", ")}
        />
      </Field>
      <Field label="À propos" className="span-2">
        <textarea
          name="bio"
          rows={3}
          maxLength={2000}
          defaultValue={candidate.bio}
        />
      </Field>
      <Field label="Formation" className="span-2">
        <input
          name="education"
          maxLength={250}
          defaultValue={candidate.education}
        />
      </Field>
      <Field label="Entreprise de l’expérience principale">
        <input
          name="company"
          maxLength={120}
          defaultValue={candidate.experiences[0]?.company ?? ""}
        />
      </Field>
      <Field label="Période de cette expérience">
        <input
          name="period"
          maxLength={80}
          defaultValue={candidate.experiences[0]?.period ?? ""}
          placeholder="2023 – aujourd’hui"
        />
      </Field>
      <Field label="Intitulé de l’expérience">
        <input
          name="experienceTitle"
          maxLength={100}
          defaultValue={candidate.experiences[0]?.title ?? ""}
        />
      </Field>
      <Field label="Langues" hint="Séparées par des virgules">
        <input
          name="languages"
          maxLength={300}
          defaultValue={candidate.languages.join(", ")}
        />
      </Field>
      <Field label="Description de l’expérience" className="span-2">
        <textarea
          name="experienceDescription"
          rows={2}
          maxLength={1500}
          defaultValue={candidate.experiences[0]?.description ?? ""}
        />
      </Field>
      {!extraction && (
        <>
          <Field label="Contrat souhaité">
            <select name="contract" defaultValue={candidate.contract}>
              {["CDI", "CDD", "Stage", "Freelance"].map((c) => (
                <option key={c}>{c}</option>
              ))}
            </select>
          </Field>
          <Field label="Mode de travail">
            <select name="mode" defaultValue={candidate.mode}>
              {["Hybride", "Présentiel", "Télétravail"].map((c) => (
                <option key={c}>{c}</option>
              ))}
            </select>
          </Field>
        </>
      )}
      {extraction && (
        <label className="checkbox-field span-2">
          <input type="checkbox" required />
          J’ai vérifié et corrigé les informations de cet exemple avant de les
          valider.
        </label>
      )}
    </>
  );
}
export function readProfile(
  form: HTMLFormElement,
  original: Candidate,
): Candidate | null {
  const values = new FormData(form);
  const get = (name: string) => String(values.get(name) ?? "").trim();
  const skills = parseSkills(get("skills"));
  if (
    !get("name") ||
    !get("title") ||
    !skills.length ||
    !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(get("email")) ||
    !Number.isFinite(Number(get("years"))) ||
    Number(get("years")) < 0 ||
    Number(get("years")) > 50
  )
    return null;
  return {
    ...original,
    name: get("name"),
    title: get("title"),
    email: get("email"),
    city: get("city"),
    years: Number(get("years")),
    availability: get("availability") as Availability,
    skills,
    bio: get("bio"),
    education: get("education"),
    languages: parseSkills(get("languages")),
    contract: get("contract") || original.contract,
    mode: get("mode") || original.mode,
    updatedAt: today(),
    experiences: get("company")
      ? [
          {
            company: get("company"),
            title: get("experienceTitle"),
            period: get("period"),
            description: get("experienceDescription"),
          },
          ...original.experiences.slice(1),
        ]
      : original.experiences.slice(1),
  };
}
export function ProfilePage() {
  const { data, update, toast } = useDemo();
  const profile = mainCandidate(data);
  const [error, setError] = useState("");
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const next = readProfile(event.currentTarget, profile);
    if (!next) {
      setError("Renseignez un nom, un titre et au moins une compétence.");
      return;
    }
    update((s) =>
      withActivity(
        updateCandidateProfile(s, next),
        "Profil candidat mis à jour",
        `${next.name} · ${next.title}`,
        "profile",
      ),
    );
    setError("");
    toast("Votre profil a été mis à jour dans la base de talents.");
  }
  return (
    <>
      <PageHeader
        eyebrow="VOTRE PARCOURS, VOTRE SINGULARITÉ"
        title="Un profil qui vous ressemble."
        description="Mettez en valeur vos compétences et gardez vos informations à jour."
        action={
          <ActionLink href="/candidat/cv" variant="secondary">
            <FileText size={16} />
            Mon CV
          </ActionLink>
        }
      />
      <div className="profile-edit-grid">
        <Card className="profile-summary">
          <Avatar name={profile.name} color={profile.color} size="lg" />
          <h2>{profile.name}</h2>
          <p>{profile.title}</p>
          <span className="muted small">
            {profile.city} · {profile.years} ans d’expérience
          </span>
          <StatusBadge status={profile.availability} />
          <div className="profile-summary-divider" />
          <ShieldCheck className="text-teal" size={25} />
          <h3>Un seul profil, plusieurs opportunités.</h3>
          <p className="small muted">
            Vos modifications sont visibles par les recruteurs et les
            conseillers dans cette démonstration.
          </p>
          <Badge tone={profile.cvValidated ? "green" : "amber"}>
            {profile.cvValidated ? "CV validé" : "CV à compléter"}
          </Badge>
        </Card>
        <Card
          title="Mes informations professionnelles"
          subtitle="Les champs marqués d’un astérisque sont obligatoires."
        >
          <form className="form-grid" onSubmit={submit}>
            <ProfileFields candidate={profile} />
            {error && (
              <p className="form-error span-2" role="alert">
                {error}
              </p>
            )}
            <div className="modal-actions span-2">
              <Button type="submit">
                <Save size={17} />
                Enregistrer mon profil
              </Button>
            </div>
          </form>
        </Card>
      </div>
    </>
  );
}
export function CVPage({
  publicDeposit = false,
  onValidated,
}: { publicDeposit?: boolean; onValidated?: (id: string) => void } = {}) {
  const { data, update, toast } = useDemo();
  const [publicDraft] = useState(createPublicDraft);
  const profile = publicDeposit ? publicDraft : mainCandidate(data);
  const [file, setFile] = useState<File | null>(null);
  const [url, setUrl] = useState<string | null>(null);
  const [draft, setDraft] = useState<Candidate | null>(null);
  const [stage, setStage] = useState<
    "idle" | "extracting" | "review" | "validated"
  >(!publicDeposit && profile.cvValidated ? "validated" : "idle");
  const [error, setError] = useState("");
  const [saving, setSaving] = useState(false);
  const [dragging, setDragging] = useState(false);
  const [edited, setEdited] = useState(false);
  const uploadStarted = useRef(false);
  const inputRef = useRef<HTMLInputElement>(null);
  const uploadPending = useRef(false);
  const errorRef = useRef<HTMLDivElement>(null);
  const [errorVersion, setErrorVersion] = useState(0);
  useEffect(() => {
    if (!error) return;
    errorRef.current?.focus({ preventScroll: true });
    errorRef.current?.scrollIntoView?.({ block: "center" });
  }, [error, errorVersion]);
  useEffect(() => {
    if (publicDeposit) return;
    let active = true;
    readCV(profile.id)
      .then((saved) => {
        if (active && saved && !uploadStarted.current) {
          setFile(saved);
          setUrl(URL.createObjectURL(saved));
        }
      })
      .catch(() => {
        if (active)
          setError(
            "Le fichier local est inaccessible. Vous pouvez déposer un nouveau PDF.",
          );
      });
    return () => {
      active = false;
    };
  }, [profile.id, publicDeposit]);
  useEffect(
    () => () => {
      if (url) URL.revokeObjectURL(url);
    },
    [url],
  );
  async function upload(next: File) {
    if (uploadPending.current || stage === "extracting" || saving) return;
    uploadPending.current = true;
    uploadStarted.current = true;
    setError("");
    setFile(null);
    setDraft(null);
    setUrl(null);
    setStage("extracting");
    try {
      const invalid = await validatePDF(next);
      if (invalid) {
        setError(invalid);
        setStage("idle");
        return;
      }
      if (!(await isReadablePDF(next))) {
        setError("Ce PDF est illisible ou corrompu.");
        setStage("idle");
        return;
      }
      setFile(next);
      setEdited(false);
      setUrl(URL.createObjectURL(next));
      setDraft(simulateExtraction(profile));
      setStage("review");
    } catch {
      setError("Ce fichier ne peut pas \u00eatre lu. S\u00e9lectionnez un PDF accessible sur votre ordinateur.");
      setStage("idle");
    } finally {
      uploadPending.current = false;
    }
  }
  async function validate(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!draft || !file) return;
    const next = readProfile(event.currentTarget, draft);
    if (!next) {
      setError(
        "Complétez le nom, le titre et les compétences avant validation.",
      );
      return;
    }
    setSaving(true);
    setError("");
    try {
      // Check duplicates before saving the PDF; never overwrite a different profile.
      if (publicDeposit) upsertPublicProfile(data, next);
      await saveCV(profile.id, file);
      const validated: Candidate = {
        ...next,
        ingestedAt: today(),
        processingStatus: "Normalisé",
        cvName: file.name,
        cvValidated: true,
        source: "CV déposé",
        sourceUrl: undefined,
      };
      const persisted = update((s) =>
        withActivity(
          publicDeposit
            ? upsertPublicProfile(s, validated)
            : updateCandidateProfile(s, validated),
          "CV validé et profil enrichi",
          `${validated.name} · ${file.name}`,
          "profile",
        ),
      );
      if (!persisted) {
        setError(
          "Le PDF est conservé dans ce navigateur, mais le profil n’a pas pu être enregistré durablement. Libérez de l’espace puis validez à nouveau. Vos saisies restent dans ce formulaire.",
        );
        return;
      }
      setStage("validated");
      onValidated?.(validated.id);
      toast("CV enregistré et informations validées. Votre profil est à jour.");
    } catch (cause) {
      setErrorVersion((version) => version + 1);
      setError(
        cause instanceof Error
          ? cause.message
          : "Impossible d’enregistrer ce CV.",
      );
    } finally {
      setSaving(false);
    }
  }
  return (
    <>
      <PageHeader
        eyebrow="VOTRE EXPÉRIENCE MÉRITE D’ÊTRE DÉCOUVERTE"
        title={
          publicDeposit
            ? "Déposez votre CV, sans compte."
            : "Votre CV, le début d’une rencontre."
        }
        description="Sélectionnez un PDF, vérifiez les exemples proposés et validez votre profil professionnel."
      />
      <div className="alert mb-5">
        <Sparkles size={18} />
        <p>
          <strong>Mode démonstration.</strong> Les informations proposées sont
          des exemples modifiables. Elles ne sont pas encore extraites
          automatiquement du document. Utilisez des informations fictives
          uniquement. Le dépôt alimente la base locale de talents et ne
          constitue pas une candidature.
        </p>
      </div>
      <div className="cv-steps">
        <div className="active">
          <span>{stage !== "idle" ? <Check size={15} /> : "1"}</span>Déposer le
          CV
        </div>
        <i />
        <div
          className={
            stage === "review" || stage === "validated" ? "active" : ""
          }
        >
          <span>{stage === "validated" ? <Check size={15} /> : "2"}</span>
          Vérifier les informations
        </div>
        <i />
        <div className={stage === "validated" ? "active" : ""}>
          <span>3</span>Valider le profil
        </div>
      </div>
      {error && (
        <div ref={errorRef} tabIndex={-1} role="alert" className="alert alert-error">
          {error}
        </div>
      )}
      {stage === "validated" && (
        <div className="success-banner">
          <CheckCircle2 size={25} />
          <div>
            <h3>Votre CV est enregistré et votre profil est à jour.</h3>
            <p>{profile.cvName} · Informations validées par vos soins.</p>
          </div>
          <ActionLink
            href={publicDeposit ? "/" : "/candidat/offres"}
            variant="secondary"
          >
            {publicDeposit ? "Retour à l’accueil" : "Découvrir les offres"}{" "}
            <ArrowRight size={15} />
          </ActionLink>
        </div>
      )}
      <div
        className={`cv-workspace ${stage === "review" ? "cv-workspace-review" : ""}`}
      >
        <div className="stack">
          <Card>
            <div
              className={`drop-zone ${dragging ? "dragging" : ""}`}
              onDragOver={(e) => {
                e.preventDefault();
                setDragging(true);
              }}
              onDragLeave={() => setDragging(false)}
              onDrop={(e) => {
                e.preventDefault();
                setDragging(false);
                const next = e.dataTransfer.files[0];
                if (next) void upload(next);
              }}
            >
              <span className="upload-circle">
                <Upload size={28} />
              </span>
              <h2>{file ? "Mettre à jour mon CV" : "Glissez votre CV ici"}</h2>
              <p>ou sélectionnez un document depuis votre ordinateur</p>
              <input
                ref={inputRef}
                type="file"
                accept="application/pdf,.pdf"
                className="sr-only"
                aria-label="Choisir un CV PDF"
                onChange={(e) => {
                  const next = e.target.files?.[0];
                  if (next) void upload(next);
                  e.target.value = "";
                }}
              />
              <Button
                variant="secondary"
                disabled={stage === "extracting" || saving}
                onClick={() => inputRef.current?.click()}
              >
                <FileText size={16} />
                Choisir un fichier PDF
              </Button>
              <small>PDF uniquement · 5 Mo maximum</small>
            </div>
            <div className="local-storage-note">
              <ShieldCheck size={16} />
              <p>
                Votre PDF reste dans ce navigateur. Il n’est envoyé à aucun
                serveur.
              </p>
            </div>
          </Card>
          {url && (
            <Card
              title="PDF sélectionné dans ce navigateur"
              action={
                <a className="text-link" href={url} download={file?.name}>
                  Télécharger
                </a>
              }
            >
              <p className="small muted mb-3 break-all">
                {file?.name} · {file ? Math.ceil(file.size / 1024) : 0} Ko
              </p>
              <iframe
                className="pdf-preview"
                src={url}
                title="Aperçu du CV PDF déposé"
              />
            </Card>
          )}
        </div>
        {stage === "extracting" ? (
          <Card>
            <div className="search-loading" role="status">
              <span className="loading-ring" />
              <h3>Préparation des informations…</h3>
              <p>
                Préparation du formulaire de démonstration. Aucune lecture du
                contenu du PDF.
              </p>
            </div>
          </Card>
        ) : stage === "review" && draft ? (
          <Card
            title="Vérifiez et corrigez les informations"
            subtitle="Vous gardez le contrôle sur votre profil."
          >
            <div className="alert mb-5">
              <Sparkles size={18} />
              <p>
                <strong>
                  {edited
                    ? "Informations modifiées par vos soins, à valider."
                    : "Exemples fictifs préremplis, à vérifier."}
                </strong>{" "}
                Comparez ces informations avec votre PDF et corrigez-les avant
                de les valider.
              </p>
            </div>
            <form
              key={file?.name + String(file?.lastModified)}
              onSubmit={validate}
              onChange={() => setEdited(true)}
              className="form-grid"
            >
              <ProfileFields candidate={draft} extraction />
              <div className="modal-actions span-2">
                <Button type="submit" busy={saving}>
                  <CheckCircle2 size={16} />
                  Valider et enregistrer mon CV
                </Button>
              </div>
            </form>
          </Card>
        ) : (
          <Card className="cv-explanation">
            <span className="icon-tile teal">
              <Sparkles size={23} />
            </span>
            <h2>
              Un parcours simple,
              <br />
              un profil plus complet.
            </h2>
            <div>
              <span>01</span>
              <section>
                <h3>Un document, votre expérience</h3>
                <p>
                  Déposez un PDF pour le prévisualiser directement dans ce
                  navigateur.
                </p>
              </section>
            </div>
            <div>
              <span>02</span>
              <section>
                <h3>Vous avez le dernier mot</h3>
                <p>
                  Vérifiez les compétences, l’expérience et la formation des
                  exemples proposés, puis adaptez-les au document déposé.
                </p>
              </section>
            </div>
            <div>
              <span>03</span>
              <section>
                <h3>Prêt pour les bonnes opportunités</h3>
                <p>
                  Votre profil validé rejoint la base consultée par les
                  utilisateurs RH.
                </p>
              </section>
            </div>
            <DemoNote>
              Le prototype ne lit pas réellement le texte du PDF. L’extraction
              sera assurée par le futur service dédié.
            </DemoNote>
          </Card>
        )}
      </div>
    </>
  );
}
