import type { DemoState } from "@/lib/types";
import { createSeed, seedCandidates } from "@/lib/seed";
import { MAIN_CANDIDATE_ID } from "./profiles";
import { isCareerEvent } from "./career";

export const STORAGE_KEY = "sirh-talent-search-v1";
export const RECOVERY_KEY = `${STORAGE_KEY}-recovery`;
type Obj = Record<string, unknown>;
const obj = (v: unknown): v is Obj =>
  !!v && typeof v === "object" && !Array.isArray(v);
const strings = (v: unknown): v is string[] =>
  Array.isArray(v) && v.every((x) => typeof x === "string");
const fields = (v: unknown, names: string[]): v is Obj =>
  obj(v) && names.every((k) => typeof v[k] === "string");
const rows = (v: unknown, validator: (x: unknown) => boolean) =>
  Array.isArray(v) && v.every(validator);
const finite = (v: unknown) =>
  typeof v === "number" && Number.isFinite(v) && v >= 0;
const date = (v: unknown) =>
  typeof v === "string" && Number.isFinite(Date.parse(v));
const role = (v: unknown) =>
  ["recruteur", "candidat", "conseiller", "administrateur"].includes(String(v));
export function isDemoState(v: unknown): v is DemoState {
  if (
    !obj(v) ||
    v.version !== 1 ||
    !obj(v.settings) ||
    typeof v.settings.organization !== "string" ||
    typeof v.settings.notifications !== "boolean"
  )
    return false;
  if (
    v.session !== null &&
    (!fields(v.session, ["name", "role"]) || !role(v.session.role))
  )
    return false;
  const valid =
    rows(
      v.candidates,
      (c) =>
        fields(c, [
          "id",
          "name",
          "title",
          "email",
          "city",
          "availability",
          "contract",
          "mode",
          "bio",
          "education",
          "source",
          "color",
          "updatedAt",
        ]) &&
        (c.ingestedAt === undefined || date(c.ingestedAt)) &&
        (c.processingStatus === undefined ||
          ["Brut", "Normalisé", "Erreur", "Doublon potentiel"].includes(
            String(c.processingStatus),
          )) &&
        (c.careerEvents === undefined ||
          (rows(c.careerEvents, isCareerEvent) &&
            new Set((c.careerEvents as { id: string }[]).map((e) => e.id))
              .size === (c.careerEvents as unknown[]).length)) &&
        (c.contact === undefined || typeof c.contact === "string") &&
        (c.importMode === undefined ||
          ["manual", "demonstration", "pdf-text"].includes(
            String(c.importMode),
          )) &&
        (c.experienceYearsKnown === undefined ||
          typeof c.experienceYearsKnown === "boolean") &&
        (c.extraction === undefined ||
          (fields(c.extraction, ["engine", "analyzedAt"]) &&
            date(c.extraction.analyzedAt) &&
            finite(c.extraction.pageCount) &&
            strings(c.extraction.warnings) &&
            strings(c.extraction.missingFields))) &&
        finite(c.years) &&
        date(c.updatedAt) &&
        strings(c.skills) &&
        strings(c.languages) &&
        rows(c.experiences, (e) =>
          fields(e, ["company", "title", "period", "description"]),
        ) &&
        [
          "CV déposé",
          "Collecte démo",
          "Profil direct",
          "CV importé par le Conseiller",
        ].includes(String(c.source)) &&
        ["Immédiate", "Sous 1 mois", "Sous 3 mois", "Non renseignée"].includes(
          String(c.availability),
        ),
    ) &&
    rows(
      v.jobs,
      (j) =>
        fields(j, [
          "id",
          "title",
          "company",
          "city",
          "contract",
          "mode",
          "salary",
          "description",
          "missions",
          "status",
          "createdAt",
        ]) &&
        finite(j.minYears) &&
        strings(j.skills) &&
        date(j.createdAt) &&
        ["Publiée", "Brouillon", "Clôturée"].includes(String(j.status)),
    ) &&
    rows(
      v.applications,
      (a) =>
        fields(a, ["id", "candidateId", "jobId", "status", "date", "note"]) &&
        date(a.date) &&
        [
          "À examiner",
          "Présélectionnée",
          "Entretien",
          "Retenue",
          "Non retenue",
          "Retirée",
        ].includes(String(a.status)),
    ) &&
    rows(
      v.searches,
      (s) =>
        fields(s, ["id", "query", "date"]) &&
        date(s.date) &&
        typeof s.saved === "boolean" &&
        finite(s.count) &&
        fields(s.filters, ["city", "skill", "availability"]) &&
        finite(s.filters.minYears),
    ) &&
    rows(
      v.users,
      (u) =>
        fields(u, ["id", "name", "email", "role"]) &&
        role(u.role) &&
        typeof u.active === "boolean" &&
        (u.candidateId == null || typeof u.candidateId === "string"),
    ) &&
    rows(
      v.sources,
      (s) =>
        fields(s, ["id", "name", "url"]) &&
        typeof s.active === "boolean" &&
        (s.lastRun === null || date(s.lastRun)),
    ) &&
    rows(
      v.collections,
      (c) =>
        fields(c, ["id", "sourceId", "name", "date", "status", "detail"]) &&
        date(c.date) &&
        ["Brut", "Normalisé", "Erreur", "Doublon potentiel"].includes(
          String(c.status),
        ),
    ) &&
    rows(
      v.introductions,
      (i) =>
        fields(i, ["id", "candidateId", "jobId", "status", "note", "date"]) &&
        date(i.date) &&
        ["Proposé", "En cours", "Finalisé"].includes(String(i.status)) &&
        (i.history === undefined ||
          rows(
            i.history,
            (h) =>
              fields(h, ["status", "date"]) &&
              date(h.date) &&
              ["Proposé", "En cours", "Finalisé"].includes(String(h.status)),
          )),
    ) &&
    rows(
      v.activities,
      (a) =>
        fields(a, ["id", "title", "detail", "date", "kind"]) &&
        date(a.date) &&
        ["profile", "job", "search", "application", "collection"].includes(
          String(a.kind),
        ),
    );
  return (
    valid &&
    Array.isArray(v.candidates) &&
    v.candidates.some((c) => obj(c) && c.id === "talent-1")
  );
}
export function restoreState(raw: string | null): {
  data: DemoState;
  error: string | null;
} {
  if (raw === null) return { data: createSeed(), error: null };
  try {
    const data: unknown = JSON.parse(raw);
    if (isDemoState(data)) {
      // Add the original demo account link without discarding any V1 records.
      const profile = data.candidates.find((c) => c.id === MAIN_CANDIDATE_ID)!;
      return {
        data: {
          ...data,
          candidates: [
            ...data.candidates,
            ...seedCandidates.filter(
              (c) =>
                ["talent-15", "talent-16", "talent-17"].includes(c.id) &&
                !data.candidates.some(
                  (existing) =>
                    existing.id === c.id ||
                    existing.email.toLowerCase() === c.email.toLowerCase(),
                ),
            ),
          ],
          session: data.session?.role === "recruteur" ? data.session : null,
          users: data.users.map((user) =>
            user.id === "user-2" && user.candidateId === undefined
              ? {
                  ...user,
                  candidateId: profile.id,
                  name: profile.name,
                  email: profile.email,
                }
              : user,
          ),
        },
        error: null,
      };
    }
  } catch {
    /* The provider preserves the original raw value before any write. */
  }
  return {
    data: createSeed(),
    error:
      "Données locales incompatibles : un jeu temporaire est affiché. Les données d’origine sont conservées pour récupération.",
  };
}
