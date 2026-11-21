import type { Candidate, Collection, Source } from "@/lib/types";
import { today, uid } from "@/lib/utils";
import { seedCandidates } from "@/lib/seed";
export const simulateDelay = (ms = 300) =>
  new Promise<void>((resolve) => setTimeout(resolve, ms));
export function simulateExtraction(profile: Candidate): Candidate {
  // No PDF parsing: keep the current profile, including the user's corrections.
  return structuredClone(profile);
}
export function simulateCollection(
  source: Source,
  candidates: Candidate[],
): { records: Collection[]; candidates: Candidate[] } {
  const date = today();
  const known = candidates.find((c) => c.email === "rayan.demo@example.com");
  const fresh: Candidate = {
    ...structuredClone(seedCandidates[1]),
    id: uid(),
    name: "Rayan El Fassi",
    email: "rayan.demo@example.com",
    city: "Marrakech",
    title: "Développeur Frontend",
    years: 4,
    source: "Collecte démo",
    sourceUrl: `${source.url.replace(/\/$/, "")}/rayan-demo`,
    updatedAt: date,
    ingestedAt: date,
    processingStatus: "Normalisé",
  };
  const records: Collection[] = [
    {
      id: uid(),
      sourceId: source.id,
      name: "Rayan El Fassi",
      date,
      status: known ? "Doublon potentiel" : "Normalisé",
      detail: known
        ? "Adresse e-mail déjà présente. Aucun profil ajouté."
        : "Profil fictif normalisé et ajouté à la base.",
      candidateId: known?.id ?? fresh.id,
    },
    {
      id: uid(),
      sourceId: source.id,
      name: "Profil en attente",
      date,
      status: "Brut",
      detail: "Données fictives en attente de normalisation.",
    },
    {
      id: uid(),
      sourceId: source.id,
      name: "Page incomplète",
      date,
      status: "Erreur",
      detail: "Simulation : compétences absentes du profil source.",
    },
  ];
  return { records, candidates: known ? [] : [fresh] };
}
