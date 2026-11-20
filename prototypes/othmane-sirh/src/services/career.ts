import type { CareerEvent, CareerEventKind } from "@/lib/types";
import { uid } from "@/lib/utils";

export const careerKinds: Record<CareerEventKind, string> = {
  education: "Formation",
  employment: "Expérience professionnelle",
  internship: "Stage",
  certification: "Certification",
  project: "Projet",
};
export function newCareerEvent(kind: CareerEventKind): CareerEvent {
  return {
    id: uid(),
    kind,
    title: "",
    organization: "",
    start: "",
    end: "",
    ongoing: false,
    description: "",
    skills: [],
  };
}
/** Bounds are for comparisons only: never display or persist invented precision. */
export function dateBounds(value: string): [number, number] | null {
  const match = /^(\d{4})(?:-(\d{2})(?:-(\d{2}))?)?$/.exec(value);
  if (!match) return null;
  const year = Number(match[1]),
    month = Number(match[2]),
    day = Number(match[3]);
  if (year < 1000 || year > 9999 || (match[2] && (month < 1 || month > 12)))
    return null;
  const last = match[2] ? new Date(Date.UTC(year, month, 0)).getUTCDate() : 31;
  if (match[3] && (day < 1 || day > last)) return null;
  return [
    year * 10000 + (month || 1) * 100 + (day || 1),
    year * 10000 + (month || 12) * 100 + (day || last),
  ];
}
export function eventError(
  event: CareerEvent,
  allowMissing = false,
): string | null {
  if (!allowMissing && !event.title.trim())
    return "Renseignez l’intitulé de chaque étape.";
  if (!allowMissing && event.kind !== "project" && !event.organization.trim())
    return "Renseignez l’entreprise, l’organisme ou l’établissement de chaque étape.";
  const start = dateBounds(event.start),
    end = dateBounds(event.end);
  if ((event.start && !start) || (event.end && !end))
    return "Date invalide : utilisez AAAA, AAAA-MM ou AAAA-MM-JJ, ou laissez le champ vide.";
  if (event.ongoing && event.end)
    return "Une étape en cours ne peut pas avoir de date de fin.";
  if (event.kind === "certification" && (event.end || event.ongoing))
    return "Une certification possède une seule date.";
  if (start && end && end[1] < start[0])
    return "La date de fin doit suivre la date de début.";
  return null;
}
export function isCareerEvent(value: unknown): value is CareerEvent {
  if (!value || typeof value !== "object") return false;
  const e = value as Record<string, unknown>;
  return (
    [
      "id",
      "kind",
      "title",
      "organization",
      "start",
      "end",
      "description",
    ].every((key) => typeof e[key] === "string") &&
    Object.hasOwn(careerKinds, String(e.kind)) &&
    typeof e.ongoing === "boolean" &&
    Array.isArray(e.skills) &&
    e.skills.every((s) => typeof s === "string") &&
    (e.confidence === undefined ||
      (typeof e.confidence === "number" &&
        Number.isFinite(e.confidence) &&
        e.confidence >= 0 &&
        e.confidence <= 1)) &&
    (e.warnings === undefined ||
      (Array.isArray(e.warnings) &&
        e.warnings.every((w) => typeof w === "string"))) &&
    (e.evidence === undefined ||
      (!!e.evidence &&
        typeof e.evidence === "object" &&
        typeof (e.evidence as { text?: unknown }).text === "string" &&
        Number.isInteger((e.evidence as { page?: unknown }).page) &&
        Number((e.evidence as { page?: unknown }).page) > 0 &&
        ((e.evidence as { positions?: unknown }).positions === undefined ||
          (Array.isArray((e.evidence as { positions?: unknown }).positions) &&
            (e.evidence as { positions: unknown[] }).positions.every(
              (p) =>
                !!p &&
                typeof p === "object" &&
                Number.isInteger((p as { page?: unknown }).page) &&
                Number((p as { page?: unknown }).page) > 0 &&
                ["x", "y"].every(
                  (k) =>
                    typeof (p as Record<string, unknown>)[k] === "number" &&
                    Number.isFinite((p as Record<string, number>)[k]),
                ) &&
                ((p as { width?: unknown }).width === undefined ||
                  (typeof (p as { width?: unknown }).width === "number" &&
                    Number.isFinite((p as { width: number }).width))),
            ))))) &&
    (!e.start || !!dateBounds(String(e.start))) &&
    (!e.end || !!dateBounds(String(e.end)))
  );
}
export function displayCareerDate(value: string): string {
  if (!value) return "Date non renseignée";
  if (!dateBounds(value)) return value;
  const [year, month, day] = value.split("-");
  if (!month) return year;
  const label = [
    "janv.",
    "févr.",
    "mars",
    "avr.",
    "mai",
    "juin",
    "juil.",
    "août",
    "sept.",
    "oct.",
    "nov.",
    "déc.",
  ][Number(month) - 1];
  return `${day ? `${Number(day)} ` : ""}${label} ${year}`;
}
export function eventPeriod(e: CareerEvent): string {
  if (e.kind === "certification") return displayCareerDate(e.start);
  if (!e.start && !e.end && !e.ongoing) return "Dates non renseignées";
  return `${e.start ? displayCareerDate(e.start) : "Début non renseigné"} → ${e.ongoing ? "En cours" : e.end ? displayCareerDate(e.end) : "Fin non renseignée"}`;
}
/** Total preorder by earliest known start; equal keys retain source order.
 * Bounds never add precision to persisted/displayed dates. Unknowns sort last. */
export function compareCareerStarts(a: CareerEvent, b: CareerEvent): number {
  const left = dateBounds(a.start)?.[0],
    right = dateBounds(b.start)?.[0];
  if (left === undefined) return right === undefined ? 0 : 1;
  if (right === undefined) return -1;
  return left - right;
}
export function orderCareerEvents(events: CareerEvent[]) {
  const dated = events
    .filter((e) => dateBounds(e.start))
    .map((event, index) => ({ event, index, bounds: dateBounds(event.start)! }))
    .sort((a, b) => compareCareerStarts(a.event, b.event) || a.index - b.index);
  // Connected ranges of uncertain starts are explicitly marked; durations may overlap.
  const groups: (typeof dated)[] = [];
  let end = -1;
  for (const row of dated) {
    if (!groups.length || row.bounds[0] > end) {
      groups.push([row]);
      end = row.bounds[1];
    } else {
      groups[groups.length - 1].push(row);
      end = Math.max(end, row.bounds[1]);
    }
  }
  return {
    dated: groups.flatMap((group) =>
      group.map((row) => ({
        event: row.event,
        uncertain: group.length > 1,
        overlaps: dated.some(
          (other) =>
            other.event.id !== row.event.id &&
            row.bounds[0] <=
              (other.event.ongoing
                ? Infinity
                : (dateBounds(other.event.end)?.[1] ?? other.bounds[1])) &&
            other.bounds[0] <=
              (row.event.ongoing
                ? Infinity
                : (dateBounds(row.event.end)?.[1] ?? row.bounds[1])),
        ),
      })),
    ),
    undated: events.filter((e) => !dateBounds(e.start)),
  };
}
export { careerCurve } from "./career-layout";
