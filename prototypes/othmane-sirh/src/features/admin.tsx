"use client";
import { useState, type FormEvent } from "react";
import {
  Check,
  Database,
  FileText,
  Play,
  Plus,
  Search,
  ShieldCheck,
  UsersRound,
} from "lucide-react";
import { useDemo, withActivity } from "@/components/demo-provider";
import {
  Avatar,
  Badge,
  Button,
  Card,
  DemoNote,
  Empty,
  Field,
  Modal,
  PageHeader,
  StatCard,
  StatusBadge,
} from "@/components/ui";
import {
  roles,
  type Collection,
  type Role,
  type Source,
  type User,
} from "@/lib/types";
import { formatDate, normalize, roleLabels, today, uid } from "@/lib/utils";
import { simulateCollection, simulateDelay } from "@/services/mock";
import { seedCandidates } from "@/lib/seed";
import { updateCandidateProfile } from "@/services/profiles";

export function UsersPage({ initialQuery = "" }: { initialQuery?: string }) {
  const { data, update, toast } = useDemo();
  const [query, setQuery] = useState(initialQuery);
  const [role, setRole] = useState("");
  const [editor, setEditor] = useState<User | "new" | null>(null);
  const [error, setError] = useState("");
  const users = data.users.filter(
    (u) =>
      normalize(`${u.name} ${u.email}`).includes(normalize(query)) &&
      (!role || u.role === role),
  );
  function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const name = String(form.get("name")).trim();
    const email = String(form.get("email")).trim().toLowerCase();
    const previous = editor !== "new" ? editor : null;
    if (!name) {
      setError("Le nom est obligatoire.");
      return;
    }
    if (
      data.users.some(
        (u) => u.email.toLowerCase() === email && u.id !== previous?.id,
      )
    ) {
      setError("Cette adresse e-mail existe déjà dans la démonstration.");
      return;
    }
    const user: User = {
      ...previous,
      id: previous?.id ?? uid(),
      name,
      email,
      role: String(form.get("role")) as Role,
      active: form.get("active") === "on",
    };
    update((s) => {
      const linked = s.candidates.find(
        (candidate) => candidate.id === user.candidateId,
      );
      const next = linked
        ? updateCandidateProfile(s, {
            ...linked,
            name,
            email,
            updatedAt: today(),
            ingestedAt: today(),
            processingStatus: "Normalisé" as const,
          })
        : s;
      return {
        ...next,
        users: previous
          ? next.users.map((u) => (u.id === user.id ? user : u))
          : [...next.users, user],
      };
    });
    setEditor(null);
    toast("Utilisateur enregistré dans la démonstration.");
  }
  return (
    <>
      <PageHeader
        title="Les personnes derrière la plateforme."
        description="Gérez les comptes fictifs, leurs rôles et leur statut de démonstration."
        action={
          <Button
            onClick={() => {
              setEditor("new");
              setError("");
            }}
          >
            <Plus size={17} />
            Ajouter un utilisateur
          </Button>
        }
      />
      <div className="stats-grid three">
        <StatCard
          label="Utilisateurs"
          value={data.users.length}
          detail="Dans le jeu de démonstration"
          icon={UsersRound}
        />
        <StatCard
          label="Comptes actifs"
          value={data.users.filter((u) => u.active).length}
          detail="Statut local indicatif"
          icon={Check}
          color="teal"
        />
        <StatCard
          label="Rôles disponibles"
          value={4}
          detail="Un espace adapté à chaque acteur"
          icon={ShieldCheck}
          color="violet"
        />
      </div>
      <Card>
        <div className="filter-toolbar">
          <div className="input-with-icon">
            <Search size={17} />
            <input
              aria-label="Rechercher un utilisateur"
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              placeholder="Nom ou adresse e-mail…"
            />
          </div>
          <select
            aria-label="Filtrer les utilisateurs par rôle"
            value={role}
            onChange={(e) => setRole(e.target.value)}
          >
            <option value="">Tous les rôles</option>
            {roles.map((r) => (
              <option value={r} key={r}>
                {roleLabels[r]}
              </option>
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
                <th>Utilisateur</th>
                <th>Adresse e-mail</th>
                <th>Rôle</th>
                <th>Statut</th>
                <th>Actions</th>
              </tr>
            </thead>
            <tbody>
              {users.map((u) => (
                <tr key={u.id}>
                  <td>
                    <div className="table-person">
                      <Avatar name={u.name} size="sm" />
                      <strong>{u.name}</strong>
                    </div>
                  </td>
                  <td className="muted">{u.email}</td>
                  <td>
                    <Badge tone="blue">{roleLabels[u.role]}</Badge>
                  </td>
                  <td>
                    <Badge tone={u.active ? "green" : "gray"}>
                      {u.active ? "Actif" : "Inactif"}
                    </Badge>
                  </td>
                  <td>
                    <button
                      className="text-link"
                      onClick={() => {
                        setEditor(u);
                        setError("");
                      }}
                    >
                      Modifier
                    </button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        {!users.length && (
          <Empty description="Aucun utilisateur ne correspond à ces critères." />
        )}
      </Card>
      <DemoNote>
        Les rôles et statuts illustrent l’administration. Ils ne constituent pas
        un contrôle d’accès sécurisé.
      </DemoNote>
      {editor && (
        <Modal
          title={
            editor === "new"
              ? "Ajouter un utilisateur"
              : "Modifier l’utilisateur"
          }
          onClose={() => setEditor(null)}
        >
          <form className="stack" onSubmit={save}>
            <Field label="Nom complet *">
              <input
                name="name"
                required
                maxLength={100}
                defaultValue={editor === "new" ? "" : editor.name}
              />
            </Field>
            <Field label="Adresse e-mail *">
              <input
                type="email"
                name="email"
                required
                maxLength={120}
                defaultValue={editor === "new" ? "" : editor.email}
              />
            </Field>
            <Field label="Rôle">
              <select
                name="role"
                defaultValue={editor === "new" ? "candidat" : editor.role}
              >
                {roles.map((r) => (
                  <option value={r} key={r}>
                    {roleLabels[r]}
                  </option>
                ))}
              </select>
            </Field>
            <label className="checkbox-field">
              <input
                type="checkbox"
                name="active"
                defaultChecked={editor === "new" || editor.active}
              />
              Compte actif (simulation)
            </label>
            {error && (
              <p className="form-error" role="alert">
                {error}
              </p>
            )}
            <div className="modal-actions">
              <Button
                type="button"
                variant="secondary"
                onClick={() => setEditor(null)}
              >
                Annuler
              </Button>
              <Button type="submit">Enregistrer l’utilisateur</Button>
            </div>
          </form>
        </Modal>
      )}
    </>
  );
}
const permissions = [
  { name: "Gérer son profil et son CV", allowed: ["candidat"] },
  {
    name: "Explorer les offres publiées",
    allowed: ["candidat", "recruteur", "conseiller"],
  },
  {
    name: "Rechercher et consulter les talents",
    allowed: ["recruteur", "conseiller"],
  },
  {
    name: "Créer des offres et suivre les candidatures",
    allowed: ["recruteur"],
  },
  { name: "Accompagner les rapprochements", allowed: ["conseiller"] },
  {
    name: "Gérer les utilisateurs et la collecte",
    allowed: ["administrateur"],
  },
];
export function RolesPage() {
  const { data, update, toast } = useDemo();
  return (
    <>
      <PageHeader
        title="Un rôle clair pour chaque acteur."
        description="Visualisez les responsabilités et attribuez les rôles de démonstration."
      />
      <div className="role-cards">
        {roles.map((r) => (
          <Card key={r}>
            <span className="icon-tile blue">
              <ShieldCheck size={22} />
            </span>
            <h2 className="mt-4">{roleLabels[r]}</h2>
            <p className="muted small mt-2">
              {data.users.filter((u) => u.role === r).length} utilisateur(s)
            </p>
          </Card>
        ))}
      </div>
      <Card
        title="Répartition des fonctionnalités"
        subtitle="Les quatre rôles sont prédéfinis pour le scénario multi-acteurs."
      >
        <div
          className="table-scroll"
          role="region"
          aria-label="Tableau avec défilement horizontal"
          tabIndex={0}
        >
          <table className="permission-table">
            <thead>
              <tr>
                <th>Fonctionnalité</th>
                {roles.map((r) => (
                  <th key={r}>{roleLabels[r]}</th>
                ))}
              </tr>
            </thead>
            <tbody>
              {permissions.map((p) => (
                <tr key={p.name}>
                  <td>{p.name}</td>
                  {roles.map((r) => (
                    <td key={r}>
                      {p.allowed.includes(r) ? (
                        <Check
                          size={18}
                          className="text-teal"
                          aria-label="Disponible"
                        />
                      ) : (
                        <span className="muted" aria-label="Non disponible">
                          —
                        </span>
                      )}
                    </td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </Card>
      <Card title="Attribution des rôles" className="mt-5">
        <div className="role-assignment">
          {data.users.map((u) => (
            <div key={u.id}>
              <Avatar name={u.name} size="sm" />
              <div>
                <strong>{u.name}</strong>
                <p>{u.email}</p>
              </div>
              <select
                aria-label={`Rôle de ${u.name}`}
                value={u.role}
                onChange={(e) => {
                  const next = e.target.value as Role;
                  update((s) => ({
                    ...s,
                    users: s.users.map((user) =>
                      user.id === u.id ? { ...user, role: next } : user,
                    ),
                  }));
                  toast("Rôle de démonstration mis à jour.");
                }}
              >
                {roles.map((r) => (
                  <option key={r} value={r}>
                    {roleLabels[r]}
                  </option>
                ))}
              </select>
            </div>
          ))}
        </div>
      </Card>
      <DemoNote>
        La navigation illustre ces responsabilités. L’autorisation réelle sera
        implémentée par Spring Security côté serveur.
      </DemoNote>
    </>
  );
}
export function SourcesPage() {
  const { data, update, toast } = useDemo();
  const [editor, setEditor] = useState<Source | "new" | null>(null);
  const [error, setError] = useState("");
  const [running, setRunning] = useState("");
  function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const name = String(form.get("name")).trim();
    const url = String(form.get("url")).trim();
    try {
      const parsed = new URL(url);
      if (
        !/^https?:$/.test(parsed.protocol) ||
        parsed.username ||
        parsed.password
      )
        throw new Error();
    } catch {
      setError("Renseignez une URL HTTP ou HTTPS valide, sans identifiants.");
      return;
    }
    if (!name) {
      setError("Le nom de la source est obligatoire.");
      return;
    }
    const previous = editor !== "new" ? editor : null;
    const next: Source = {
      id: previous?.id ?? uid(),
      name,
      url,
      active: form.get("active") === "on",
      lastRun: previous?.lastRun ?? null,
    };
    update((s) => ({
      ...s,
      sources: previous
        ? s.sources.map((source) => (source.id === next.id ? next : source))
        : [...s.sources, next],
    }));
    setEditor(null);
    toast("Source de démonstration enregistrée.");
  }
  async function run(source: Source) {
    setRunning(source.id);
    await simulateDelay(900);
    update((s) => {
      const result = simulateCollection(source, s.candidates);
      return withActivity(
        {
          ...s,
          candidates: [...s.candidates, ...result.candidates],
          collections: [...result.records, ...s.collections],
          sources: s.sources.map((item) =>
            item.id === source.id ? { ...item, lastRun: today() } : item,
          ),
        },
        "Collecte simulée terminée",
        `${source.name} · ${result.records.length} traitements`,
        "collection",
      );
    });
    setRunning("");
    toast("Collecte simulée terminée. Consultez les résultats dans le suivi.");
  }
  return (
    <>
      <PageHeader
        title="Des sources pour enrichir votre vivier."
        description="Configurez les sources de démonstration et suivez leur dernière exécution."
        action={
          <Button
            onClick={() => {
              setEditor("new");
              setError("");
            }}
          >
            <Plus size={17} />
            Ajouter une source
          </Button>
        }
      />
      <div className="alert mb-5">
        <Database size={19} />
        <p>
          Simulation locale : aucune collecte réelle sur Internet n’est
          effectuée. Les profils proviennent d’un jeu de données fictif.
        </p>
      </div>
      <div className="source-cards">
        {data.sources.map((source) => (
          <Card key={source.id}>
            <div className="flex-between">
              <span className="icon-tile blue">
                <Database size={23} />
              </span>
              <Badge tone={source.active ? "green" : "gray"}>
                {source.active ? "Active" : "En pause"}
              </Badge>
            </div>
            <h2 className="mt-5">{source.name}</h2>
            <p className="muted small mt-2 break-all">{source.url}</p>
            <dl className="source-facts">
              <div>
                <dt>Dernière exécution</dt>
                <dd>
                  {source.lastRun
                    ? formatDate(source.lastRun, true)
                    : "Jamais exécutée"}
                </dd>
              </div>
              <div>
                <dt>Traitements enregistrés</dt>
                <dd>
                  {
                    data.collections.filter((c) => c.sourceId === source.id)
                      .length
                  }
                </dd>
              </div>
              <div>
                <dt>Mode</dt>
                <dd>Simulation locale</dd>
              </div>
            </dl>
            <div className="flex-between">
              <Button
                variant="secondary"
                onClick={() => {
                  setEditor(source);
                  setError("");
                }}
              >
                Configurer
              </Button>
              <Button
                busy={running === source.id}
                disabled={!source.active || !!running}
                onClick={() => void run(source)}
              >
                {running !== source.id && <Play size={15} />}Simuler une
                collecte
              </Button>
            </div>
          </Card>
        ))}
      </div>
      {!data.sources.length && (
        <Card>
          <Empty description="Ajoutez une source pour lancer votre première collecte simulée." />
        </Card>
      )}
      {editor && (
        <Modal
          title={
            editor === "new" ? "Ajouter une source" : "Configurer la source"
          }
          onClose={() => setEditor(null)}
        >
          <form className="stack" onSubmit={save}>
            <Field label="Nom de la source *">
              <input
                name="name"
                required
                maxLength={100}
                defaultValue={editor === "new" ? "" : editor.name}
              />
            </Field>
            <Field
              label="URL de référence *"
              hint="Adresse indicative : aucune requête réseau ne sera envoyée."
            >
              <input
                name="url"
                type="url"
                required
                maxLength={500}
                placeholder="https://annuaire.example.com"
                defaultValue={editor === "new" ? "" : editor.url}
              />
            </Field>
            <label className="checkbox-field">
              <input
                name="active"
                type="checkbox"
                defaultChecked={editor === "new" || editor.active}
              />
              Activer cette source
            </label>
            {error && (
              <p className="form-error" role="alert">
                {error}
              </p>
            )}
            <div className="modal-actions">
              <Button
                variant="secondary"
                type="button"
                onClick={() => setEditor(null)}
              >
                Annuler
              </Button>
              <Button type="submit">Enregistrer la source</Button>
            </div>
          </form>
        </Modal>
      )}
    </>
  );
}
export function CollectionsPage() {
  const { data, update, toast } = useDemo();
  const [status, setStatus] = useState("");
  const [source, setSource] = useState("");
  const [detail, setDetail] = useState<Collection | null>(null);
  const records = data.collections.filter(
    (c) =>
      (!status || c.status === status) && (!source || c.sourceId === source),
  );
  function process(record: Collection) {
    if (record.status === "Erreur") {
      update((s) => ({
        ...s,
        collections: s.collections.map((c) =>
          c.id === record.id
            ? {
                ...c,
                status: "Brut",
                detail:
                  "Nouvelle tentative simulée : données fictives disponibles pour normalisation.",
              }
            : c,
        ),
      }));
      toast(
        "Nouvelle tentative simulée : le profil est prêt à être normalisé.",
      );
      return;
    }
    const id = uid();
    const origin = data.sources.find((s) => s.id === record.sourceId);
    const candidate = {
      ...structuredClone(seedCandidates[10]),
      id,
      name: record.name,
      email: `${record.id}@example.com`,
      source: "Collecte démo" as const,
      sourceUrl: origin?.url,
      updatedAt: today(),
      ingestedAt: today(),
      processingStatus: "Normalisé" as const,
    };
    update((s) => {
      if (s.collections.find((c) => c.id === record.id)?.status !== "Brut")
        return s;
      return withActivity(
        {
          ...s,
          candidates: [...s.candidates, candidate],
          collections: s.collections.map((c) =>
            c.id === record.id
              ? {
                  ...c,
                  status: "Normalisé",
                  candidateId: id,
                  detail:
                    "Normalisation simulée : profil fictif ajouté à la base de talents.",
                }
              : c,
          ),
        },
        "Profil normalisé",
        record.name,
        "collection",
      );
    });
    toast("Profil fictif normalisé et ajouté à la base de talents.");
  }
  return (
    <>
      <PageHeader
        title="De la collecte à un profil exploitable."
        description="Contrôlez la provenance, les traitements et les éléments à vérifier."
      />
      <div className="alert mb-5">
        <Database size={19} />
        <p>
          Simulation locale : aucune collecte réelle sur Internet n’est
          effectuée.
        </p>
      </div>
      <div className="stats-grid">
        {(["Brut", "Normalisé", "Erreur", "Doublon potentiel"] as const).map(
          (s, i) => (
            <StatCard
              key={s}
              label={s}
              value={data.collections.filter((c) => c.status === s).length}
              detail="Traitements de démonstration"
              icon={i === 1 ? Check : i === 3 ? UsersRound : FileText}
              color={["blue", "teal", "amber", "violet"][i]}
            />
          ),
        )}
      </div>
      <Card>
        <div className="filter-toolbar">
          <h2>Journal des traitements</h2>
          <select
            aria-label="Source des collectes"
            value={source}
            onChange={(e) => setSource(e.target.value)}
          >
            <option value="">Toutes les sources</option>
            {data.sources.map((s) => (
              <option key={s.id} value={s.id}>
                {s.name}
              </option>
            ))}
          </select>
          <select
            aria-label="Statut de traitement"
            value={status}
            onChange={(e) => setStatus(e.target.value)}
          >
            <option value="">Tous les statuts</option>
            {["Brut", "Normalisé", "Erreur", "Doublon potentiel"].map((s) => (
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
                <th>Profil / enregistrement</th>
                <th>Source</th>
                <th>Date</th>
                <th>Traitement</th>
                <th>Actions</th>
              </tr>
            </thead>
            <tbody>
              {records.map((c) => (
                <tr key={c.id}>
                  <td>
                    <strong>{c.name}</strong>
                  </td>
                  <td className="muted">
                    {data.sources.find((s) => s.id === c.sourceId)?.name ??
                      "Source inconnue"}
                  </td>
                  <td className="nowrap muted">{formatDate(c.date)}</td>
                  <td>
                    <StatusBadge status={c.status} />
                  </td>
                  <td>
                    <div className="row-actions">
                      <button
                        className="text-link"
                        onClick={() => setDetail(c)}
                      >
                        Détails
                      </button>
                      {["Brut", "Erreur"].includes(c.status) && (
                        <button
                          className="text-link"
                          onClick={() => process(c)}
                        >
                          {c.status === "Erreur" ? "Réessayer" : "Normaliser"}
                        </button>
                      )}
                    </div>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        {!records.length && (
          <Empty description="Aucun traitement ne correspond à vos filtres." />
        )}
      </Card>
      <DemoNote>
        Normalisation, erreurs et détection des doublons sont simulées. Aucun
        scraping réel n’est exécuté.
      </DemoNote>
      {detail && (
        <Modal title="Détail du traitement" onClose={() => setDetail(null)}>
          <div className="stack">
            <h3>{detail.name}</h3>
            <StatusBadge status={detail.status} />
            <p>{detail.detail}</p>
            <div className="about-box">
              <h3>Traçabilité</h3>
              <p>
                Source :{" "}
                {data.sources.find((s) => s.id === detail.sourceId)?.name}
              </p>
              <p className="break-all">
                {data.sources.find((s) => s.id === detail.sourceId)?.url}
              </p>
              <p>Collecté le {formatDate(detail.date, true)}</p>
              {detail.candidateId && (
                <p>
                  Profil associé :{" "}
                  {data.candidates.find((c) => c.id === detail.candidateId)
                    ?.name ?? detail.candidateId}
                </p>
              )}
            </div>
          </div>
        </Modal>
      )}
    </>
  );
}
