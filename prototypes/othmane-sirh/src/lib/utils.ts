export const normalize = (value: string) =>
  value
    .normalize("NFD")
    .replace(/[\u0300-\u036f]/g, "")
    .toLowerCase()
    .trim();
export const uid = () => crypto.randomUUID();
export const today = () => new Date().toISOString();
export const formatDateTime = (value: string) =>
  new Intl.DateTimeFormat("fr-MA", {
    dateStyle: "medium",
    timeStyle: "short",
    timeZone: "Africa/Casablanca",
  }).format(new Date(value));
export const formatDate = (value: string, long = false) =>
  new Intl.DateTimeFormat("fr-MA", {
    day: "numeric",
    month: long ? "long" : "short",
    ...(long ? { year: "numeric" } : {}),
    timeZone: "Africa/Casablanca",
  }).format(new Date(value));
export const initials = (name: string) =>
  name
    .split(" ")
    .filter(Boolean)
    .map((p) => p[0])
    .slice(0, 2)
    .join("");
export const parseSkills = (value: string) => [
  ...new Set(
    value
      .split(",")
      .map((v) => v.trim())
      .filter(Boolean),
  ),
];
export const roleLabels = {
  recruteur: "Recruteur",
  candidat: "Candidat",
  conseiller: "Conseiller",
  administrateur: "Administrateur",
};
export const demoNames = {
  recruteur: "Youssef Benali",
  candidat: "Salma Boussoufa",
  conseiller: "Nadia Amrani",
  administrateur: "Othmane Alami",
};
