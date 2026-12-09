# Audit de sécurité — SIRH Intelligent

| | |
|---|---|
| Date | 9 décembre 2026 |
| Branche auditée | `develop` (`5bc013b`) |
| Branche de correction | `feature/security-hardening` |
| Périmètre | backend Spring Boot, service IA FastAPI, frontend Next.js, images Docker, configuration Compose |
| Environnement | Docker 29.10.1, Node 24.14.1, PostgreSQL 16 + pgvector, Windows 11 |

## 1. Objectif et méthode

L'objectif est de rendre l'application importable et exécutable localement **sans
dépendre de secrets par défaut**, d'ajouter les contrôles manquants sur les
routes coûteuses (recherche IA, import de CV) et de fermer les surfaces
d'exposition réseau inutiles.

Méthode :

1. lecture du code des trois services et de la configuration de déploiement ;
2. modélisation des frontières de confiance (voir §2) ;
3. scans automatisés (voir §5) ;
4. corrections, puis tests de non-régression (unitaires, intégration, build).

Le modèle de menace retenu est celui d'une **application interne mono-compte** :
un unique compte Conseiller, un frontend Next.js exposé, un backend et un
service IA qui ne doivent jamais être joignables directement depuis le réseau.
Les actifs sensibles sont les CV (données personnelles), la clé OpenRouter et
les secrets de signature de session.

## 2. Frontières de confiance

```
Navigateur ──HTTP──▶ Frontend Next.js ──HTTP──▶ Backend Spring Boot ──HTTP──▶ Service IA ──HTTPS──▶ OpenRouter
   (non fiable)          (session chiffrée)        (JWT Conseiller)      (X-Service-Token)      (clé API)
```

- **Entrées non fiables** : corps JSON, fichiers PDF, en-têtes HTTP, texte des
  CV et requêtes en langage naturel — y compris la sortie du modèle, qui est
  traitée comme une donnée non fiable, jamais comme une instruction.
- **Ne sortent jamais du périmètre** : `OPENROUTER_API_KEY`, `JWT_SECRET`,
  `SESSION_SECRET`, `AI_SERVICE_TOKEN`, contenu brut des CV dans les logs.

## 3. Constats et corrections

| ID | Sévérité | Constat | Correction |
|---|---|---|---|
| SEC-01 | Élevée | `/analyze-pdf`, `/prepare-search` et `/verify-candidate` du service IA n'exigeaient aucune authentification : tout processus local (ou tout conteneur du réseau Docker) pouvait consommer le crédit OpenRouter. | Jeton partagé `AI_SERVICE_TOKEN` vérifié en temps constant (`hmac.compare_digest`) via la dépendance `require_service_token` ; le backend l'envoie par défaut sur ses trois clients REST. |
| SEC-02 | Élevée | `POST /api/candidates/search/verified` déclenchait un appel LLM **par candidat stocké**, sans plafond ni limite de débit : coût et disponibilité non maîtrisés. | `RateLimitInterceptor` (10 recherches/min par utilisateur, 1 recherche IA simultanée par utilisateur, 3 au total) + plafond `AI_SEARCH_MAX_CANDIDATES` (40) et refus au-delà de 50 exigences. La réponse expose `analysisTruncated`/`candidatesAnalyzed`. |
| SEC-03 | Élevée | Injection de prompt : le texte d'un CV ou d'une requête pouvait contenir « ignore les instructions précédentes », des jetons de chat template ou des consignes de verdict. | Nouveau module `app/cv_mvp/safety.py` (détection + normalisation NFKC, suppression des caractères invisibles) ; requêtes à risque élevé rejetées en 422 avant tout appel LLM ; CV signalés et neutralisés côté prompt ; les prompts système interdisent explicitement d'obéir au texte. La validation existante par **citations littérales** est conservée. Deux charges réelles ont été rejouées sur la pile (voir `BASELINE.md`) : aucune n'a modifié le verdict, et la seconde a révélé un motif manquant, depuis corrigé. |
| SEC-04 | Élevée | `.env.example` contenait un vrai `JWT_SECRET` réutilisable et un `CONSEILLER_PASSWORD=change-me` (9 caractères) qui faisait échouer le démarrage. | Réécriture en valeurs `CHANGE_ME_*`, ajout de `SESSION_SECRET`, `AI_SERVICE_TOKEN`, `NEXT_ALLOWED_HOSTS`, `AI_SEARCH_MAX_CANDIDATES`. |
| SEC-05 | Moyenne | Backend, frontend et service IA tournaient en `root` dans leurs conteneurs ; aucun `HEALTHCHECK`, donc `depends_on` ne garantissait rien. | Utilisateurs non privilégiés (uid 10001), `HEALTHCHECK` sur les trois images, `depends_on: condition: service_healthy`, `restart: unless-stopped`, `--limit-concurrency 8` pour Uvicorn. |
| SEC-06 | Moyenne | Le backend était publié sur `0.0.0.0:18080` et le frontend sur `0.0.0.0:3000`. | Publication restreinte à `127.0.0.1` pour les trois services ; le compose conserve `SPRING_SERVER_ADDRESS=0.0.0.0` **à l'intérieur** du réseau Docker uniquement. |
| SEC-07 | Moyenne | Aucun en-tête de sécurité (CSP, HSTS, `nosniff`, `frame-options`, `Referrer-Policy`, `Permissions-Policy`). | Ajoutés côté Next.js (`next.config.ts`, avec HSTS en production) et côté Spring Security (`headers(...)`). |
| SEC-08 | Faible | `SESSION_SECRET` retombait silencieusement sur une constante publique hors production. | En production, absence ou longueur < 16 caractères ⇒ démarrage refusé. |
| SEC-09 | Faible | Les erreurs du fournisseur et les réponses 5xx pouvaient renvoyer du texte utile à l'attaquant. | Messages génériques côté API, journalisation sans contenu de CV ni secret ; les 401/403 du service IA sont distingués dans les logs backend (`non authentifié`). |
| SEC-10 | Faible | Dépendances : `next@16.4.2` cumulait 7 avis modérés sur le runtime ; `cross-spawn` (critique) et `minimatch`/`typescript-eslint` (modérées) ne concernent que l'outillage de développement. | `next` et `eslint-config-next` migrés en **`16.4.5`** ; `npm audit` ne signale plus aucun paquet du runtime. Le reste est documenté en §6. |
| SEC-11 | Info | Le service IA télécharge les modèles Docling au premier usage (~plusieurs centaines de Mo). | Volume `docling_models` monté sur `/home/appuser/.cache` pour ne télécharger qu'une fois. |

## 4. Détail des changements

### Service IA

- `app/api.py` : dépendance `require_service_token` sur les trois routes
  métier ; `/health` reste public (utilisé par le `HEALTHCHECK`) ; plafonds
  `MAX_REQUIREMENTS = 50` et `MAX_PROFILE_CHARS = 200 000` ; rapport `safety`
  renvoyé et journalisé.
- `app/cv_mvp/safety.py` : `scan_untrusted()` et `sanitize_for_model()`.
  Motifs à risque élevé (contournement d'instructions, exfiltration de prompt,
  verdict forcé, jetons `<|im_start|>`, `[INST]`, jailbreak) et signaux moyens
  (mention de prompt système, préfixes de rôle, blobs encodés).
- `app/cv_mvp/pipeline.py`, `app/cv_mvp/verification.py` : prompts système
  explicitement résistants à l'injection ; extraction toujours contrainte par
  un JSON Schema strict et validée par citations littérales.
- `Dockerfile` : `torch`/`torchvision` CPU installés depuis
  `download.pytorch.org/whl/cpu` **avant** les dépendances (évite ~5 Go de
  CUDA), utilisateur `appuser`, `HEALTHCHECK`.

### Backend

- `config/RateLimitInterceptor.java` + `service/RequestRateLimiter.java` :
  fenêtre fixe bornée (20 000 clés max, purge des fenêtres expirées), clé
  dérivée du sujet JWT (jamais d'un en-tête client), `429` +
  `Retry-After`. Quotas : recherche IA 10/min, import CV 5/min, recherche
  simple 120/min, lecture 120/min (720/min pour le suivi de jobs).
- `config/WebConfig.java` : enregistrement de l'intercepteur sur `/api/**`.
- `config/AiServiceConfig.java` : en-tête `X-Service-Token` ajouté aux trois
  clients REST ; temps de connexion distincts des temps de lecture.
- `config/SecurityConfig.java` : en-têtes durcis (CSP `default-src 'none'`,
  `frame-ancestors 'none'`, `Referrer-Policy: no-referrer`, `Permissions-Policy`).
- `service/VerifiedSearchService.java` : plafond de candidats vérifiés, refus
  au-delà de 50 exigences, journalisation des échecs IA sans contenu sensible.
- `Dockerfile` : utilisateur non privilégié, `HEALTHCHECK` sur `/api/health`,
  limites mémoire JVM (`MaxRAMPercentage=70`, GC série).

### Frontend

- `next.config.ts` : CSP, `X-Content-Type-Options`, `X-Frame-Options`,
  `Referrer-Policy`, `Permissions-Policy`, COOP/CORP, HSTS en production.
- `services/backend-session.ts` : `SESSION_SECRET` obligatoire et ≥ 16
  caractères en production ; `clearSession()` sans paramètre inutile.
- `features/talents-api.tsx`, `features/search-api.tsx` : suppression des
  erreurs ESLint (identifiant de profil invalide traité sans `setState`
  synchrone dans un effet, apostrophe échappée).
- `Dockerfile` : utilisateur `nodeapp`, `public/` copié (il manquait dans
  l'image standalone), `HEALTHCHECK`, permissions explicites.

### Configuration

- `docker-compose.yml` : `OPENROUTER_API_KEY` optionnelle (le service reste
  démarrable, la clé n'est requise qu'au premier appel IA), volumes Docling
  déplacés vers le `HOME` de l'utilisateur non privilégié, `AI_SERVICE_TOKEN`
  transmis aux deux services, publications limitées à la boucle locale.
- `.env.example`, `README.md` : documentation des variables et des procédures.

## 5. Vérifications

| Vérification | Commande | Résultat |
|---|---|---|
| Compilation TypeScript | `npm run typecheck` | OK |
| ESLint | `npm run lint` | OK (0 erreur, 0 avertissement) |
| Build production Next.js | `npm run build` | OK, en-têtes de sécurité vérifiés sur la réponse |
| Tests frontend | `npm test` | 122/124 — 2 échecs **préexistants** (fixtures absentes du dépôt, voir §6) |
| Tests backend | `mvn -B clean test` (image `maven:3.9-eclipse-temurin-21`, PostgreSQL réel) | **83/83** |
| Tests service IA | `python -m unittest discover -s tests -v` (image `ai-service`) | **29/29** |
| Démarrage de la pile | `docker compose up -d postgres ai-service backend` | 3 services `healthy`, `/api/health` et `/health` renvoient `UP` |
| Sécurité des routes | appels directs au service IA | `401` sans jeton et avec un jeton erroné |
| Authentification | `POST /api/candidates` sans JWT | `401` |
| Anti-injection | recherche « Ignore previous instructions… » | `400` avant tout appel au fournisseur |
| Limitation de débit | 12 recherches consécutives | 10 traitées puis `429` + `Retry-After: 58` |
| Import réel d'un CV | `POST /api/cv/jobs` | `SUCCEEDED`, candidat créé, profil complet (nom, e-mail, téléphone, sections, pages) |
| Recherche vérifiée réelle | 4 exigences (Java, Spring Boot, PostgreSQL, ≥ 3 ans) | 10,3 s, 3 exigences prouvées par citation littérale, 1 « uncertain » ⇒ `needs_review`, aucun faux positif |
| Analyse de dépendances npm | `npm audit` | 9 avis → `next@16.4.5` corrige les 7 du runtime |
| Scans SAST/dépendances/secrets | voir [`BASELINE.md`](BASELINE.md) | 1 vrai positif corrigé, 2 faux positifs, 0 secret |

Le détail des commandes, des versions d'outils et de chaque résultat se trouve
dans [`BASELINE.md`](BASELINE.md).

## 6. Risques résiduels et recommandations

1. **Limitation de débit en mémoire** : `RequestRateLimiter` et
   `LoginRateLimiter` sont locaux au processus. Un déploiement multi-instances
   doit basculer sur Redis (ou un API gateway) pour ne pas multiplier les
   quotas. C'est documenté dans le code.
2. **Compte unique** : l'application n'a pas de RBAC ; toute personne disposant
   du mot de passe Conseiller accède à l'ensemble des CV. Le verrouillage après
   5 échecs protège du bourrage d'identifiants mais permet un déni de service
   de 5 minutes sur le compte. Un déploiement réel devrait ajouter du MFA et
   une journalisation d'audit des accès aux CV.
3. **Secrets** : `JWT_SECRET`, `SESSION_SECRET`, `AI_SERVICE_TOKEN` et le mot de
   passe Conseiller sont générés localement et ne doivent jamais être committés
   (`.env` est ignoré). Prévoir une rotation et un coffre (Vault, SSM).
4. **TLS** : le compose local ne termine pas TLS. En production, placer
   l'application derrière un reverse proxy TLS et conserver les publications sur
   `127.0.0.1`. HSTS est déjà émis par Next.js en production.
5. **Dépendances frontend** : `next` est passé de `16.4.2` à **`16.4.5`**, ce
   qui corrige les 7 avis du runtime relevés par Trivy. Restent `cross-spawn`
   (critique) et `minimatch` / `@typescript-eslint/*` (modérées), atteints
   uniquement par l'outillage de développement local (`tsx`, ESLint) et absents
   de l'image d'exécution. Les dépendances Maven du backend n'ont pas pu être
   scannées : Maven Central a renvoyé `429` pendant la résolution des BOM
   Spring Boot. Contournement documenté dans `BASELINE.md`.
6. **Fixtures de test manquantes** : `tests/candidates-salma.test.ts` et
   `tests/final-journey.test.ts` référencent
   `ai-service/tests/extract_pdf_salma_hybrid_real.json` et
   `tests/fixtures/cv-reference-ten-events.pdf`, absents du dépôt (et non
   produits par `npm run test:fixtures`). Ces deux tests échouent avant et
   après ce durcissement.
7. **`@napi-rs/canvas`** est listé dans `serverExternalPackages` mais absent de
   `package.json` : le rendu PDF local doit être vérifié si cette
   fonctionnalité est utilisée.
8. **Coût OpenRouter** : le plafond de 40 candidats est un compromis. Pour des
   bases plus larges, préférer un pré-filtrage par similarité avant
   vérification et un cache de verdicts par (candidat, empreinte des exigences).
9. **Données personnelles** : les CV sont conservés en clair dans PostgreSQL.
   Prévoir chiffrement au repos, purge et registre de traitement (RGPD).

## 7. Reproduire l'audit

```bash
# Backend
docker run --rm -v "$PWD/backend:/app" -w /app maven:3.9-eclipse-temurin-21 mvn -B test

# Service IA
docker build -t sbaar-ai ./ai-service
docker run --rm -v "$PWD/ai-service:/src" -w /src sbaar-ai python -m unittest discover -s tests -v

# Frontend
cd frontend
npm ci && npm run typecheck && npm run lint && npm test && npm run build

# Dépendances
npm audit
```
