import type { PDFLine } from "./pdf-text";
import { readPeriod } from "./cv-dates";
import { normalize } from "@/lib/utils";

/** Metadata cannot anchor an event, even when bold, larger or date-bearing. */
export function personalField(text: string): boolean {
  return (
    /^(?:disponibilite|disponible|availability|mobilite|mobility|telephone|tel|phone|adresse|address|email|e-mail|courriel|portfolio|linkedin|permis)(?:\s*[:：]|\s*$)/.test(
      normalize(text),
    ) || /^(?:https?:\/\/|[^\s@]+@[^\s@]+\.)/.test(text.trim())
  );
}
export function eventAttribute(text: string): boolean {
  return /^(?:option|specialisation|specialite|mention|honours?|honors?|grade|gpa|major|minor|parcours)\b|^projet (?:academique|de licence)\s*[-–—]/.test(
    normalize(text),
  );
}

/** Two passes: discover title anchors first, then attach dates and body lines.
 * Font changes and relative size supplement semantic anchors. No candidate/file names. */
export function eventBlocks(
  lines: PDFLine[],
  isTitle: (text: string) => boolean,
  isNarrative: (text: string) => boolean,
) {
  lines = lines.filter((l) => !personalField(l.text));
  if (!lines.length) return [];
  const body = lines.filter((l) => !readPeriod(l.text).onlyDate);
  const minSize = Math.min(...body.map((l) => l.fontSize ?? 11));
  const maxSize = Math.max(...body.map((l) => l.fontSize ?? 11));
  const style = (l: PDFLine) => `${l.fontName ?? ""}|${l.fontSize ?? 11}`;
  const semantic = lines
    .map((l, i) =>
      isTitle(l.text) && !eventAttribute(l.text) && !readPeriod(l.text).onlyDate
        ? i
        : -1,
    )
    .filter((i) => i >= 0);
  const titleStyles = new Set(semantic.map((i) => style(lines[i])));
  const frequencies = new Map<string, number>();
  body.forEach((l) =>
    frequencies.set(style(l), (frequencies.get(style(l)) ?? 0) + 1),
  );
  const anchors = lines
    .map((l, i) => {
      const period = readPeriod(l.text);
      if (period.onlyDate || isNarrative(l.text) || eventAttribute(l.text))
        return -1;
      const typographic =
        (l.fontSize ?? 11) > minSize * 1.04 &&
        (l.fontSize ?? 11) >= maxSize * 0.96 &&
        ((frequencies.get(style(l)) ?? 0) >= 2 || titleStyles.has(style(l)));
      const datedTitle =
        period.hasDate && !period.onlyDate && /\s[|–—-]\s/.test(l.text);
      return semantic.includes(i) || typographic || datedTitle ? i : -1;
    })
    .filter((i) => i >= 0);
  if (!anchors.length) {
    const first = lines.findIndex(
      (l) =>
        !readPeriod(l.text).onlyDate &&
        !isNarrative(l.text) &&
        !eventAttribute(l.text),
    );
    if (first < 0) return [];
    anchors.push(first);
  }
  // Repeated homogeneous titles (not descriptions) in sparse plain-text sections.
  const first = anchors[0];
  if (
    first > 0 &&
    lines
      .slice(0, first)
      .some(
        (l) =>
          !readPeriod(l.text).onlyDate &&
          !isNarrative(l.text) &&
          !eventAttribute(l.text),
      )
  ) {
    const before = lines.findIndex(
      (l) =>
        !readPeriod(l.text).onlyDate &&
        !isNarrative(l.text) &&
        !eventAttribute(l.text),
    );
    // A preceding organization belongs to the known title; do not create a second event.
    if (lines[first].y < lines[before].y - 35) anchors.unshift(before);
  }
  const blocks = anchors.map((i) => ({ anchor: i, lines: [] as PDFLine[] }));
  const firstDate = lines.findIndex((l) => readPeriod(l.text).onlyDate);
  const leading = firstDate >= 0 && firstDate < anchors[0];
  lines.forEach((line, i) => {
    let owner = anchors.findLastIndex((a) => a <= i);
    if (owner < 0) owner = 0;
    if (
      readPeriod(line.text).onlyDate &&
      i > anchors[owner] &&
      owner < blocks.length - 1
    ) {
      const next = anchors[owner + 1];
      const alreadyDated = blocks[owner].lines.some(
        (l) => readPeriod(l.text).hasDate && !isNarrative(l.text),
      );
      const nextDistance = Math.abs(line.y - lines[next].y);
      const previousDistance = Math.abs(line.y - lines[anchors[owner]].y);
      if (
        i < next &&
        (leading || (alreadyDated && nextDistance < previousDistance))
      )
        owner++;
    }
    blocks[owner].lines.push(line);
  });
  return blocks.map((b) => b.lines);
}
