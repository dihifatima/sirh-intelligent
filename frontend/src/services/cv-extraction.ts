import type {
  Availability,
  CareerEvent,
  Candidate,
  DemoState,
  ExtractionReport,
} from "@/lib/types";
import { normalize, today, uid } from "@/lib/utils";
import { eventError, eventPeriod } from "./career";

export interface CVImportDraft {
  name: string;
  title: string;
  email: string;
  contact: string;
  city: string;
  bio: string;
  skills: string[];
  years: string;
  availability: Availability | "";
  contract: string;
  mode: string;
  languages: string[];
  events: CareerEvent[];
}
export interface CVExtractionResult {
  mode: "pdf-text";
  draft: CVImportDraft;
  report: ExtractionReport;
  text: string;
}
/** Future adapters must return proposals to be verified, never save a profile. */
export interface CVExtractionGateway {
  analyze(file: File, signal?: AbortSignal): Promise<CVExtractionResult>;
}
export const blankImportDraft = (): CVImportDraft => ({
  name: "",
  title: "",
  email: "",
  contact: "",
  city: "",
  bio: "",
  skills: [],
  years: "",
  availability: "",
  contract: "",
  mode: "",
  languages: [],
  events: [],
});
export function importDraftErrors(d: CVImportDraft): string[] {
  return [
    d.email &&
      !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(d.email.trim()) &&
      "L’adresse e-mail est invalide.",
    d.years.trim() &&
      (!Number.isFinite(Number(d.years)) ||
        Number(d.years) < 0 ||
        Number(d.years) > 60) &&
      "Renseignez les années d’expérience (0 à 60), sans cumuler les périodes qui se chevauchent.",
    ...d.events.map((e, index) => {
      const error = eventError(e, true);
      return error && `Étape ${index + 1} : ${error}`;
    }),
  ].filter(
    (message): message is string => typeof message === "string" && !!message,
  );
}
export function probableDuplicates(
  candidates: Candidate[],
  d: Pick<CVImportDraft, "email" | "name" | "contact">,
) {
  const phone = (s: string) => s.replace(/\D/g, "");
  return candidates.filter(
    (c) =>
      (d.email.trim() && normalize(c.email) === normalize(d.email)) ||
      (d.name.trim() && normalize(c.name) === normalize(d.name)) ||
      (phone(d.contact).length >= 8 &&
        phone(c.contact ?? "") === phone(d.contact)),
  );
}
export function candidateFromImport(
  d: CVImportDraft,
  id: string,
  fileName: string,
  mode: Candidate["importMode"],
  verified = true,
  report?: ExtractionReport,
): Candidate {
  const errors = importDraftErrors(d);
  if (errors.length) throw new Error(errors[0]);
  const events = d.events.map((e) => ({
    ...e,
    title: e.title.trim(),
    organization: e.organization.trim(),
    description: e.description.trim(),
    skills: [...e.skills],
  }));
  return {
    id,
    name: d.name.trim(),
    title: d.title.trim(),
    email: d.email.trim(),
    contact: d.contact.trim(),
    city: d.city.trim(),
    bio: d.bio.trim(),
    years: Number(d.years),
    skills: [...d.skills],
    availability: d.availability || "Non renseignée",
    experienceYearsKnown: !!d.years.trim(),
    ...(report ? { extraction: report } : {}),
    contract: d.contract.trim(),
    mode: d.mode.trim(),
    languages: [...d.languages],
    education: events
      .filter((e) => e.kind === "education")
      .map((e) => `${e.title} · ${e.organization} · ${eventPeriod(e)}`)
      .join(" ; "),
    experiences: events
      .filter((e) => ["employment", "internship"].includes(e.kind))
      .map((e) => ({
        company: e.organization,
        title: e.title,
        period: eventPeriod(e),
        description: e.description,
      })),
    careerEvents: events,
    importMode: mode,
    source: "CV importé par le Conseiller",
    color: "blue",
    cvName: fileName,
    cvValidated: verified && events.length > 0,
    processingStatus: events.some((e) => e.start) ? "Normalisé" : "Brut",
    ingestedAt: today(),
    updatedAt: today(),
  };
}

/** Reanalysis targets an explicit ID. Missing extracted fields never erase existing data. */
export function reanalyzedCandidate(
  previous: Candidate,
  extracted: Candidate,
): Candidate {
  if (previous.id !== extracted.id)
    throw new Error("Le profil à mettre à jour a changé.");
  const result = {
    ...previous,
    ...extracted,
    source: previous.source,
    color: previous.color,
    ingestedAt: previous.ingestedAt,
    sourceUrl: previous.sourceUrl,
  };
  for (const field of [
    "name",
    "title",
    "email",
    "contact",
    "city",
    "bio",
    "contract",
    "mode",
  ] as const)
    if (!extracted[field]) result[field] = previous[field] ?? "";
  if (!extracted.experienceYearsKnown) {
    result.years = previous.years;
    result.experienceYearsKnown = previous.experienceYearsKnown;
  }
  if (extracted.availability === "Non renseignée")
    result.availability = previous.availability;
  if (!extracted.languages.length) result.languages = previous.languages;
  if (!extracted.skills.length) result.skills = previous.skills;
  if (!extracted.careerEvents?.length) {
    result.careerEvents = previous.careerEvents;
    result.education = previous.education;
    result.experiences = previous.experiences;
    result.processingStatus = "Brut";
    result.cvValidated = false;
  }
  return result;
}
/** Creation only. Duplicate approval is tied to the exact reviewed IDs. */
export function appendImportedCandidate(
  state: DemoState,
  candidate: Candidate,
  reviewedIds: string[] = [],
): DemoState {
  if (state.candidates.some((c) => c.id === candidate.id))
    throw new Error(
      "Ce profil a déjà été créé. Consultez-le dans la base de talents.",
    );
  const duplicates = probableDuplicates(state.candidates, {
    ...candidate,
    contact: candidate.contact ?? "",
  });
  if (duplicates.some((c) => !reviewedIds.includes(c.id)))
    throw new Error(
      "Un doublon probable nécessite votre vérification avant l’enregistrement.",
    );
  return {
    ...state,
    candidates: [...state.candidates, candidate],
    activities: [
      {
        id: uid(),
        kind: "profile" as const,
        title: "CV importé par le Conseiller",
        detail: candidate.name,
        date: today(),
      },
      ...state.activities,
    ].slice(0, 80),
  };
}
