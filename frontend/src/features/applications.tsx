"use client";
import Link from "next/link";
import { useState, type FormEvent } from "react";
import {
  ArrowRight,
  Check,
  ClipboardList,
  Handshake,
  Plus,
  Search,
} from "lucide-react";
import { useDemo, withActivity } from "@/components/demo-provider";
import {
  ActionLink,
  Avatar,
  Badge,
  Button,
  Card,
  Empty,
  Field,
  Modal,
  PageHeader,
  Score,
  StatCard,
  StatusBadge,
} from "@/components/ui";
import {
  applicationStatuses,
  type Application,
  type ApplicationStatus,
  type Introduction,
  type Role,
} from "@/lib/types";
import { formatDateTime, formatDate, normalize, today, uid } from "@/lib/utils";
import { jobCriteria, scoreCandidate } from "@/services/matching";

export function ApplicationsPage({
  role,
  jobId = "",
}: {
  role: Role;
  jobId?: string;
}) {
  const { data, update, toast } = useDemo();
  const [query, setQuery] = useState("");
  const [status, setStatus] = useState("");
  const [job, setJob] = useState(jobId);
  const [detail, setDetail] = useState<Application | null>(null);
  const [withdraw, setWithdraw] = useState<Application | null>(null);
  const isCandidate = role === "candidat";
  const source = data.applications.filter(
    (a) => !isCandidate || a.candidateId === "talent-1",
  );
  const applications = source.filter((a) => {
    const c = data.candidates.find((c) => c.id === a.candidateId);
    const j = data.jobs.find((j) => j.id === a.jobId);
    return (
      (!status || a.status === status) &&
      (!job || a.jobId === job) &&
      normalize(`${c?.name} ${j?.title} ${j?.company}`).includes(
        normalize(query),
      )
    );
  });
  function changeStatus(id: string, next: ApplicationStatus) {
    update((s) =>
      withActivity(
        {
          ...s,
          applications: s.applications.map((a) =>
            a.id === id ? { ...a, status: next } : a,
          ),
        },
        "Candidature mise à jour",
        `Nouveau statut : ${next}`,
        "application",
      ),
    );
    toast("Le statut de la candidature a été mis à jour.");
  }
  return (
    <>
      <PageHeader
        title={
          isCandidate
            ? "Chaque candidature, une nouvelle possibilité."
            : "Faites avancer vos candidatures."
        }
        description={
          isCandidate
            ? "Retrouvez vos démarches et suivez les retours des recruteurs."
            : "Consultez les profils reçus et mettez à jour leur progression."
        }
        action={
          isCandidate && (
            <ActionLink href="/candidat/offres">
              Explorer les offres <ArrowRight size={16} />
            </ActionLink>
          )
        }
      />
      <div className="stats-grid three">
        <StatCard
          label="Candidatures actives"
          value={
            source.filter(
              (a) => !["Retirée", "Non retenue", "Retenue"].includes(a.status),
            ).length
          }
          detail="En cours de traitement"
          icon={ClipboardList}
        />
        <StatCard
          label="En entretien"
          value={source.filter((a) => a.status === "Entretien").length}
          detail="Des rencontres à préparer"
          icon={Handshake}
          color="violet"
        />
        <StatCard
          label="Candidatures retenues"
          value={source.filter((a) => a.status === "Retenue").length}
          detail="Une étape franchie"
          icon={Check}
          color="teal"
        />
      </div>
      <Card>
        <div className="filter-toolbar">
          <div className="input-with-icon">
            <Search size={17} />
            <input
              aria-label="Rechercher une candidature"
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              placeholder={
                isCandidate ? "Poste ou entreprise…" : "Candidat ou poste…"
              }
            />
          </div>
          <select
            aria-label="Filtrer par offre"
            value={job}
            onChange={(e) => setJob(e.target.value)}
          >
            <option value="">Toutes les offres</option>
            {data.jobs.map((j) => (
              <option value={j.id} key={j.id}>
                {j.title}
              </option>
            ))}
          </select>
          <select
            aria-label="Filtrer les candidatures par statut"
            value={status}
            onChange={(e) => setStatus(e.target.value)}
          >
            <option value="">Tous les statuts</option>
            {applicationStatuses.map((s) => (
              <option key={s}>{s}</option>
            ))}
          </select>
        </div>
        <div
          className="table-scroll"
          role="region"
          aria-label="Tableau avec défilement horizontal"
          tabIndex={0}
        >
          <table>
            <thead>
              <tr>
                <th>{isCandidate ? "Opportunité" : "Candidat"}</th>
                {!isCandidate && <th>Offre</th>}
                <th>Date</th>
                <th>Matching</th>
                <th>Statut</th>
                <th>Actions</th>
              </tr>
            </thead>
            <tbody>
              {applications.map((a) => {
                const candidate = data.candidates.find(
                  (c) => c.id === a.candidateId,
                );
                const offer = data.jobs.find((j) => j.id === a.jobId);
                if (!candidate || !offer) return null;
                return (
                  <tr key={a.id}>
                    <td>
                      {isCandidate ? (
                        <div className="table-person">
                          <span className="company-logo small-logo">
                            {offer.company[0]}
                          </span>
                          <div>
                            <Link href={`/candidat/offres/${offer.id}`}>
                              {offer.title}
                            </Link>
                            <small>{offer.company}</small>
                          </div>
                        </div>
                      ) : (
                        <div className="table-person">
                          <Avatar
                            name={candidate.name}
                            color={candidate.color}
                            size="sm"
                          />
                          <div>
                            <Link
                              href={`/recruteur/talents/${candidate.id}?offre=${offer.id}`}
                            >
                              {candidate.name}
                            </Link>
                            <small>{candidate.title}</small>
                          </div>
                        </div>
                      )}
                    </td>
                    {!isCandidate && (
                      <td>
                        <Link href={`/recruteur/offres/${offer.id}`}>
                          {offer.title}
                        </Link>
                      </td>
                    )}
                    <td className="nowrap muted">{formatDate(a.date)}</td>
                    <td>
                      <Score
                        value={
                          scoreCandidate(candidate, jobCriteria(offer)).score
                        }
                        small
                      />
                    </td>
                    <td>
                      {isCandidate || a.status === "Retirée" ? (
                        <StatusBadge status={a.status} />
                      ) : (
                        <select
                          className="table-select"
                          aria-label={`Statut de la candidature de ${candidate.name}`}
                          value={a.status}
                          onChange={(e) =>
                            changeStatus(
                              a.id,
                              e.target.value as ApplicationStatus,
                            )
                          }
                        >
                          {applicationStatuses
                            .filter((s) => s !== "Retirée")
                            .map((s) => (
                              <option key={s}>{s}</option>
                            ))}
                        </select>
                      )}
                    </td>
                    <td>
                      <div className="row-actions">
                        <button
                          className="text-link"
                          onClick={() => setDetail(a)}
                        >
                          Détails
                        </button>
                        {isCandidate &&
                          !["Retirée", "Retenue", "Non retenue"].includes(
                            a.status,
                          ) && (
                            <button
                              className="text-link text-danger"
                              onClick={() => setWithdraw(a)}
                            >
                              Retirer
                            </button>
                          )}
                      </div>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
        {!applications.length && (
          <Empty
            title="Aucune candidature ici pour le moment"
            description="Les candidatures correspondant à vos filtres apparaîtront dans ce tableau."
          />
        )}
      </Card>
      {detail && (
        <Modal title="Détail de la candidature" onClose={() => setDetail(null)}>
          <div className="stack">
            <h3>
              {data.candidates.find((c) => c.id === detail.candidateId)?.name}
            </h3>
            <p>{data.jobs.find((j) => j.id === detail.jobId)?.title}</p>
            <StatusBadge
              status={
                data.applications.find((a) => a.id === detail.id)?.status ??
                detail.status
              }
            />
            <p className="muted small">
              Déposée le {formatDate(detail.date, true)}
            </p>
            <div className="about-box">
              <h3>Message du candidat</h3>
              <p className="whitespace-pre-wrap">
                {detail.note || "Aucun message ajouté."}
              </p>
            </div>
            <p className="muted small">
              Le statut est modifié dans l’espace recruteur et partagé avec
              l’espace candidat de cette démonstration.
            </p>
          </div>
        </Modal>
      )}
      {withdraw && (
        <Modal
          title="Retirer cette candidature ?"
          onClose={() => setWithdraw(null)}
        >
          <div className="stack">
            <p>
              Elle restera dans votre historique avec le statut « Retirée ».
              Vous pourrez postuler à nouveau si l’offre est toujours ouverte.
            </p>
            <div className="modal-actions">
              <Button variant="secondary" onClick={() => setWithdraw(null)}>
                Conserver ma candidature
              </Button>
              <Button
                variant="danger"
                onClick={() => {
                  changeStatus(withdraw.id, "Retirée");
                  setWithdraw(null);
                }}
              >
                Retirer ma candidature
              </Button>
            </div>
          </div>
        </Modal>
      )}
    </>
  );
}
export function IntroductionsPage({
  candidateId = "",
  jobId = "",
}: {
  candidateId?: string;
  jobId?: string;
}) {
  const { data, update, toast } = useDemo();
  const [open, setOpen] = useState(!!candidateId || !!jobId);
  const [editing, setEditing] = useState<Introduction | null>(null);
  const [status, setStatus] = useState("");
  const [error, setError] = useState("");
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const values = new FormData(event.currentTarget);
    const candidate = String(values.get("candidate"));
    const job = String(values.get("job"));
    const note = String(values.get("note")).trim();
    if (
      data.introductions.some(
        (i) =>
          i.candidateId === candidate &&
          i.jobId === job &&
          i.id !== editing?.id,
      )
    ) {
      setError(
        "Ce rapprochement existe déjà. Mettez à jour son suivi dans la liste.",
      );
      return;
    }
    const item: Introduction = {
      id: editing?.id ?? uid(),
      candidateId: candidate,
      jobId: job,
      note,
      status: editing?.status ?? "Proposé",
      date: editing?.date ?? today(),
      history: editing?.history ?? [
        {
          status: editing?.status ?? "Proposé",
          date: editing?.date ?? today(),
        },
      ],
    };
    update((s) => ({
      ...s,
      introductions: editing
        ? s.introductions.map((i) => (i.id === editing.id ? item : i))
        : [item, ...s.introductions],
    }));
    setOpen(false);
    setEditing(null);
    setError("");
    toast("Le rapprochement a été enregistré.");
  }
  const items = data.introductions.filter(
    (i) => !status || i.status === status,
  );
  return (
    <>
      <PageHeader
        eyebrow="CRÉER DES RENCONTRES QUI COMPTENT"
        title="Le suivi des rapprochements"
        description="Associez un talent à une opportunité et accompagnez son parcours."
        action={
          <Button
            onClick={() => {
              setEditing(null);
              setError("");
              setOpen(true);
            }}
          >
            <Plus size={17} />
            Proposer un rapprochement
          </Button>
        }
      />
      <Card>
        <div className="filter-toolbar">
          <h2>
            {items.length} rapprochement{items.length !== 1 ? "s" : ""}
          </h2>
          <select
            aria-label="Statut des rapprochements"
            value={status}
            onChange={(e) => setStatus(e.target.value)}
          >
            <option value="">Tous les statuts</option>
            {["Proposé", "En cours", "Finalisé"].map((s) => (
              <option key={s}>{s}</option>
            ))}
          </select>
        </div>
        <div className="introduction-list">
          {items.map((i) => {
            const candidate = data.candidates.find(
              (c) => c.id === i.candidateId,
            );
            const job = data.jobs.find((j) => j.id === i.jobId);
            if (!candidate || !job) return null;
            return (
              <article key={i.id}>
                <div className="introduction-pair">
                  <div className="table-person">
                    <Avatar name={candidate.name} color={candidate.color} />
                    <div>
                      <Link
                        href={`/conseiller/talents/${candidate.id}?offre=${job.id}`}
                      >
                        {candidate.name}
                      </Link>
                      <small>{candidate.title}</small>
                    </div>
                  </div>
                  <span className="pair-arrow">
                    <ArrowRight size={20} />
                  </span>
                  <div>
                    <Link href={`/conseiller/offres/${job.id}`}>
                      {job.title}
                    </Link>
                    <p className="muted small">
                      {job.company} · {job.city}
                    </p>
                  </div>
                  <Score
                    value={scoreCandidate(candidate, jobCriteria(job)).score}
                    small
                  />
                </div>
                <div className="introduction-note">
                  <p>{i.note || "Aucune note de suivi."}</p>
                  <span>{formatDate(i.date)}</span>
                </div>
                <details className="status-history">
                  <summary>Historique local des statuts</summary>
                  <ol>
                    {(i.history ?? [{ status: i.status, date: i.date }]).map(
                      (entry, index) => (
                        <li key={`${entry.date}-${index}`}>
                          <strong>{entry.status}</strong> ·{" "}
                          <time dateTime={entry.date}>
                            {formatDateTime(entry.date)}
                          </time>
                          {!i.history &&
                            " · état connu du rapprochement initial"}
                        </li>
                      ),
                    )}
                  </ol>
                </details>
                <div className="flex-between">
                  <Badge>Matching simulé</Badge>
                  <div className="row-actions">
                    <select
                      aria-label={`Suivi du rapprochement de ${candidate.name}`}
                      value={i.status}
                      onChange={(e) => {
                        const next = e.target.value as Introduction["status"];
                        update((s) => ({
                          ...s,
                          introductions: s.introductions.map((item) =>
                            item.id === i.id
                              ? {
                                  ...item,
                                  status: next,
                                  history: [
                                    ...(item.history ?? [
                                      { status: item.status, date: item.date },
                                    ]),
                                    { status: next, date: today() },
                                  ],
                                }
                              : item,
                          ),
                        }));
                        toast("Suivi mis à jour.");
                      }}
                    >
                      {["Proposé", "En cours", "Finalisé"].map((s) => (
                        <option key={s}>{s}</option>
                      ))}
                    </select>
                    <button
                      className="text-link"
                      onClick={() => {
                        setEditing(i);
                        setError("");
                        setOpen(true);
                      }}
                    >
                      Modifier la note
                    </button>
                  </div>
                </div>
              </article>
            );
          })}
        </div>
        {!items.length && (
          <Empty
            icon={Handshake}
            title="Le prochain rapprochement commence avec vous"
            description="Sélectionnez un profil et une offre pour commencer un accompagnement."
          />
        )}
      </Card>
      {open && (
        <Modal
          title={
            editing ? "Modifier le rapprochement" : "Proposer un rapprochement"
          }
          onClose={() => {
            setOpen(false);
            setEditing(null);
          }}
        >
          <form onSubmit={submit} className="stack">
            <Field label="Candidat *">
              <select
                name="candidate"
                required
                defaultValue={editing?.candidateId ?? candidateId}
              >
                <option value="" disabled>
                  Sélectionner un talent
                </option>
                {data.candidates.map((c) => (
                  <option key={c.id} value={c.id}>
                    {c.name} · {c.title}
                  </option>
                ))}
              </select>
            </Field>
            <Field label="Offre d’emploi *">
              <select
                name="job"
                required
                defaultValue={editing?.jobId ?? jobId}
              >
                <option value="" disabled>
                  Sélectionner une offre
                </option>
                {data.jobs
                  .filter(
                    (j) => j.status === "Publiée" || j.id === editing?.jobId,
                  )
                  .map((j) => (
                    <option key={j.id} value={j.id}>
                      {j.title} · {j.city}
                    </option>
                  ))}
              </select>
            </Field>
            <Field label="Note de suivi">
              <textarea
                name="note"
                rows={4}
                maxLength={1500}
                defaultValue={editing?.note}
                placeholder="Pourquoi cette opportunité correspond-elle au profil ?"
              />
            </Field>
            {error && (
              <p className="form-error" role="alert">
                {error}
              </p>
            )}
            <div className="modal-actions">
              <Button
                variant="secondary"
                type="button"
                onClick={() => setOpen(false)}
              >
                Annuler
              </Button>
              <Button type="submit">Enregistrer le rapprochement</Button>
            </div>
          </form>
        </Modal>
      )}
    </>
  );
}
