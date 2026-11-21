"use client";
import { mainCandidate } from "@/services/profiles";
import Link from "next/link";
import { useState, type FormEvent } from "react";
import {
  ArrowLeft,
  ArrowRight,
  BriefcaseBusiness,
  Building2,
  CalendarDays,
  CheckCircle2,
  Clock3,
  MapPin,
  Pencil,
  Plus,
  Search,
  Send,
  Wallet,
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
  Modal,
  PageHeader,
  Score,
  StatusBadge,
} from "@/components/ui";
import type { Job, Role } from "@/lib/types";
import { formatDate, normalize, parseSkills, today, uid } from "@/lib/utils";
import {
  cities,
  jobCriteria,
  scoreCandidate,
  searchCandidates,
} from "@/services/matching";
import { TalentRow } from "./talents";

function JobEditor({ job, onClose }: { job?: Job; onClose: () => void }) {
  const { data, update, toast } = useDemo();
  const [error, setError] = useState("");
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const get = (key: string) => String(form.get(key) ?? "").trim();
    if (
      ["title", "company", "city", "description", "missions"].some(
        (k) => !get(k),
      ) ||
      !parseSkills(get("skills")).length
    ) {
      setError(
        "Complétez les champs obligatoires avec au moins une compétence.",
      );
      return;
    }
    const next: Job = {
      id: job?.id ?? uid(),
      title: get("title"),
      company: get("company"),
      city: get("city"),
      contract: get("contract"),
      mode: get("mode"),
      salary: get("salary") || "À discuter",
      skills: parseSkills(get("skills")),
      minYears: Number(get("minYears")),
      description: get("description"),
      missions: get("missions"),
      status: get("status") as Job["status"],
      createdAt: job?.createdAt ?? today(),
    };
    update((s) =>
      withActivity(
        {
          ...s,
          jobs: job
            ? s.jobs.map((j) => (j.id === job.id ? next : j))
            : [next, ...s.jobs],
        },
        job ? "Offre mise à jour" : "Nouvelle offre créée",
        `${next.title} · ${next.status}`,
        "job",
      ),
    );
    toast(
      job
        ? "Les modifications de l’offre sont enregistrées."
        : "Votre offre a été créée.",
    );
    onClose();
  }
  return (
    <Modal
      wide
      title={job ? "Modifier l’offre d’emploi" : "Créer une offre d’emploi"}
      onClose={onClose}
    >
      <form className="form-grid" onSubmit={submit}>
        <Field label="Intitulé du poste *" className="span-2">
          <input
            name="title"
            required
            maxLength={100}
            defaultValue={job?.title}
            placeholder="Ex. Développeur Frontend React"
          />
        </Field>
        <Field label="Entreprise *">
          <input
            name="company"
            required
            maxLength={80}
            defaultValue={job?.company ?? data.settings.organization}
          />
        </Field>
        <Field label="Localisation *">
          <select name="city" defaultValue={job?.city ?? "Marrakech"}>
            {cities.map((c) => (
              <option key={c}>{c}</option>
            ))}
          </select>
        </Field>
        <Field label="Type de contrat">
          <select name="contract" defaultValue={job?.contract ?? "CDI"}>
            {["CDI", "CDD", "Stage", "Freelance"].map((c) => (
              <option key={c}>{c}</option>
            ))}
          </select>
        </Field>
        <Field label="Mode de travail">
          <select name="mode" defaultValue={job?.mode ?? "Hybride"}>
            {["Hybride", "Présentiel", "Télétravail"].map((c) => (
              <option key={c}>{c}</option>
            ))}
          </select>
        </Field>
        <Field label="Expérience minimale (années) *">
          <input
            type="number"
            min={0}
            max={40}
            name="minYears"
            required
            defaultValue={job?.minYears ?? 3}
          />
        </Field>
        <Field label="Rémunération indicative">
          <input
            name="salary"
            maxLength={80}
            defaultValue={job?.salary}
            placeholder="Ex. 14 000 – 18 000 MAD / mois"
          />
        </Field>
        <Field
          label="Compétences recherchées *"
          hint="Séparez chaque compétence par une virgule."
          className="span-2"
        >
          <input
            name="skills"
            maxLength={300}
            required
            defaultValue={job?.skills.join(", ")}
            placeholder="React, TypeScript, Git"
          />
        </Field>
        <Field label="Présentation du poste *" className="span-2">
          <textarea
            name="description"
            rows={3}
            maxLength={3000}
            required
            defaultValue={job?.description}
            placeholder="Présentez l’équipe, le projet et le poste…"
          />
        </Field>
        <Field label="Missions principales *" className="span-2">
          <textarea
            name="missions"
            rows={3}
            required
            maxLength={3000}
            defaultValue={job?.missions}
            placeholder="Une mission par ligne…"
          />
        </Field>
        <Field label="Statut de l’offre">
          <select name="status" defaultValue={job?.status ?? "Publiée"}>
            {["Publiée", "Brouillon", "Clôturée"].map((s) => (
              <option key={s}>{s}</option>
            ))}
          </select>
        </Field>
        <p className="muted small form-note">
          Une offre publiée est visible dans les espaces candidat et conseiller.
          Aucun contenu ne quitte ce navigateur.
        </p>
        {error && (
          <p className="form-error span-2" role="alert">
            {error}
          </p>
        )}
        <div className="modal-actions span-2">
          <Button variant="secondary" type="button" onClick={onClose}>
            Annuler
          </Button>
          <Button type="submit">
            <CheckCircle2 size={16} />
            Enregistrer l’offre
          </Button>
        </div>
      </form>
    </Modal>
  );
}
export function JobsPage({
  role,
  initialQuery = "",
}: {
  role: Role;
  initialQuery?: string;
}) {
  const { data } = useDemo();
  const [query, setQuery] = useState(initialQuery);
  const [city, setCity] = useState("");
  const [status, setStatus] = useState("");
  const [create, setCreate] = useState(false);
  const jobs = data.jobs.filter(
    (j) =>
      (role === "recruteur" || j.status === "Publiée") &&
      (!status || j.status === status) &&
      (!city || j.city === city) &&
      normalize(`${j.title} ${j.company} ${j.skills.join(" ")}`).includes(
        normalize(query),
      ),
  );
  return (
    <>
      <PageHeader
        eyebrow={
          role === "candidat"
            ? "FAITES LE PROCHAIN PAS"
            : "LES OPPORTUNITÉS PRENNENT FORME"
        }
        title={
          role === "candidat"
            ? "Un poste à la hauteur de vos envies."
            : "Les offres d’emploi"
        }
        description={
          role === "recruteur"
            ? "Créez des opportunités et rapprochez-les des bons profils."
            : "Explorez les besoins des entreprises et découvrez les compétences recherchées."
        }
        action={
          role === "recruteur" && (
            <Button onClick={() => setCreate(true)}>
              <Plus size={18} />
              Créer une offre
            </Button>
          )
        }
      />
      <Card className="mb-5">
        <div className="filter-toolbar">
          <div className="input-with-icon">
            <Search size={18} />
            <input
              aria-label="Rechercher une offre"
              placeholder="Poste, entreprise ou compétence…"
              value={query}
              onChange={(e) => setQuery(e.target.value)}
            />
          </div>
          <select
            aria-label="Ville de l’offre"
            value={city}
            onChange={(e) => setCity(e.target.value)}
          >
            <option value="">Toutes les villes</option>
            {cities.map((c) => (
              <option key={c}>{c}</option>
            ))}
          </select>
          {role === "recruteur" && (
            <select
              aria-label="Statut de l’offre"
              value={status}
              onChange={(e) => setStatus(e.target.value)}
            >
              <option value="">Tous les statuts</option>
              {["Publiée", "Brouillon", "Clôturée"].map((s) => (
                <option key={s}>{s}</option>
              ))}
            </select>
          )}
        </div>
      </Card>
      <div className="results-caption">
        <strong>
          {jobs.length} opportunité{jobs.length !== 1 ? "s" : ""}
        </strong>
        <span>Données de démonstration</span>
      </div>
      <div className="job-grid">
        {jobs.map((j) => (
          <article className="card job-card" key={j.id}>
            <div className="flex-between">
              <span className="company-logo">
                {j.company
                  .split(" ")
                  .map((p) => p[0])
                  .slice(0, 2)
                  .join("")}
              </span>
              {role === "recruteur" ? (
                <StatusBadge status={j.status} />
              ) : (
                <Badge tone="teal">{j.contract}</Badge>
              )}
            </div>
            <p className="job-company">{j.company}</p>
            <h2>
              <Link href={`/${role}/offres/${j.id}`}>{j.title}</Link>
            </h2>
            <div className="job-meta">
              <span>
                <MapPin size={14} />
                {j.city}
              </span>
              <span>
                <BriefcaseBusiness size={14} />
                {j.contract}
              </span>
              <span>
                <Building2 size={14} />
                {j.mode}
              </span>
            </div>
            <p className="job-description">{j.description}</p>
            <div className="skill-list">
              {j.skills.map((s) => (
                <Badge tone="blue" key={s}>
                  {s}
                </Badge>
              ))}
            </div>
            <div className="job-card-footer">
              <span>
                {formatDate(j.createdAt)}
                {role === "recruteur" &&
                  ` · ${data.applications.filter((a) => a.jobId === j.id && a.status !== "Retirée").length} candidatures`}
              </span>
              <Link className="text-link" href={`/${role}/offres/${j.id}`}>
                Voir l’offre <ArrowRight size={15} />
              </Link>
            </div>
          </article>
        ))}
      </div>
      {!jobs.length && (
        <Card>
          <Empty
            title="Aucune offre pour ces critères"
            description="Modifiez vos mots-clés ou votre localisation pour découvrir d’autres opportunités."
            action={
              <Button
                variant="secondary"
                onClick={() => {
                  setQuery("");
                  setCity("");
                  setStatus("");
                }}
              >
                Réinitialiser les filtres
              </Button>
            }
          />
        </Card>
      )}
      {create && <JobEditor onClose={() => setCreate(false)} />}
    </>
  );
}
export function JobPage({ role, id }: { role: Role; id: string }) {
  const { data, update, toast } = useDemo();
  const [editing, setEditing] = useState(false);
  const [applying, setApplying] = useState(false);
  const [error, setError] = useState("");
  const job = data.jobs.find((j) => j.id === id);
  const profile = mainCandidate(data);
  const application = data.applications.find(
    (a) =>
      a.candidateId === profile.id && a.jobId === id && a.status !== "Retirée",
  );
  if (
    !job ||
    (role !== "recruteur" &&
      job.status !== "Publiée" &&
      !(role === "candidat" && application))
  )
    return (
      <Empty
        title="Offre indisponible"
        description="Cette offre n’existe pas ou n’est plus publiée."
        action={
          <ActionLink href={`/${role}/offres`}>Explorer les offres</ActionLink>
        }
      />
    );
  function apply(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!job) return;
    if (job.status !== "Publiée") {
      setError("Cette offre n’est plus ouverte aux candidatures.");
      return;
    }
    if (application) {
      setError("Vous avez déjà candidaté à cette offre.");
      return;
    }
    const note = String(
      new FormData(event.currentTarget).get("note") ?? "",
    ).trim();
    update((s) => {
      if (
        s.applications.some(
          (a) =>
            a.jobId === id &&
            a.candidateId === profile.id &&
            a.status !== "Retirée",
        ) ||
        s.jobs.find((j) => j.id === id)?.status !== "Publiée"
      )
        return s;
      return withActivity(
        {
          ...s,
          applications: [
            {
              id: uid(),
              candidateId: profile.id,
              jobId: id,
              status: "À examiner",
              date: today(),
              note,
            },
            ...s.applications,
          ],
        },
        "Nouvelle candidature reçue",
        `${profile.name} · ${job.title}`,
        "application",
      );
    });
    setApplying(false);
    toast("Candidature enregistrée. Retrouvez-la dans votre suivi.");
  }
  const matches = searchCandidates(data.candidates, jobCriteria(job)).slice(
    0,
    4,
  );
  const candidateMatch = scoreCandidate(profile, jobCriteria(job));
  return (
    <>
      <Link className="back-link" href={`/${role}/offres`}>
        <ArrowLeft size={16} />
        Toutes les offres
      </Link>
      <div className="job-detail-heading">
        <span className="company-logo large">
          {job.company
            .split(" ")
            .map((p) => p[0])
            .join("")}
        </span>
        <div>
          <p className="eyebrow">{job.company}</p>
          <h1>{job.title}</h1>
          <div className="job-meta">
            <span>
              <MapPin size={15} />
              {job.city}, Maroc
            </span>
            <span>
              <CalendarDays size={15} />
              Publié le {formatDate(job.createdAt, true)}
            </span>
          </div>
        </div>
        <StatusBadge status={job.status} />
      </div>
      <div className="job-detail-grid">
        <div className="stack">
          <Card title="Une nouvelle aventure professionnelle">
            <p className="leading-relaxed muted whitespace-pre-line">
              {job.description}
            </p>
            <h3 className="mt-7 mb-3">Vos missions</h3>
            <ul className="mission-list">
              {job.missions
                .split("\n")
                .filter(Boolean)
                .map((m, i) => (
                  <li key={i}>
                    <CheckCircle2 size={16} />
                    {m}
                  </li>
                ))}
            </ul>
            <h3 className="mt-7 mb-3">
              Les compétences qui feront la différence
            </h3>
            <div className="skill-list">
              {job.skills.map((s) => (
                <Badge key={s} tone="blue">
                  {s}
                </Badge>
              ))}
            </div>
            <p className="muted small mt-4">
              {job.minYears} ans d’expérience minimum souhaités.
            </p>
          </Card>
          {role !== "candidat" && (
            <Card
              title="Profils qui correspondent à cette offre"
              subtitle="Classement calculé avec les critères du poste"
            >
              {matches.map((m) => (
                <TalentRow
                  key={m.candidate.id}
                  match={m}
                  href={`/${role}/talents/${m.candidate.id}?offre=${job.id}`}
                />
              ))}
              {!matches.length && (
                <Empty description="Aucun profil ne possède actuellement les compétences de cette offre." />
              )}
              <DemoNote />
            </Card>
          )}
        </div>
        <aside className="stack">
          <Card title="L’essentiel du poste">
            <ul className="job-facts">
              <li>
                <BriefcaseBusiness size={18} />
                <div>
                  <small>Contrat</small>
                  <strong>{job.contract}</strong>
                </div>
              </li>
              <li>
                <Building2 size={18} />
                <div>
                  <small>Organisation</small>
                  <strong>{job.mode}</strong>
                </div>
              </li>
              <li>
                <Clock3 size={18} />
                <div>
                  <small>Expérience souhaitée</small>
                  <strong>{job.minYears} ans minimum</strong>
                </div>
              </li>
              <li>
                <Wallet size={18} />
                <div>
                  <small>Rémunération</small>
                  <strong>{job.salary}</strong>
                </div>
              </li>
            </ul>
            {role === "recruteur" ? (
              <div className="stack">
                <Button onClick={() => setEditing(true)}>
                  <Pencil size={16} />
                  Modifier l’offre
                </Button>
                <ActionLink
                  variant="secondary"
                  href={`/recruteur/candidatures?offre=${id}`}
                >
                  Voir les candidatures <ArrowRight size={16} />
                </ActionLink>
              </div>
            ) : role === "candidat" ? (
              application ? (
                <div className="application-confirmed">
                  <CheckCircle2 size={24} />
                  <h3>Vous avez déjà postulé</h3>
                  <StatusBadge status={application.status} />
                  <Link href="/candidat/candidatures" className="text-link">
                    Suivre ma candidature <ArrowRight size={14} />
                  </Link>
                </div>
              ) : (
                <Button
                  className="w-full"
                  disabled={job.status !== "Publiée"}
                  onClick={() => setApplying(true)}
                >
                  <Send size={16} />
                  Postuler à cette offre
                </Button>
              )
            ) : (
              <ActionLink href={`/conseiller/rapprochements?offre=${id}`}>
                Proposer un talent <ArrowRight size={16} />
              </ActionLink>
            )}
          </Card>
          {role === "candidat" && (
            <Card title="Votre correspondance">
              <div className="candidate-job-score">
                <Score value={candidateMatch.score} />
                <p>
                  Calculée à partir des compétences, de l’expérience et de la
                  localisation.
                </p>
              </div>
              <div className="skill-list mt-4">
                {candidateMatch.matched.map((s) => (
                  <Badge key={s} tone="green">
                    {s}
                  </Badge>
                ))}
              </div>
              {candidateMatch.missing.length > 0 && (
                <p className="muted small mt-3">
                  À compléter : {candidateMatch.missing.join(", ")}
                </p>
              )}
              <DemoNote />
            </Card>
          )}
        </aside>
      </div>
      {editing && <JobEditor job={job} onClose={() => setEditing(false)} />}
      {applying && (
        <Modal
          title={`Postuler · ${job.title}`}
          onClose={() => setApplying(false)}
        >
          <form onSubmit={apply} className="stack">
            <div className="alert">
              Votre profil professionnel sera associé à cette candidature
              locale. Aucun message n’est envoyé à une entreprise.
            </div>
            <div>
              <h3>{profile.name}</h3>
              <p className="muted small">
                {profile.title} · {profile.city}
              </p>
            </div>
            <Field
              label="Quelques mots pour présenter votre candidature"
              hint="Facultatif · 1 500 caractères maximum"
            >
              <textarea
                name="note"
                rows={4}
                maxLength={1500}
                placeholder="Ce qui vous intéresse dans cette opportunité…"
              />
            </Field>
            {error && (
              <p role="alert" className="form-error">
                {error}
              </p>
            )}
            <div className="modal-actions">
              <Button
                type="button"
                variant="secondary"
                onClick={() => setApplying(false)}
              >
                Annuler
              </Button>
              <Button type="submit">
                <Send size={16} />
                Confirmer ma candidature
              </Button>
            </div>
          </form>
        </Modal>
      )}
    </>
  );
}
