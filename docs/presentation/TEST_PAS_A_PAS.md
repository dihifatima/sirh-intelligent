# Test pas à pas de la pile conteneurisée

Objectif : vérifier **les quatre services en conteneurs** (Postgres, IA, backend,
frontend) et disposer, pour chaque étape, de la phrase à dire aux collègues.

Durée : ~15 minutes. Aucun crédit Apify ni OpenRouter n'est consommé (sauf
l'étape 8 si vous lancez volontairement une extraction).

---

## 0. Avant de commencer

```powershell
cd C:\Users\destock\project\sbaar
docker compose ps
```

Attendu : `sbaar-postgres-1`, `sbaar-ai-service-1`, `sbaar-backend-1`,
`sbaar-frontend-1` tous `(healthy)`.

> **À dire** : « les quatre services tournent en conteneurs, pas seulement le
> backend : le frontend est servi par l'image de production Next.js, pas par le
> serveur de développement. »

---

## 1. Construire et démarrer le frontend (une seule fois)

```powershell
docker compose build frontend      # ~15 min la première fois (npm ci + build)
docker compose up -d frontend
docker compose ps frontend
```

Attendu : `sbaar-frontend-1 ... (healthy)`.

> **À dire** : « l'image est multi-étapes : une étape `npm ci` + `next build`,
> puis une image finale `node:22-slim` avec seulement le serveur standalone,
> lancée sous un utilisateur non privilégié, avec un `HEALTHCHECK`. »

Si le service reste `starting` plus d'une minute :

```powershell
docker compose logs --tail 40 frontend
```

---

## 2. Vérifier que chaque service répond

```powershell
curl.exe -s http://127.0.0.1:18080/api/health          # backend
curl.exe -s http://127.0.0.1:8000/health               # service IA
curl.exe -s -o NUL -w "%{http_code}`n" http://127.0.0.1:3000/connexion
```

Attendu : `{"status":"UP"}` deux fois, puis `200`.

> **À dire** : « le backend et le service IA ne sont publiés que sur 127.0.0.1 :
> ils ne sont pas joignables depuis le réseau local, seul le frontend l'est. »

---

## 3. Vérifier les frontières de sécurité (terminal)

```powershell
# service IA sans jeton -> 401
'{"query":"java"}' | Set-Content "$env:TEMP\q.json" -NoNewline
curl.exe -s -o NUL -w "IA sans jeton : %{http_code}`n" -X POST `
  -H "Content-Type: application/json" --data-binary "@$env:TEMP\q.json" `
  http://127.0.0.1:8000/prepare-search

# backend sans JWT -> 401
curl.exe -s -o NUL -w "backend sans JWT : %{http_code}`n" http://127.0.0.1:18080/api/candidates
```

Attendu : `401` et `401`.

> **À dire** : « avant, ces deux appels répondaient 200 et consommaient du
> crédit OpenRouter. C'est la faille la plus concrète qu'on ait corrigée. »

---

## 4. Se connecter (navigateur)

Ouvrir `http://127.0.0.1:3000/connexion`, se connecter avec le compte Conseiller.

Attendu : redirection vers `/app` (tableau de bord) et menu latéral visible.

> **À dire** : « la session est un cookie chiffré AES-GCM, `HttpOnly`, avec un
> jeton CSRF séparé ; le mot de passe n'est jamais stocké côté navigateur. »

---

## 5. Tableau de bord — annoncer la limite

Ouvrir `/app`.

Attendu : cartes de synthèse, activité récente.

> **À dire** : « ces indicateurs tournent encore sur le jeu de démonstration
> local, pas sur la base Postgres. C'est le prochain chantier d'intégration ; je
> préfère le dire que le laisser découvrir. »

---

## 6. Base de talents — les vraies données

Ouvrir `/app/talents`.

Attendu : **28 candidats** (3 CV de test + 25 profils LinkedIn importés),
pagination, recherche par nom/ville.

> **À dire** : « ce sont de vraies lignes Postgres. Chaque fiche garde la
> provenance : profils issus du fournisseur, CV importés manuellement, CV de
> test. »

---

## 7. Fiche candidat — la preuve

Cliquer sur un profil importé.

Attendu : identité, ville (`Casablanca`, `Casablanca-Settat`…), **lien
« Profil LinkedIn »**, mention « Contact non disponible » quand aucun email
n'est connu, et les sections d'expérience.

> **À dire** : « on n'invente jamais un contact : il vient du candidat ou il
> n'existe pas. Le recruteur contacte via LinkedIn. Chaque section d'expérience
> est conservée avec ses dates et son texte, ce qui permet la vérification par
> citation. »

---

## 8. Enrichir depuis LinkedIn — sans dépenser

Ouvrir `/app/enrichir`.

Attendu : formulaire (requête, localisation, nombre de profils), rappel du coût
(0,10 $ par page + 0,004 $ par profil), et l'historique des extractions avec
les coûts réels.

> **À dire** : « l'écran existe, l'API aussi, et l'historique montre les vrais
> coûts. Je ne relance pas d'extraction maintenant : le plan gratuit autorise
> 10 exécutions au total, il en reste 6, et elles sont réservées à la
> démonstration. »

Optionnel, pour montrer le rejet sans dépenser : `POST /api/enrichment/runs`
avec un nombre de profils hors bornes → `400`.

---

## 9. Recherche vérifiée — le point fort

Ouvrir `/app/recherche`, saisir :
`Developpeuse Java avec experience Spring Boot et PostgreSQL`

Attendu : résultats avec, pour chaque exigence, un statut et des **citations
littérales** du CV.

> **À dire** : « le système ne dit pas “ce candidat est bon” : il cite la
> phrase du CV qui prouve chaque exigence. Si une exigence n'est pas prouvée,
> elle reste incertaine. Et si un profil est inexploitable, il est isolé en
> `verification_failed` au lieu de faire échouer toute la recherche. »

---

## 10. Preuves automatisées (terminal)

```powershell
# 112 tests backend, 83,9 % de couverture lignes
$pw = ((Get-Content .env | ? { $_ -match '^POSTGRES_PASSWORD=' }) -replace '^POSTGRES_PASSWORD=','').Trim()
docker run --rm --network sbaar_default -v "${PWD}\backend:/app" `
  -e "POSTGRES_PASSWORD=$pw" -w /app sbaar-backend-build `
  mvn -B clean test jacoco:report

# 30 tests service IA
docker compose run --rm -T -e AI_SERVICE_TOKEN= `
  -v "${PWD}/ai-service:/src" -w /src ai-service python -m unittest discover -s tests
```

La base `sirh_candidates_test` doit exister dans le conteneur Postgres
(`CREATE DATABASE sirh_candidates_test`), sinon les tests d'intégration
échouent au chargement du contexte Spring.

> **À dire** : « 112 tests backend et 30 côté IA, tous verts ; la CI GitHub est
> verte aussi depuis qu'on n'attend plus le quality gate SonarCloud sur une
> branche de travail — leur plan ne l'autorise que sur `main`. »

---

## 11. Ce qu'on dit, ce qu'on ne dit pas

| Sujet | Formulation honnête |
|---|---|
| Enrichissement LinkedIn | « On interroge un fournisseur professionnel ; on ne scrape pas LinkedIn nous-mêmes. » |
| Contacts | « Les emails ne sont pas collectés ; le contact passe par LinkedIn. » |
| Prompt injection | « Deux charges testées, aucun contournement ; le filtre a été renforcé après un test qui l'avait mis en défaut. » |
| Tableau de bord | « Encore sur données de démonstration. » |
| Dépôt public de CV | « Maquette locale ; l'envoi renvoie 404 en mode API, c'est le prochain branchement. » |
| Coverage | « 83,9 % des lignes côté backend ; 66 % des branches, c'est là qu'il reste du travail. » |
| Génération de CV PDF | « Prévue, pas encore implémentée. » |

---

## 12. Résumé oral, un changement = une phrase

| Changement | La phrase à dire |
|---|---|
| `.env.example` | « Le projet ne démarrait pas : le mot de passe d'exemple faisait 9 caractères alors que le backend en exige 12. » |
| Jeton du service IA | « Le service IA répondait à n'importe qui sur le port 8000 ; il exige maintenant un jeton partagé. » |
| Quotas | « Une recherche déclenchait un appel LLM par CV en base ; on plafonne à 10 recherches par minute et 40 profils. » |
| Injection | « Les consignes cachées dans un CV ou une requête sont détectées et rejetées avant l'appel au modèle. » |
| En-têtes | « CSP, `nosniff`, `DENY`, `no-referrer`, HSTS : le navigateur n'exécute plus de script tiers. » |
| Session | « Le cookie de session est chiffré avec un secret obligatoire, et le tag GCM est borné à 16 octets. » |
| Conteneurs | « Les trois images tournent en utilisateur non privilégié, avec des healthchecks, et n'écoutent qu'en boucle locale. » |
| Image IA | « On installe PyTorch en version CPU : 5 Go de CUDA en moins. » |
| `next` 16.4.5 | « Sept avis de sécurité corrigés côté runtime ; il reste des avis dans l'outillage de développement. » |
| Enrichissement | « Une recherche dans l'app interroge un fournisseur, qui renvoie des profils complets ; on les indexe sans appeler de LLM. » |
| Fiabilité | « Un profil dont la citation n'est pas littérale est isolé, il ne fait plus échouer toute la recherche. » |
| CI | « Le job SonarCloud échouait sur une restriction de plan, pas sur notre code : l'attente du gate est maintenant limitée à `main`. » |
