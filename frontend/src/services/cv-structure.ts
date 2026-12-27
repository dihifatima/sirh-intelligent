import { eventBlocks, eventAttribute, personalField } from "./cv-blocks";
import { readPeriod, withoutPeriod } from "./cv-dates";
export { readPeriod } from "./cv-dates";
import type { CareerEvent, CareerEventKind } from "@/lib/types";
import { normalize, uid } from "@/lib/utils";
import { knownSkills } from "./matching";
import {
  dateBounds,
  orderCareerEvents,
  isCareerEvent,
  eventError,
} from "./career";
import {
  blankImportDraft,
  type CVExtractionResult,
  type CVImportDraft,
} from "./cv-extraction";
import type { PDFLine, PDFText } from "./pdf-text";

export const STRUCTURER_VERSION = "local-cv-blocks-4.0";
type Section =
  CareerEventKind | "skills" | "languages" | "summary" | "contact" | "other";
const sections: [RegExp, Section][] = [
  [
    /^(?:formations?(?: academiques?| et diplomes?)?|education|academic (?:background|education)|diplomes?|etudes|parcours academique)$/,
    "education",
  ],
  [
    /^(?:experiences?(?: professionnelles?)?|professional experience|work (?:experience|history)|employment(?: history)?|parcours professionnel|experience professionnelle et stages)$/,
    "employment",
  ],
  [/^(?:stages?(?: professionnels?)?|internships?)$/, "internship"],
  [
    /^(?:certifications?(?: et formations)?|certificates?|licences et certifications)$/,
    "certification",
  ],
  [
    /^(?:projets?(?: (?:academiques?|professionnels?|personnels?|significatifs?|realises))?|projects?(?: and achievements)?)$/,
    "project",
  ],
  [
    /^(?:competences?(?: techniques?| informatiques?| et outils)?|technical skills|skills|technologies|outils(?: et technologies)?)$/,
    "skills",
  ],
  [/^(?:langues?|languages?)$/, "languages"],
  [
    /^(?:profil|profile|resume|summary|a propos(?: de moi)?|presentation|objectif professionnel)$/,
    "summary",
  ],
  [/^(?:contact|coordonnees|informations personnelles)$/, "contact"],
  [
    /^(?:loisirs|interets|centres d.interet|hobbies|references|informations complementaires|additional information)$/,
    "other",
  ],
];
function heading(text: string): { section: Section; rest: string } | null {
  const [label, ...rest] = text.split(/\s*:\s*/);
  const key = normalize(label.normalize("NFKC"))
    .replace(/^\d+[.)]\s*/, "")
    .replace(/^[^\p{L}\p{N}]+/u, "")
    .replace(/[•:—–-]+$/g, "")
    .replace(/\s+/g, " ")
    .trim();
  const compact = key.replace(/\s/g, "");
  const spaced: Record<string, Section> = {
    formations: "education",
    formation: "education",
    education: "education",
    experiencesprofessionnelles: "employment",
    experienceprofessionnelle: "employment",
    professionalexperience: "employment",
    workexperience: "employment",
    competencestechniques: "skills",
    technicalskills: "skills",
    projetsacademiques: "project",
    projets: "project",
    projects: "project",
    certifications: "certification",
    stages: "internship",
    internships: "internship",
  };
  const alternatives = key.split(/\s*[/&|]\s*/);
  const match = sections.find(([pattern]) =>
    alternatives.some((part) => pattern.test(part)),
  );
  if (!match && spaced[compact])
    return { section: spaced[compact], rest: rest.join(": ") };
  return match ? { section: match[1], rest: rest.join(": ") } : null;
}
const role =
  /\b(developpeu[rs]e?|developer|ingenieur[e]?|engineer|analyst[e]?|architect[e]?|consultant[e]?|chef(?:fe)?|manager|administrat(?:eur|rice)|technicien(?:ne)?|designer|data scientist|data engineer|responsable|comptable|commercial[e]?|assistant[e]?|charge[e]?)\b/;
const degree =
  /\b(master|licence|license|bachelor|diplome|ingenierie|baccalaureat|baccalaureate|doctorat|phd|bts|dut|mba|msc|bsc|formation|cycle ingenieur)\b/;
const organization =
  /\b(universite|university|ecole|school|institut[e]?|college|emsi|ensa|fst|faculte|lycee|academy|academie|entreprise|societe|company|laboratoire|labs?)\b/;
const technologies = [
  ...new Set([
    ...knownSkills,
    "HTML",
    "CSS",
    "Git",
    "GitHub",
    "GitLab",
    "Jira",
    "Figma",
    "Excel",
    "Power BI",
    "Tableau",
    "Pandas",
    "NumPy",
    "PyTorch",
    "TensorFlow",
    "Keras",
    "Scikit-learn",
    "Terraform",
    "Ansible",
    "Jenkins",
    "CI/CD",
    "Linux",
    "C++",
    "C#",
    ".NET",
    "ASP.NET",
    "PHP",
    "Laravel",
    "Symfony",
    "Django",
    "Flask",
    "FastAPI",
    "Spring Boot",
    "Spring",
    "REST",
    "GraphQL",
    "MongoDB",
    "Redis",
    "Oracle",
    "SQLite",
    "Spark",
    "Airflow",
    "dbt",
    "ETL",
    "Agile",
    "Scrum",
    "WordPress",
    "Bootstrap",
    "Tailwind CSS",
    "Sass",
    "Vue.js",
    "Angular",
    "Next.js",
    "Express",
    "React Native",
    "Flutter",
    "Dart",
    "Kotlin",
    "Swift",
    "Bash",
    "MATLAB",
    "R",
    "SQL",
    "Databricks",
  ]),
];
function escapeRegex(s: string) {
  return s.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
}
export function skillsIn(text: string): string[] {
  text = text
    .split("\n")
    .map((line) => heading(line)?.rest ?? line)
    .filter((line) => !/@|https?:\/\//i.test(line))
    .join("\n");
  text = text
    .replace(/\bReact\.?js\b/gi, "React")
    .replace(/\bNodeJS\b/gi, "Node.js")
    .replace(/\bPostgres\b/gi, "PostgreSQL");
  return technologies.filter((skill) =>
    new RegExp(
      `(?<![\\p{L}\\p{N}])${escapeRegex(skill)}(?![\\p{L}\\p{N}+#])`,
      "iu",
    ).test(text),
  );
}
const narrative = (text: string) =>
  /^[•*-]|^(?:developpement|implementation|conception|realisation|participation|gestion|mise en|creation|encadrement|migration|developed|implemented|built|managed)/.test(
    normalize(text),
  );
function eventHeading(text: string, kind: CareerEventKind): boolean {
  if (eventAttribute(text) || personalField(text)) return false;
  const value = normalize(withoutPeriod(text));
  if (
    /^[•*-]|^(?:developpement|implementation|conception|realisation|participation|gestion|mise en|creation|developed|implemented)/.test(
      value,
    )
  )
    return false;
  return kind === "education"
    ? degree.test(value)
    : kind === "employment" || kind === "internship"
      ? role.test(value) || /^stage\b/.test(value)
      : /\s[|–—]\s/.test(text);
}
function eventFromBlock(
  lines: PDFLine[],
  kind: CareerEventKind,
  warnings: string[],
): CareerEvent | null {
  if (!lines.length) return null;
  const raw = lines.map((line) => line.text).join("\n"),
    period = readPeriod(
      lines
        .filter(
          (line, index) =>
            readPeriod(line.text).onlyDate ||
            (index < 3 && !narrative(line.text)),
        )
        .map((line) => line.text)
        .join("\n"),
    );
  const content = lines
    .filter((line) => !readPeriod(line.text).onlyDate)
    .map((line) =>
      narrative(line.text) ? line.text : withoutPeriod(line.text),
    )
    .filter(Boolean);
  if (!content.length) return null;
  const parts = content[0]
    .split(
      /\s+\|\s+/.test(content[0]) ? /\s+\|\s+/ : kind === "project"
        ? /\s+[|]\s+|\s+chez\s+|\s+at\s+/i
        : /\s+[|–—]\s+|\s+-\s+|\s+chez\s+|\s+at\s+/i,
    )
    .filter(Boolean);
  let title = parts[0]
      .replace(/^(?:poste|diplome|diplôme|projet|certification)\s*:\s*/i, "")
      .trim(),
    org = parts[1] ?? "";
  let usedSecond = false;
  if (
    organization.test(normalize(title)) &&
    !degree.test(normalize(title)) &&
    content[1] &&
    eventHeading(content[1], kind)
  ) {
    org = title;
    title = content[1];
    usedSecond = true;
  } else if (
    !org &&
    content[1] &&
    !eventAttribute(content[1]) &&
    (organization.test(normalize(content[1])) ||
      (!/^[•*-]|^(?:developpement|conception|realisation|missions|technologies|competences|developed|implemented|creation)/.test(
        normalize(content[1]),
      ) &&
        !narrative(content[1]) &&
        !/[.!?]$/.test(content[1]) &&
        content[1].length < 100 &&
        kind !== "project"))
  ) {
    org = content[1].replace(
      /^(?:entreprise|etablissement|établissement|organisme)\s*:\s*/i,
      "",
    );
    usedSecond = true;
  }
  if (
    kind === "project" &&
    !org &&
    content[1] &&
    /^projet (?:academique|de licence)\s*[-–—]/.test(normalize(content[1]))
  ) {
    org = content[1].replace(
      /^projet (?:académique|academique|de licence)\s*[-–—]\s*/i,
      "",
    );
    usedSecond = true;
  }
  if (!title) return null;
  let start = period.start,
    end = period.end;
  if (period.ambiguous) {
    start = "";
    end = "";
  }
  if (period.invalid)
    warnings.push(
      `Une date invalide n’a pas été convertie dans « ${title} » ; consultez le texte source.`,
    );
  if (start && end && dateBounds(end)![1] < dateBounds(start)![0]) {
    warnings.push(
      `Période incohérente dans « ${title} » : dates laissées à vérifier dans le texte source.`,
    );
    start = "";
    end = "";
  }
  const actualKind =
    kind === "employment" &&
    /\b(stage|stagiaire|internship|intern)\b/.test(normalize(title))
      ? "internship"
      : kind;
  return {
    id: uid(),
    kind: actualKind,
    title,
    organization: org,
    start,
    end: kind === "certification" ? "" : end,
    ongoing: kind !== "certification" && period.ongoing,
    description: content.slice(usedSecond ? 2 : 1).join("\n"),
    skills: skillsIn(raw),
    evidence: {
      page: lines[0].page,
      text: raw,
      positions: lines.map((l) => ({
        page: l.page,
        x: l.x,
        y: l.y,
        ...(l.width === undefined ? {} : { width: l.width }),
      })),
    },
    confidence: !start ? 0.45 : !org && kind !== "project" ? 0.65 : 0.85,
    warnings: [
      ...(!start ? ["Date de début non identifiée"] : []),
      ...(!org && kind !== "project" ? ["Organisation non identifiée"] : []),
      ...(period.ambiguous ? ["Plusieurs dates : association à vérifier"] : []),
    ],
  };
}
function structureEvents(
  lines: PDFLine[],
  kind: CareerEventKind,
  warnings: string[],
): CareerEvent[] {
  return eventBlocks(lines, (text) => eventHeading(text, kind), narrative)
    .map((block) => eventFromBlock(block, kind, warnings))
    .filter((event): event is CareerEvent => !!event);
}

export function missingImportFields(d: CVImportDraft): string[] {
  const fields: [string, unknown][] = [
    ["Nom et prénom", d.name],
    ["Titre professionnel", d.title],
    ["Localisation", d.city],
    ["Contact", d.email || d.contact],
    ["Années d’expérience déclarées", d.years],
    ["Disponibilité", d.availability],
    ["Compétences", d.skills.length],
  ];
  return fields.filter(([, value]) => !value).map(([label]) => label);
}
export function structureCV(pdf: PDFText): CVExtractionResult {
  const draft = blankImportDraft(),
    warnings = [...pdf.warnings];
  const header: PDFLine[] = [],
    groups: { section: Section; lines: PDFLine[] }[] = [];
  let current: (typeof groups)[number] | null = null;
  for (let index = 0; index < pdf.lines.length; index++) {
    const line = pdf.lines[index];
    const previous = pdf.lines[index - 1];
    if (
      previous &&
      previous.page === line.page &&
      previous.column !== line.column
    )
      current = null;
    const next = pdf.lines[index + 1];
    const combined =
      next &&
      !/[:/&|]/.test(line.text) &&
      !heading(next.text) &&
      next.page === line.page &&
      next.column === line.column &&
      line.y - next.y < 20
        ? heading(`${line.text} ${next.text}`)
        : null;
    const found = combined || heading(line.text);
    if (combined) index++;
    if (found) {
      current = {
        section: found.section,
        lines: found.rest ? [{ ...line, text: found.rest }] : [],
      };
      groups.push(current);
    } else if (current) current.lines.push(line);
    else header.push(line);
  }
  const text = pdf.lines.map((line) => line.text).join("\n"),
    normalized = normalize(text);
  const identity = [
    ...header,
    ...groups.filter((g) => g.section === "contact").flatMap((g) => g.lines),
  ];
  draft.email = text.match(/[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}/i)?.[0] ?? "";
  draft.contact =
    identity
      .map((l) => l.text)
      .join("\n")
      .match(
        /(?:\+\d{1,3}[ .-]?)?(?:\(?0?\d{2,3}\)?[ .-]){2,4}\d{2,3}|(?:\+\d{1,3})?0?\d{9,10}/,
      )?.[0] ?? "";
  const labelled = identity.find((line) =>
    /^(?:nom(?: et prenom)?|prenom et nom|name|full name)\s*:/i.test(
      normalize(line.text),
    ),
  );
  const person = identity.slice(0, 10).find((line) => {
    const value = normalize(line.text);
    return (
      /^[\p{L}][\p{L}'’ -]{3,70}$/u.test(line.text) &&
      line.text.trim().split(/\s+/).length >= 2 &&
      line.text.trim().split(/\s+/).length <= 5 &&
      !role.test(value) &&
      !degree.test(value) &&
      !organization.test(value) &&
      !/\b(cv|curriculum|vitae|resume|disponib|ville|adresse|contact|maroc|france|anglais|francais|arabe|casablanca|rabat|marrakech)\b/.test(
        value,
      ) &&
      !skillsIn(line.text).length
    );
  });
  draft.name = labelled
    ? labelled.text.split(":").slice(1).join(":").trim()
    : (person?.text ?? "");
  draft.title =
    identity.find(
      (line) =>
        role.test(normalize(line.text)) &&
        !/\b(ans|years|experience|universite)\b/.test(normalize(line.text)),
    )?.text ?? "";
  const location = identity.find((line) =>
    /^(ville|localisation|location|adresse|address)\s*:/i.test(line.text),
  );
  draft.city = location?.text.split(":").slice(1).join(":").trim() ?? "";
  if (!draft.city) {
    const city = identity.find((line) =>
      /^(casablanca|rabat|marrakech|fes|fès|tanger|agadir|meknes|meknès|oujda|paris|lyon|toulouse|bordeaux|nantes)(?:\s*[,|–-].*)?$/i.test(
        line.text,
      ),
    );
    draft.city = city?.text.split(/[,|–]/)[0].trim() ?? "";
  }
  const years = normalized.match(
    /\b(\d{1,2}(?:[.,]\d+)?)\s*(?:ans|annees|years)\s*(?:d['’ ]?experience|of experience)/,
  );
  draft.years =
    years && Number(years[1].replace(",", ".")) <= 60
      ? years[1].replace(",", ".")
      : "";
  draft.availability =
    /disponib(?:le|ilite)\s*:?\s*immediat|immediately available/.test(
      normalized,
    )
      ? "Immédiate"
      : /disponib(?:le|ilite)\s*:?\s*(?:sous|dans)\s*(?:1|un) mois/.test(
            normalized,
          )
        ? "Sous 1 mois"
        : /disponib(?:le|ilite)\s*:?\s*(?:sous|dans)\s*(?:3|trois) mois/.test(
              normalized,
            )
          ? "Sous 3 mois"
          : "";
  // A section is evidence, not permission to turn every phrase into a skill.
  // Keep canonical vocabulary matches; unknown tools remain visible in source text.
  draft.skills = skillsIn(
    groups
      .filter((g) => g.section === "skills")
      .flatMap((g) => g.lines.map((l) => l.text))
      .join("\n"),
  );
  draft.languages = groups
    .filter((g) => g.section === "languages")
    .flatMap((g) => g.lines.map((line) => line.text));
  draft.bio = groups
    .filter((g) => g.section === "summary")
    .flatMap((g) => g.lines.map((line) => line.text))
    .join("\n");
  for (const group of groups)
    if (
      [
        "education",
        "employment",
        "internship",
        "certification",
        "project",
      ].includes(group.section)
    )
      draft.events.push(
        ...structureEvents(
          group.lines,
          group.section as CareerEventKind,
          warnings,
        ),
      );
  if (!draft.title)
    draft.title =
      draft.events.find((e) => e.kind === "employment")?.title ?? "";
  draft.skills = [
    ...new Set([...draft.skills, ...draft.events.flatMap((e) => e.skills)]),
  ];
  // Remove exact repeated passages only; distinct repeated positions remain traceable.
  const proposedCount = draft.events.length;
  draft.events = draft.events.filter(
    (e) => isCareerEvent(e) && !eventError(e, true),
  );
  const rejected = proposedCount - draft.events.length;
  if (rejected)
    warnings.push(
      `${rejected} proposition(s) incohérente(s) écartée(s), consultez le texte source.`,
    );
  const seen = new Set<string>();
  draft.events = draft.events.filter((e) => {
    const key = `${e.kind}|${normalize(e.title)}|${normalize(e.organization)}|${e.start}|${e.end}|${e.evidence?.text}`;
    if (seen.has(key)) return false;
    seen.add(key);
    return true;
  });
  const order = orderCareerEvents(draft.events);
  draft.events = [...order.dated.map((row) => row.event), ...order.undated];
  if (!draft.events.length)
    warnings.push(
      "Extraction du parcours incomplète : le texte a été lu, mais aucun événement n’a pu être structuré. Vous pouvez réanalyser le PDF ou corriger les informations facultativement.",
    );
  for (const event of draft.events) {
    if (!event.organization && event.kind !== "project")
      warnings.push(
        `« ${event.title} » : entreprise ou établissement non identifié.`,
      );
    if (!event.start)
      warnings.push(`« ${event.title} » : date de début non identifiée.`);
  }
  return {
    mode: "pdf-text",
    draft,
    report: {
      engine: STRUCTURER_VERSION,
      pageCount: pdf.pageCount,
      analyzedAt: new Date().toISOString(),
      warnings: [...new Set(warnings)],
      missingFields: missingImportFields(draft),
      diagnostics: {
        lines: pdf.lines.length,
        sections: groups.length,
        eventBlocks: proposedCount,
        dated: order.dated.length,
        undated: order.undated.length,
        rejected,
      },
    },
    text,
  };
}
