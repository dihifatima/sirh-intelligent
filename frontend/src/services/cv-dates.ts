import { normalize } from "@/lib/utils";
import { dateBounds } from "./career";
const months: Record<string, string> = {
  jan: "01",
  janv: "01",
  janvier: "01",
  january: "01",
  feb: "02",
  fev: "02",
  fevr: "02",
  fevrier: "02",
  february: "02",
  mar: "03",
  mars: "03",
  march: "03",
  avr: "04",
  avril: "04",
  apr: "04",
  april: "04",
  mai: "05",
  may: "05",
  juin: "06",
  jun: "06",
  june: "06",
  juil: "07",
  juillet: "07",
  jul: "07",
  july: "07",
  aout: "08",
  aug: "08",
  august: "08",
  sep: "09",
  sept: "09",
  septembre: "09",
  september: "09",
  oct: "10",
  octobre: "10",
  october: "10",
  nov: "11",
  novembre: "11",
  november: "11",
  dec: "12",
  decembre: "12",
  december: "12",
};
const datePattern = new RegExp(
  `\\b(?:\\d{4}-\\d{2}(?:-\\d{2})?|\\d{1,2}[/.]\\d{1,2}[/.]\\d{4}|\\d{1,2}[/.]\\d{4}|(?:\\d{1,2}\\s+)?(?:${Object.keys(
    months,
  )
    .sort((a, b) => b.length - a.length)
    .join("|")})\\.?\\s+\\d{4}|(?:19|20)\\d{2})\\b`,
  "gi",
);
function dateValue(raw: string): string {
  const value = normalize(raw).replace(/\./g, "");
  if (/^\d{4}(?:-|$)/.test(value)) return value;
  if (/^\d+[/.]/.test(raw)) {
    const parts = raw.split(/[/.]/);
    return parts.length === 3
      ? `${parts[2]}-${parts[1].padStart(2, "0")}-${parts[0].padStart(2, "0")}`
      : `${parts[1]}-${parts[0].padStart(2, "0")}`;
  }
  const parts = value.split(/\s+/),
    year = parts.at(-1)!;
  return `${year}-${months[parts.at(-2)!]}${parts.length === 3 ? `-${parts[0].padStart(2, "0")}` : ""}`;
}
type DateToken = { index: number; length: number; values: string[] };
function tokens(text: string): DateToken[] {
  const normalized = normalize(text);
  const monthNames = Object.keys(months)
    .sort((a, b) => b.length - a.length)
    .join("|");
  const sharedYear = new RegExp(
    `\\b(${monthNames})\\.?\\s*(?:[–—-]|a|to)\\s*(${monthNames})\\.?\\s*(\\d{4})\\b`,
    "gi",
  );
  const result: DateToken[] = [...normalized.matchAll(sharedYear)].map((m) => ({
    index: m.index!,
    length: m[0].length,
    values: [`${m[3]}-${months[m[1]]}`, `${m[3]}-${months[m[2]]}`],
  }));
  for (const m of normalized.matchAll(datePattern)) {
    if (
      !result.some((t) => m.index! >= t.index && m.index! < t.index + t.length)
    )
      result.push({
        index: m.index!,
        length: m[0].length,
        values: [dateValue(m[0])],
      });
  }
  return result.sort((a, b) => a.index - b.index);
}
export function readPeriod(text: string) {
  const normalized = normalize(text),
    spans = tokens(text),
    dates = spans.flatMap((t) => t.values);
  const ongoing =
    /\b(present|actuel(?:lement)?|aujourd.hui|en cours|current|now|today|depuis|since)\b/.test(
      normalized,
    );
  let remaining = normalized;
  for (const t of [...spans].reverse())
    remaining =
      remaining.slice(0, t.index) + remaining.slice(t.index + t.length);
  remaining = remaining
    .replace(
      /\b(present|actuel(?:lement)?|aujourd.hui|en cours|current|now|today|depuis|since|de|du|au|a|to|from|prevu|prevue|previsionnel|expected|anticipated)\b/g,
      "",
    )
    .replace(/[\s|:()–—\-/]+/g, "");
  return {
    start: dates[0] && dateBounds(dates[0]) ? dates[0] : "",
    end: !ongoing && dates[1] && dateBounds(dates[1]) ? dates[1] : "",
    ongoing,
    hasDate: !!spans.length,
    onlyDate: !!spans.length && !remaining,
    invalid: dates.some((d) => !dateBounds(d)),
    ambiguous: dates.length > 2,
  };
}
export function withoutPeriod(text: string): string {
  let clean = text;
  for (const token of tokens(text).reverse())
    clean =
      clean.slice(0, token.index) + clean.slice(token.index + token.length);
  return clean
    .replace(
      /\b(présent|present|actuellement|aujourd’hui|en cours|current|now|depuis|since)\b/gi,
      "",
    )
    .replace(/\(\s*\)/g, "")
    .replace(/^[\s|:–—\-]+|[\s|:–—\-]+$/g, "")
    .trim();
}
