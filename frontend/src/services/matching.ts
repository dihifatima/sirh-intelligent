import type {
  Candidate,
  Job,
  Match,
  SearchCriteria,
  SearchFilters,
} from "@/lib/types";
import { normalize } from "@/lib/utils";

export const MATCHING_VERSION = "demo-rules-1.0";
export const defaultQuery =
  "Je recherche un développeur Frontend React et TypeScript avec au moins 3 ans d’expérience à Marrakech.";
export const emptyFilters: SearchFilters = {
  city: "",
  minYears: 0,
  skill: "",
  availability: "",
};
export const cities = [
  "Marrakech",
  "Casablanca",
  "Rabat",
  "Tanger",
  "Fès",
  "Agadir",
];
const dictionary: Record<string, string[]> = {
  Spark: ["spark"],
  Airflow: ["airflow"],
  Flutter: ["flutter"],
  Dart: ["dart"],
  "React Native": ["react native"],
  SIEM: ["siem"],
  Cybersécurité: ["cybersecurite", "cybersecurity"],
  React: ["react", "reactjs", "react.js"],
  TypeScript: ["typescript", "ts"],
  JavaScript: ["javascript", "js"],
  "Next.js": ["next.js", "nextjs"],
  "Node.js": ["node.js", "nodejs", "node"],
  Python: ["python"],
  Java: ["java"],
  "Spring Boot": ["spring", "spring boot"],
  Docker: ["docker"],
  Kubernetes: ["kubernetes", "k8s"],
  AWS: ["aws", "amazon web services"],
  SQL: ["sql"],
  PostgreSQL: ["postgresql", "postgres"],
  MySQL: ["mysql"],
  "Power BI": ["power bi", "powerbi"],
  Excel: ["excel"],
  Pandas: ["pandas"],
  Figma: ["figma"],
  UX: ["ux"],
  UI: ["ui"],
  CSS: ["css", "tailwind"],
  Git: ["git"],
  Linux: ["linux"],
  "CI/CD": ["ci/cd", "cicd"],
  TensorFlow: ["tensorflow"],
  "Machine Learning": ["machine learning", "apprentissage automatique"],
  Agile: ["agile"],
  Scrum: ["scrum"],
  Jira: ["jira"],
  "Design System": ["design system"],
};
export const knownSkills = Object.keys(dictionary);
const containsTerm = (text: string, term: string) =>
  new RegExp(
    `(^|[^a-z0-9.])${term.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}($|[^a-z0-9])`,
    "i",
  ).test(text);
export function parseQuery(query: string): SearchCriteria {
  const text = normalize(query);
  const numbers: Record<string, number> = {
    un: 1,
    une: 1,
    deux: 2,
    trois: 3,
    quatre: 4,
    cinq: 5,
    six: 6,
    sept: 7,
    huit: 8,
    neuf: 9,
    dix: 10,
  };
  const experience = text.match(
    /(\d+|un|une|deux|trois|quatre|cinq|six|sept|huit|neuf|dix)\s*(?:ans?|annees?)/,
  );
  const profession =
    [
      "frontend",
      "backend",
      "full stack",
      "devops",
      "data engineer",
      "cybersecurite",
      "mobile",
      "data analyst",
      "data scientist",
      "designer",
      "chef de projet",
      "cheffe de projet",
      "ingenieur ia",
    ].find((t) => text.includes(t)) ?? "";
  const stopWords = new Set(
    "je recherche cherche un une des les le la de du et avec au moins ans an experience a en pour profil disponible developpeur developpeuse maitrise maitrisant qui sur est d l".split(
      " ",
    ),
  );
  return {
    skills: knownSkills.filter((skill) =>
      dictionary[skill].some((alias) => containsTerm(text, normalize(alias))),
    ),
    minYears: experience
      ? (numbers[experience[1]] ?? Number(experience[1]))
      : 0,
    city: cities.find((city) => containsTerm(text, normalize(city))) ?? "",
    availability: /immediat|des maintenant/.test(text)
      ? "Immédiate"
      : /sous (1|un) mois/.test(text)
        ? "Sous 1 mois"
        : "",
    profession,
    terms: text
      .split(/[^a-z0-9]+/)
      .filter((t) => t.length > 2 && !stopWords.has(t)),
  };
}
export function jobCriteria(job: Job): SearchCriteria {
  return {
    skills: job.skills,
    minYears: job.minYears,
    city: job.city,
    availability: "",
    profession: "",
    terms: [],
  };
}
export function scoreCandidate(
  candidate: Candidate,
  criteria: SearchCriteria,
): Match {
  const hasSkill = (skill: string) =>
    candidate.skills.some((s) => normalize(s) === normalize(skill));
  const matched = criteria.skills.filter(hasSkill);
  const missing = criteria.skills.filter((s) => !hasSkill(s));
  const titleMatch = normalize(candidate.title).includes(criteria.profession);
  const skillPoints = criteria.skills.length
    ? Math.round((60 * matched.length) / criteria.skills.length)
    : criteria.profession
      ? titleMatch
        ? 60
        : 0
      : 60;
  const expPoints = criteria.minYears
    ? Math.round(20 * Math.min(candidate.years / criteria.minYears, 1))
    : 20;
  const cityPoints =
    !criteria.city || normalize(candidate.city) === normalize(criteria.city)
      ? 10
      : 0;
  const availabilityPoints =
    !criteria.availability || candidate.availability === criteria.availability
      ? 10
      : 0;
  const breakdown = [
    {
      label: "Compétences",
      evaluated: !!(criteria.skills.length || criteria.profession),
      points: skillPoints,
      max: 60,
      explanation: criteria.skills.length
        ? `${matched.length} compétence(s) sur ${criteria.skills.length} attendue(s)`
        : criteria.profession
          ? titleMatch
            ? "Métier correspondant"
            : "Métier différent"
          : "Aucune compétence précisée · critère neutre",
    },
    {
      label: "Expérience",
      evaluated: criteria.minYears > 0,
      points: expPoints,
      max: 20,
      explanation: criteria.minYears
        ? `${candidate.years} ans pour ${criteria.minYears} ans minimum demandés`
        : "Expérience non précisée · critère neutre",
    },
    {
      label: "Localisation",
      evaluated: !!criteria.city,
      points: cityPoints,
      max: 10,
      explanation: criteria.city
        ? `${candidate.city} · ville recherchée : ${criteria.city}`
        : "Ville non précisée · critère neutre",
    },
    {
      label: "Disponibilité",
      evaluated: !!criteria.availability,
      points: availabilityPoints,
      max: 10,
      explanation: criteria.availability
        ? `${candidate.availability} · disponibilité souhaitée : ${criteria.availability}`
        : "Disponibilité non précisée · critère neutre",
    },
  ];
  return {
    candidate,
    score: breakdown.reduce((s, p) => s + p.points, 0),
    matched,
    missing,
    breakdown,
  };
}
export function searchCandidates(
  candidates: Candidate[],
  criteria: SearchCriteria,
  filters = emptyFilters,
): Match[] {
  const structured =
    criteria.skills.length ||
    criteria.profession ||
    criteria.city ||
    criteria.minYears ||
    criteria.availability;
  return candidates
    .filter((c) => {
      if (filters.city && c.city !== filters.city) return false;
      if (filters.minYears && c.years < filters.minYears) return false;
      if (
        filters.skill &&
        !c.skills.some((s) => normalize(s) === normalize(filters.skill))
      )
        return false;
      if (filters.availability && c.availability !== filters.availability)
        return false;
      if (!structured && criteria.terms.length) {
        const haystack = normalize(
          `${c.name} ${c.title} ${c.skills.join(" ")} ${c.city}`,
        );
        return criteria.terms.every((term) => haystack.includes(term));
      }
      if (criteria.skills.length)
        return criteria.skills.some((skill) =>
          c.skills.some((s) => normalize(s) === normalize(skill)),
        );
      if (criteria.profession)
        return normalize(c.title).includes(criteria.profession);
      return true;
    })
    .map((c) => scoreCandidate(c, criteria))
    .sort(
      (a, b) =>
        b.score - a.score ||
        b.candidate.years - a.candidate.years ||
        a.candidate.name.localeCompare(b.candidate.name, "fr"),
    );
}
