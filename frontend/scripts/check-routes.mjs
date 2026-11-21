const base = process.env.TEST_BASE_URL ?? "http://127.0.0.1:3000";
const routes = [
  "/",
  "/connexion",
  "/deposer-cv",
  "/depot-confirme",
  "/app",
  "/app/importer-cv",
  "/app/recherche",
  "/app/talents",
  "/app/talents/talent-1",
  "/app/recherches",
  "/app/collectes",
  "/app/parametres",
];
const redirects = {
  "/inscription": "/deposer-cv",
  "/candidat": "/",
  "/candidat/cv": "/deposer-cv",
  "/candidat/profil": "/deposer-cv",
  "/candidat/candidatures": "/",
  "/recruteur": "/app",
  "/recruteur/offres/offre-1": "/app",
  "/recruteur/candidatures": "/app",
  "/conseiller": "/app",
  "/conseiller/rapprochements": "/app",
  "/administrateur": "/app",
  "/administrateur/roles": "/app",
  "/administrateur/utilisateurs": "/app",
  "/administrateur/sources": "/app/collectes",
  "/administrateur/collectes": "/app/collectes",
  "/recruteur/recherche?q=React": "/app/recherche?q=React",
};
let failures = 0;
let count = 0;
function result(valid, message) {
  count++;
  if (!valid) failures++;
  console.log(`${valid ? "PASS" : "FAIL"} ${message}`);
}
for (const path of routes) {
  try {
    const response = await fetch(base + path);
    const html = await response.text();
    result(
      response.status === 200 &&
        html.includes('lang="fr"') &&
        !html.includes("NEXT_HTTP_ERROR_FALLBACK;404"),
      `${response.status} ${path}`,
    );
  } catch (error) {
    result(false, `${path}: ${error.message}`);
  }
}
for (const [path, destination] of Object.entries(redirects)) {
  const response = await fetch(base + path, { redirect: "manual" });
  const html = await response.text();
  const location = response.headers.get("location");
  result(
    ([307, 308].includes(response.status) && location === destination) ||
      html.includes(`NEXT_REDIRECT;replace;${destination};307;`),
    `redirection ${path} → ${destination}`,
  );
}
for (const path of [
  "/inconnu",
  "/app/offres",
  "/app/candidatures",
  "/app/roles",
  "/app/profil",
  "/app/talents/talent-1/invalide",
]) {
  const response = await fetch(base + path);
  const html = await response.text();
  result(
    response.status === 404 || html.includes("NEXT_HTTP_ERROR_FALLBACK;404"),
    `404 ${path}`,
  );
}
console.log(`\n${count} routes contrôlées · ${failures} échec(s).`);
process.exitCode = failures ? 1 : 0;
