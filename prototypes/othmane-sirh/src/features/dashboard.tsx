"use client";
import { inPeriod } from "@/services/statistics";
import { mainCandidate } from "@/services/profiles";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useState } from "react";
import {
  ArrowRight,
  Bookmark,
  BriefcaseBusiness,
  CalendarDays,
  CheckCircle2,
  ClipboardList,
  Database,
  FileText,
  Handshake,
  Search,
  ShieldCheck,
  Sparkles,
  UsersRound,
} from "lucide-react";
import {
  Bar,
  BarChart,
  CartesianGrid,
  Cell,
  Pie,
  PieChart,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from "recharts";
import { useDemo } from "@/components/demo-provider";
import {
  ActionLink,
  Avatar,
  Badge,
  Card,
  DemoNote,
  Empty,
  PageHeader,
  StatCard,
  StatusBadge,
} from "@/components/ui";
import type { Candidate, Role } from "@/lib/types";
import { demoNames, formatDate, formatDateTime, normalize } from "@/lib/utils";
import {
  defaultQuery,
  jobCriteria,
  parseQuery,
  scoreCandidate,
  searchCandidates,
} from "@/services/matching";
import { SearchComposer } from "./search";
import { TalentRow } from "./talents";

const colors = [
  "#3978f6",
  "#19b5a4",
  "#9a87ef",
  "#f5b65a",
  "#a1b5cd",
  "#426b9a",
];
function skillDistribution(candidates: Candidate[]) {
  const result = [
    { name: "Développement", value: 0 },
    { name: "Data & IA", value: 0 },
    { name: "DevOps & Cloud", value: 0 },
    { name: "Design & UX", value: 0 },
    { name: "Gestion de projet", value: 0 },
    { name: "Cybersécurité", value: 0 },
  ];
  candidates.forEach((c) => {
    const title = normalize(c.title);
    const index = title.includes("cyber")
      ? 5
      : title.includes("devops")
        ? 2
        : title.includes("data") || title.includes("ingenieure ia")
          ? 1
          : title.includes("design")
            ? 3
            : title.includes("projet")
              ? 4
              : 0;
    result[index].value++;
  });
  return result;
}
export function DistributionChart({ candidates }: { candidates: Candidate[] }) {
  const distribution = skillDistribution(candidates);
  return (
    <div className="distribution">
      <div
        className="donut-chart"
        role="img"
        aria-label={`Répartition de ${candidates.length} profils par spécialité`}
      >
        <ResponsiveContainer width="100%" height={175} minWidth={0}>
          <PieChart>
            <Pie
              data={distribution}
              dataKey="value"
              nameKey="name"
              innerRadius={59}
              outerRadius={77}
              strokeWidth={3}
              paddingAngle={2}
            >
              {distribution.map((d, i) => (
                <Cell key={d.name} fill={colors[i]} />
              ))}
            </Pie>
            <Tooltip
              formatter={(value) => [`${value} profil(s)`, "Effectif"]}
            />
          </PieChart>
        </ResponsiveContainer>
        <div className="donut-center">
          <strong>{candidates.length}</strong>
          <span>talents</span>
        </div>
      </div>
      <div className="chart-legend">
        {distribution.map((d, i) => (
          <div key={d.name}>
            <span style={{ background: colors[i] }} />
            <span>{d.name}</span>
            <strong>
              {candidates.length
                ? Math.round((d.value / candidates.length) * 100)
                : 0}
              %
            </strong>
          </div>
        ))}
      </div>
    </div>
  );
}
function ActivityFeed() {
  const { data } = useDemo();
  const icons = {
    profile: UsersRound,
    job: BriefcaseBusiness,
    search: Bookmark,
    application: ClipboardList,
    collection: Database,
  };
  return (
    <div className="activity-feed">
      {data.activities.slice(0, 4).map((a) => {
        const Icon = icons[a.kind];
        return (
          <div key={a.id}>
            <span
              className={`activity-icon ${a.kind === "profile" ? "teal" : a.kind === "job" ? "amber" : "blue"}`}
            >
              <Icon size={16} />
            </span>
            <div>
              <strong>{a.title}</strong>
              <p>{a.detail}</p>
              <time>{formatDate(a.date)}</time>
            </div>
          </div>
        );
      })}
    </div>
  );
}
export function Dashboard({ role }: { role: Role }) {
  const { data, asOf } = useDemo();
  const router = useRouter();
  const [query, setQuery] = useState("");
  const [period, setPeriod] = useState(30);
  if (role === "candidat") return <CandidateDashboard />;
  const name = (
    data.session?.role === role ? data.session.name : demoNames[role]
  ).split(" ")[0];
  const fresh = data.candidates.filter((c) =>
    inPeriod(c.updatedAt, period, asOf),
  );
  const top = searchCandidates(data.candidates, parseQuery(defaultQuery)).slice(
    0,
    3,
  );
  const activeJobs = data.jobs.filter((j) => j.status === "Publiée");
  return (
    <>
      <PageHeader
        eyebrow="CHAQUE TALENT OUVRE UNE POSSIBILITÉ"
        title={`Bonjour ${name} 👋`}
        description={
          role === "administrateur"
            ? "Gardez une vue claire sur les données et l’activité de votre plateforme."
            : role === "conseiller"
              ? "Accompagnez les talents vers les opportunités qui leur correspondent."
              : "Une vue d’ensemble pour faire avancer vos recrutements."
        }
        action={
          role === "administrateur" ? (
            <Badge>État global actuel</Badge>
          ) : (
            <div className="period-picker">
              <CalendarDays size={16} />
              <select
                aria-label="Période des indicateurs"
                value={period}
                onChange={(e) => setPeriod(Number(e.target.value))}
              >
                <option value={7}>7 derniers jours</option>
                <option value={30}>30 derniers jours</option>
                <option value={90}>90 derniers jours</option>
              </select>
            </div>
          )
        }
      />
      <p className="muted small mb-4">
        État local au {formatDateTime(new Date(asOf).toISOString())}.
        {role !== "administrateur" &&
          " La période s’applique aux profils récemment mis à jour et aux candidatures reçues ; les autres indicateurs décrivent l’état global actuel."}
      </p>
      <div className="stats-grid">
        <StatCard
          label="Talents dans la base"
          value={data.candidates.length}
          detail="Tous vos profils centralisés"
          icon={UsersRound}
        />
        <StatCard
          label={
            role === "administrateur"
              ? "Utilisateurs actifs"
              : "Profils récemment mis à jour"
          }
          value={
            role === "administrateur"
              ? data.users.filter((u) => u.active).length
              : fresh.length
          }
          detail={
            role === "administrateur"
              ? "Comptes de démonstration"
              : `Sur les ${period} derniers jours`
          }
          icon={role === "administrateur" ? ShieldCheck : FileText}
          color="teal"
        />
        <StatCard
          label={
            role === "administrateur" ? "Sources actives" : "Offres ouvertes"
          }
          value={
            role === "administrateur"
              ? data.sources.filter((s) => s.active).length
              : activeJobs.length
          }
          detail={
            role === "administrateur"
              ? "Collecte simulée"
              : "Des opportunités à pourvoir"
          }
          icon={role === "administrateur" ? Database : BriefcaseBusiness}
          color="violet"
        />
        <StatCard
          label={
            role === "conseiller"
              ? "Rapprochements en cours"
              : role === "administrateur"
                ? "Traitements à vérifier"
                : "Candidatures reçues"
          }
          value={
            role === "conseiller"
              ? data.introductions.filter((i) => i.status !== "Finalisé").length
              : role === "administrateur"
                ? data.collections.filter((c) => c.status !== "Normalisé")
                    .length
                : data.applications.filter((a) =>
                    inPeriod(a.date, period, asOf),
                  ).length
          }
          detail={
            role === "conseiller"
              ? "Un suivi personnalisé"
              : role === "administrateur"
                ? "Erreurs, doublons ou profils bruts"
                : `Sur les ${period} derniers jours`
          }
          icon={role === "conseiller" ? Handshake : ClipboardList}
          color="amber"
        />
      </div>
      {role !== "administrateur" ? (
        <SearchComposer
          dashboard
          value={query}
          onChange={setQuery}
          onSubmit={(e) => {
            e.preventDefault();
            router.push(`/${role}/recherche?q=${encodeURIComponent(query)}`);
          }}
        />
      ) : (
        <div className="admin-callout">
          <span className="ai-icon">
            <Database size={26} />
          </span>
          <div>
            <h2>Une base de talents commence par des données de qualité.</h2>
            <p>
              Consultez les provenances, les traitements et les doublons
              potentiels.
            </p>
          </div>
          <ActionLink href="/administrateur/collectes">
            Suivre les collectes <ArrowRight size={16} />
          </ActionLink>
        </div>
      )}
      <div className="dashboard-middle">
        <Card
          title={
            role === "administrateur"
              ? "Derniers profils intégrés"
              : "Des talents à découvrir"
          }
          subtitle={
            role === "administrateur"
              ? "Une base commune aux quatre espaces"
              : "Besoin exemple · React / TypeScript à Marrakech"
          }
          action={
            <Link
              className="text-link"
              href={
                role === "administrateur"
                  ? "/administrateur/collectes"
                  : `/${role}/talents`
              }
            >
              Voir tous <ArrowRight size={14} />
            </Link>
          }
          className="suggestions-card"
        >
          {role === "administrateur" ? (
            <div className="admin-profiles">
              {data.candidates.slice(0, 4).map((c) => (
                <div key={c.id}>
                  <Avatar name={c.name} color={c.color} size="sm" />
                  <div>
                    <strong>{c.name}</strong>
                    <p>{c.title}</p>
                  </div>
                  <Badge>{c.source}</Badge>
                </div>
              ))}
            </div>
          ) : (
            top.map((m) => (
              <TalentRow
                key={m.candidate.id}
                match={m}
                href={`/${role}/talents/${m.candidate.id}`}
              />
            ))
          )}
        </Card>
        <Card
          title="Les expertises de votre vivier"
          subtitle="Répartition par spécialité"
        >
          <DistributionChart candidates={data.candidates} />
        </Card>
        <Card
          title="L’activité en un regard"
          subtitle="Les derniers mouvements"
        >
          <ActivityFeed />
        </Card>
      </div>
      <div className="dashboard-bottom">
        <Card
          title={
            role === "administrateur"
              ? "État des traitements"
              : "Vos opportunités récentes"
          }
          action={
            <Link
              className="text-link"
              href={
                role === "administrateur"
                  ? "/administrateur/collectes"
                  : `/${role}/offres`
              }
            >
              Tout voir <ArrowRight size={14} />
            </Link>
          }
        >
          {role === "administrateur" ? (
            <div className="collection-summary">
              {["Brut", "Normalisé", "Erreur", "Doublon potentiel"].map(
                (status) => (
                  <div key={status}>
                    <StatusBadge status={status} />
                    <strong>
                      {
                        data.collections.filter((c) => c.status === status)
                          .length
                      }
                    </strong>
                  </div>
                ),
              )}
            </div>
          ) : (
            <div className="recent-jobs">
              {activeJobs.slice(0, 3).map((j) => (
                <Link key={j.id} href={`/${role}/offres/${j.id}`}>
                  <span className="job-icon">
                    <BriefcaseBusiness size={18} />
                  </span>
                  <div>
                    <h3>{j.title}</h3>
                    <p>
                      {j.company} <span>·</span> {j.city}
                    </p>
                  </div>
                  <Badge>{j.contract}</Badge>
                  <span className="small muted">
                    {
                      data.applications.filter(
                        (a) => a.jobId === j.id && a.status !== "Retirée",
                      ).length
                    }{" "}
                    candidatures
                  </span>
                  <ArrowRight size={16} />
                </Link>
              ))}
            </div>
          )}
        </Card>
        <Card
          title="D’où viennent vos talents ?"
          subtitle="Une base enrichie par plusieurs canaux"
        >
          <div className="source-bars">
            {["Collecte démo", "CV déposé", "Profil direct"].map(
              (source, i) => {
                const count = data.candidates.filter(
                  (c) => c.source === source,
                ).length;
                return (
                  <div key={source}>
                    <div>
                      <span>
                        <span
                          className="source-letter"
                          style={{ background: colors[i] }}
                        >
                          {["W", "CV", "P"][i]}
                        </span>
                        {source}
                      </span>
                      <strong>{count}</strong>
                    </div>
                    <div className="progress-track">
                      <span
                        style={{
                          width: `${(count / data.candidates.length) * 100}%`,
                          background: colors[i],
                        }}
                      />
                    </div>
                  </div>
                );
              },
            )}
          </div>
        </Card>
      </div>
      <DemoNote>
        Les indicateurs sont calculés à partir des données de votre
        démonstration locale.
      </DemoNote>
    </>
  );
}
function CandidateDashboard() {
  const { data } = useDemo();
  const profile = mainCandidate(data);
  const apps = data.applications.filter((a) => a.candidateId === profile.id);
  const jobs = data.jobs
    .filter((j) => j.status === "Publiée")
    .map((job) => ({ job, match: scoreCandidate(profile, jobCriteria(job)) }))
    .sort((a, b) => b.match.score - a.match.score);
  const completion =
    [
      !!profile.name,
      !!profile.title,
      !!profile.bio,
      !!profile.skills.length,
      !!profile.cvValidated,
    ].filter(Boolean).length * 20;
  return (
    <>
      <PageHeader
        eyebrow="VOTRE PROCHAIN CHAPITRE PROFESSIONNEL"
        title={`Bonjour ${profile.name.split(" ")[0]} 👋`}
        description="Faites grandir votre profil et trouvez une opportunité à votre mesure."
        action={
          <ActionLink href="/candidat/offres">
            <Search size={17} />
            Explorer les offres
          </ActionLink>
        }
      />
      <div className="stats-grid">
        <StatCard
          label="Profil complété"
          value={`${completion} %`}
          detail={
            completion === 100
              ? "Votre profil est prêt"
              : "Validez votre CV pour le compléter"
          }
          icon={UsersRound}
        />
        <StatCard
          label="Mes candidatures"
          value={apps.filter((a) => a.status !== "Retirée").length}
          detail="Suivez chaque opportunité"
          icon={ClipboardList}
          color="violet"
        />
        <StatCard
          label="Entretiens"
          value={apps.filter((a) => a.status === "Entretien").length}
          detail="Des échanges à préparer"
          icon={CalendarDays}
          color="teal"
        />
        <StatCard
          label="Offres à découvrir"
          value={jobs.length}
          detail="Opportunités actuellement publiées"
          icon={BriefcaseBusiness}
          color="amber"
        />
      </div>
      <div className="candidate-banner">
        <div className="candidate-banner-copy">
          <Badge tone="teal">DONNEZ VIE À VOTRE PARCOURS</Badge>
          <h2>
            {profile.cvValidated
              ? "Votre CV est prêt à faire la différence."
              : "Vos compétences méritent d’être vues."}
          </h2>
          <p>
            {profile.cvValidated
              ? `${profile.cvName} · Vos informations validées sont visibles dans la base de talents.`
              : "Déposez votre CV, vérifiez les informations proposées et présentez votre meilleur profil aux recruteurs."}
          </p>
          <ActionLink href="/candidat/cv">
            <FileText size={17} />
            {profile.cvValidated ? "Consulter mon CV" : "Déposer mon CV"}
            <ArrowRight size={16} />
          </ActionLink>
        </div>
        <div className="cv-illustration" aria-hidden="true">
          <div className="cv-sheet">
            <div className="cv-sheet-top">
              <Avatar name={profile.name} color="violet" />
              <span />
              <span />
            </div>
            <div className="cv-line" />
            <div className="cv-line" />
            <div className="cv-line short" />
            <div className="cv-chips">
              <i>React</i>
              <i>TypeScript</i>
            </div>
            <div className="cv-line" />
            <div className="cv-line short" />
          </div>
          <span className="cv-check">
            <CheckCircle2 size={23} />
            Prêt pour la suite
          </span>
          <span className="cv-spark">
            <Sparkles size={26} />
          </span>
        </div>
      </div>
      <div className="two-columns">
        <Card
          title="Des opportunités pour vous"
          subtitle="Correspondances simulées avec votre profil"
          action={
            <Link href="/candidat/offres" className="text-link">
              Voir toutes <ArrowRight size={14} />
            </Link>
          }
        >
          <div className="recommended-jobs">
            {jobs.slice(0, 3).map(({ job, match }) => (
              <Link key={job.id} href={`/candidat/offres/${job.id}`}>
                <span className="job-icon">
                  <BriefcaseBusiness size={21} />
                </span>
                <div>
                  <h3>{job.title}</h3>
                  <p>
                    {job.company} · {job.city}
                  </p>
                </div>
                <Badge tone="green">{match.score} %</Badge>
                <ArrowRight size={16} />
              </Link>
            ))}
          </div>
        </Card>
        <Card
          title="Mes dernières candidatures"
          action={
            <Link href="/candidat/candidatures" className="text-link">
              Mon suivi <ArrowRight size={14} />
            </Link>
          }
        >
          {apps.length ? (
            <div className="application-mini-list">
              {apps.slice(0, 4).map((a) => (
                <Link href={`/candidat/offres/${a.jobId}`} key={a.id}>
                  <div>
                    <h3>
                      {data.jobs.find((j) => j.id === a.jobId)?.title ??
                        "Offre indisponible"}
                    </h3>
                    <p>Envoyée le {formatDate(a.date)}</p>
                  </div>
                  <StatusBadge status={a.status} />
                </Link>
              ))}
            </div>
          ) : (
            <Empty
              title="Votre prochaine aventure vous attend"
              description="Postulez à une offre pour suivre son évolution ici."
            />
          )}
        </Card>
      </div>
    </>
  );
}
export function StatisticsPage({ role }: { role: Role }) {
  const { data, asOf } = useDemo();
  const [period, setPeriod] = useState(30);
  const candidates = data.candidates.filter((c) =>
    inPeriod(c.updatedAt, period, asOf),
  );
  const applications = data.applications.filter((a) =>
    inPeriod(a.date, period, asOf),
  );
  const searches = data.searches.filter((s) => inPeriod(s.date, period, asOf));
  const cityData = citiesData(candidates);
  const statuses = [
    "À examiner",
    "Présélectionnée",
    "Entretien",
    "Retenue",
    "Non retenue",
    "Retirée",
  ].map((name) => ({
    name,
    value: applications.filter((a) => a.status === name).length,
  }));
  return (
    <>
      <PageHeader
        title="Les chiffres qui éclairent vos décisions."
        description="Des indicateurs calculés sur votre jeu de données, actualisés à chaque action."
        action={
          <select
            aria-label="Période des statistiques"
            value={period}
            onChange={(e) => setPeriod(Number(e.target.value))}
          >
            <option value={7}>7 derniers jours</option>
            <option value={30}>30 derniers jours</option>
            <option value={90}>90 derniers jours</option>
          </select>
        }
      />
      <p className="muted small mb-4">
        Période du{" "}
        {formatDateTime(new Date(asOf - period * 86400000).toISOString())} au{" "}
        {formatDateTime(new Date(asOf).toISOString())} · heure du Maroc. Les CV
        validés sont comptés parmi les profils mis à jour sur cette période.
      </p>
      <div className="stats-grid">
        <StatCard
          label="Profils mis à jour"
          value={candidates.length}
          detail={`Sur ${period} jours`}
          icon={UsersRound}
        />
        <StatCard
          label="CV validés"
          value={candidates.filter((c) => c.cvValidated).length}
          detail="Dépôt et validation terminés"
          icon={FileText}
          color="teal"
        />
        <StatCard
          label="Recherches effectuées"
          value={searches.filter((s) => !s.saved).length}
          detail="Hors recherches sauvegardées"
          icon={Search}
          color="violet"
        />
        <StatCard
          label={
            role === "administrateur"
              ? "Collectes traitées"
              : "Candidatures reçues"
          }
          value={
            role === "administrateur"
              ? data.collections.filter((c) => inPeriod(c.date, period, asOf))
                  .length
              : applications.length
          }
          detail={`Sur ${period} jours`}
          icon={ClipboardList}
          color="amber"
        />
      </div>
      <div className="two-columns">
        <Card
          title="Les talents par ville"
          subtitle="Profils mis à jour sur la période sélectionnée"
        >
          <div
            className="bar-chart"
            role="img"
            aria-label={cityData
              .map((d) => `${d.name} : ${d.profils} profils`)
              .join(", ")}
          >
            <ResponsiveContainer width="100%" height={270} minWidth={0}>
              <BarChart
                data={cityData}
                margin={{ left: -24, right: 12, top: 20 }}
              >
                <CartesianGrid vertical={false} stroke="#edf0f5" />
                <XAxis
                  dataKey="name"
                  tick={{ fontSize: 12, fill: "#52647b" }}
                  axisLine={false}
                  tickLine={false}
                />
                <YAxis
                  allowDecimals={false}
                  tick={{ fontSize: 12, fill: "#52647b" }}
                  axisLine={false}
                  tickLine={false}
                />
                <Tooltip
                  formatter={(v) => [v, "Profils"]}
                  cursor={{ fill: "#f4f7ff" }}
                />
                <Bar
                  dataKey="profils"
                  fill="#3978f6"
                  radius={[6, 6, 0, 0]}
                  maxBarSize={40}
                />
              </BarChart>
            </ResponsiveContainer>
          </div>
        </Card>
        <Card
          title="Les expertises représentées"
          subtitle="Chaque profil est compté dans une spécialité"
        >
          <DistributionChart candidates={candidates} />
        </Card>
      </div>
      <div className="two-columns mt-5">
        <Card title="Le parcours des candidatures">
          <div className="status-bars">
            {statuses.map((s, i) => (
              <div key={s.name}>
                <span>{s.name}</span>
                <div className="progress-track">
                  <span
                    style={{
                      width: `${applications.length ? (s.value / applications.length) * 100 : 0}%`,
                      background: colors[i % colors.length],
                    }}
                  />
                </div>
                <strong>{s.value}</strong>
              </div>
            ))}
          </div>
        </Card>
        <Card
          title="Qualité et provenance des données"
          subtitle="État global actuel · hors filtre de période"
        >
          <div className="quality-grid">
            <div>
              <strong>
                {
                  data.candidates.filter((c) => c.source === "Collecte démo")
                    .length
                }
              </strong>
              <span>Profils collectés (démo)</span>
            </div>
            <div>
              <strong>
                {
                  data.collections.filter(
                    (c) => c.status === "Doublon potentiel",
                  ).length
                }
              </strong>
              <span>Doublons à vérifier</span>
            </div>
            <div>
              <strong>
                {data.collections.filter((c) => c.status === "Erreur").length}
              </strong>
              <span>Erreurs de traitement</span>
            </div>
            <div>
              <strong>{data.sources.filter((s) => s.active).length}</strong>
              <span>Sources actives</span>
            </div>
          </div>
          <p className="muted small">
            État global actuel, indépendamment de la période.
          </p>
        </Card>
      </div>
      <DemoNote>
        Aucune mesure n’est issue d’une activité réelle de recrutement.
      </DemoNote>
    </>
  );
}
function citiesData(candidates: Candidate[]) {
  return [...new Set(candidates.map((c) => c.city))].map((name) => ({
    name,
    profils: candidates.filter((c) => c.city === name).length,
  }));
}
