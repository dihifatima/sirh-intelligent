import type { CareerEvent } from "../../src/lib/types";
import { newCareerEvent } from "../../src/services/career";
import {
  blankImportDraft,
  type CVImportDraft,
} from "../../src/services/cv-extraction";
export function demoImportDraft(): CVImportDraft {
  const event = (kind: CareerEvent["kind"], values: Partial<CareerEvent>) => ({
    ...newCareerEvent(kind),
    ...values,
  });
  return {
    ...blankImportDraft(),
    name: "Lina Démo",
    title: "Développeuse Frontend",
    email: "lina.demo@example.com",
    city: "Marrakech",
    years: "3",
    availability: "Immédiate",
    contract: "CDI",
    mode: "Hybride",
    bio: "Profil entièrement fictif pour explorer le parcours interactif.",
    skills: ["React", "TypeScript", "CSS"],
    languages: ["Français", "Anglais"],
    events: [
      event("education", {
        title: "Master informatique",
        organization: "Université Exemple",
        start: "2018",
        end: "2021",
        description: "Formation fictive en conception logicielle.",
        skills: ["Algorithmique"],
      }),
      event("internship", {
        title: "Stage développement web",
        organization: "Studio Exemple",
        start: "2021-03",
        end: "2021-08",
        description: "Création d’interfaces accessibles.",
        skills: ["HTML", "CSS"],
      }),
      event("employment", {
        title: "Développeuse Frontend",
        organization: "Entreprise Démo",
        start: "2022-01",
        ongoing: true,
        description:
          "Développement d’applications et collaboration avec les équipes produit.",
        skills: ["React", "TypeScript"],
      }),
      event("certification", {
        title: "Accessibilité web",
        organization: "Académie Démo",
        start: "2023",
        description: "Certification fictive, sans valeur officielle.",
        skills: ["Accessibilité"],
      }),
      event("project", {
        title: "Bibliothèque de composants",
        start: "2024-02",
        end: "2024-06",
        description: "Système de composants réutilisables.",
        skills: ["React", "CSS"],
      }),
      event("project", {
        title: "Projet personnel sans date",
        description: "Exemple volontairement non daté.",
        skills: ["TypeScript"],
      }),
    ],
  };
}
