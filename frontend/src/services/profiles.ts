import { today, uid } from "@/lib/utils";
import type { Candidate, DemoState } from "@/lib/types";

export const MAIN_CANDIDATE_ID = "talent-1";

export function mainCandidate(state: DemoState): Candidate {
  const candidate = state.candidates.find(
    (item) => item.id === MAIN_CANDIDATE_ID,
  );
  if (!candidate)
    throw new Error("Le profil principal de démonstration est absent.");
  return candidate;
}

/** Identity is linked explicitly; names never determine professional information. */
export function updateCandidateProfile(
  state: DemoState,
  candidate: Candidate,
): DemoState {
  return {
    ...state,
    candidates: state.candidates.map((item) =>
      item.id === candidate.id ? candidate : item,
    ),
    users: state.users.map((user) =>
      user.candidateId === candidate.id
        ? { ...user, name: candidate.name, email: candidate.email }
        : user,
    ),
    session:
      state.session?.role === "candidat" && candidate.id === MAIN_CANDIDATE_ID
        ? { ...state.session, name: candidate.name }
        : state.session,
  };
}

/** An independent public draft; no account or historical candidate identity. */
export function createPublicDraft(): Candidate {
  return {
    id: uid(),
    name: "",
    email: "",
    title: "Développeur Frontend",
    city: "Marrakech",
    years: 3,
    skills: ["React", "TypeScript"],
    availability: "Immédiate",
    contract: "CDI",
    mode: "Hybride",
    bio: "",
    education: "",
    languages: [],
    experiences: [],
    source: "CV déposé",
    updatedAt: today(),
    color: "teal",
  };
}
export function upsertPublicProfile(
  state: DemoState,
  candidate: Candidate,
): DemoState {
  if (
    state.candidates.some(
      (c) =>
        c.id !== candidate.id &&
        c.email.trim().toLowerCase() === candidate.email.trim().toLowerCase(),
    )
  )
    throw new Error(
      "Un profil utilise déjà cette adresse e-mail. Aucun doublon n’a été ajouté. Utilisez une autre adresse fictive pour ce nouveau dépôt.",
    );
  return {
    ...state,
    candidates: state.candidates.some((c) => c.id === candidate.id)
      ? state.candidates.map((c) => (c.id === candidate.id ? candidate : c))
      : [...state.candidates, candidate],
  };
}
export const sourceLabel = (source: Candidate["source"]) =>
  source === "CV importé par le Conseiller"
    ? source
    : source === "CV déposé"
      ? "CV candidat"
      : source === "Collecte démo"
        ? "Collecte web simulée"
        : "Profil de démonstration historique";
export const profileStatus = (candidate: Candidate) =>
  candidate.importMode === "pdf-text" &&
  !candidate.careerEvents?.some((event) => event.start)
    ? "Brut"
    : (candidate.processingStatus ?? "Normalisé");
