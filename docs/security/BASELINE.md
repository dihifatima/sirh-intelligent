# Baseline des scans — 9 décembre 2026

Relevé des outils exécutés sur la branche `feature/security-hardening`
(base `develop` @ `5bc013b`). Les scans sont reproductibles avec les commandes
indiquées ; aucun secret réel n'est présent dans les fichiers suivis par Git.

## Semgrep (SAST)

```bash
semgrep --config=p/default --metrics=off \
  backend/src ai-service/app frontend/src
```

| Métrique | Valeur |
|---|---|
| Règles | 570 (`p/default`) |
| Fichiers analysés | 141 |
| Résultats | 3 |

| Règle | Fichier | Verdict |
|---|---|---|
| `gcm-no-tag-length` | `frontend/src/services/backend-session.ts` | **Corrigé** : `authTagLength: 16` sur `createCipheriv`/`createDecipheriv`. |
| `detect-non-literal-regexp` | `frontend/src/services/cv-structure.ts` | Faux positif : la valeur interpolée est échappée par `escapeRegex()` et provient d'une liste statique. |
| `detect-non-literal-regexp` | `frontend/src/services/matching.ts` | Faux positif : `term` est échappé (`[.*+?^${}()|[\]\\]` → `\\$&`) avant construction. |

## Bandit (Python)

```bash
bandit -r ai-service/app -f txt -q
```

0 résultat.

## pip-audit (dépendances Python)

```bash
pip-audit -r ai-service/requirements.txt --progress-spinner off
```

0 vulnérabilité connue sur l'arbre résolu complet (117 paquets, dont
`docling 2.157.0`, `torch 2.15.0`, `transformers 5.27.0`, `fastapi 0.166.0`).

## npm audit (dépendances Node)

```bash
cd frontend && npm audit
```

Après migration de `next` vers `16.4.5`, il reste 8 avis (1 critique, 7
modérés), tous confinés à l'outillage de développement — aucun paquet du
runtime n'est concerné.

| Sévérité | Paquet | Portée | État |
|---|---|---|---|
| Critique | `cross-spawn` | Outillage de développement (`tsx`, ESLint) — absent de l'image d'exécution | Non exploitable en production |
| Modérée ×7 | `minimatch`, `@typescript-eslint/*`, `typescript-eslint` | Développement | Non exploitable en production |
| ~~Modérée ×7~~ | ~~`next@16.4.2`~~ | Runtime | **Corrigé** : `next@16.4.5` |

## Trivy

```bash
# Configuration (Dockerfiles)
trivy config --skip-dirs node_modules --skip-dirs .git --skip-dirs target .

# Vulnérabilités applicatives
trivy fs --scanners vuln ./ai-service
trivy fs --scanners vuln ./frontend
```

| Cible | Vulnérabilités | Misconfigurations |
|---|---|---|
| `ai-service/Dockerfile`, `backend/Dockerfile`, `frontend/Dockerfile` | — | 0 |
| `ai-service` (requirements) | 0 | — |
| `frontend` (package-lock) | 7 modérées (`next@16.4.2` → corrigé en `16.4.5`) | — |

## Détection de secrets

```bash
semgrep --config=p/secrets --metrics=off .
```

44 règles sur les 198 fichiers suivis par Git : **0 résultat**. Semgrep ne
parcourt que les fichiers versionnés, ce qui écarte mécaniquement `.env` et
`frontend/.env.local` (ignorés) ; `.env.example` ne contient que des
`CHANGE_ME_*`. Le scan `trivy fs --scanners secret` n'a pas pu aboutir
(téléchargement du bundle de règles bloqué) et a été remplacé par ce contrôle.

**Limite connue** : le scan des dépendances Maven du backend
(`trivy fs .`) échoue car Maven Central renvoie `429 Too Many Requests`
pendant la résolution des BOM Spring Boot. Contournement :

```bash
cd backend && mvn -B dependency:resolve   # remplit ~/.m2
trivy fs --java-db-repository ... .       # relancer avec le cache local
```

Spring Boot est en `3.5.7` (ligne supportée) ; les avis Maven seront couverts au
prochain scan, une fois le cache `~/.m2` disponible.

## Tests automatisés

| Suite | Commande | Résultat |
|---|---|---|
| Backend (JUnit + base PostgreSQL réelle) | `mvn -B clean test` | **83/83** |
| Service IA (unittest) | `python -m unittest discover -s tests -v` | **29/29** |
| Frontend (node:test) | `npm test` | 122/124 (2 fixtures absentes du dépôt) |
| Build production | `npm run build` | OK |

## Vérifications manuelles sur la pile réelle

| Contrôle | Résultat |
|---|---|
| `GET /api/health`, `GET /health` (IA) | `{"status":"UP"}` |
| `POST /api/candidates` sans JWT | `401` |
| `POST :8000/prepare-search` sans `X-Service-Token` | `401` |
| `POST :8000/prepare-search` avec jeton erroné | `401` |
| `POST :8000/analyze-pdf` sans jeton | `401` |
| En-têtes frontend (build production) | CSP, `nosniff`, `DENY`, `no-referrer`, `Permissions-Policy`, COOP/CORP, HSTS |
| En-têtes backend | CSP `default-src 'none'`, `DENY`, `no-referrer`, `Permissions-Policy` |
| 12 recherches consécutives | 10 × `400` (corps invalide) puis `429` + `Retry-After: 58` |
| Requête « Ignore previous instructions… » | `400` « Requête refusée par le filtre de sécurité de l'analyse IA » |
| Import du CV de test | `SUCCEEDED`, candidat `1` créé |
| Recherche vérifiée (4 exigences) | 10,3 s, 3 exigences « satisfied » avec citations littérales, 1 « uncertain » ⇒ `needs_review`, aucun faux positif |
| `POST /api/auth/login` | 200, cookies `sirh_session` (HttpOnly) + `sirh_csrf` |
