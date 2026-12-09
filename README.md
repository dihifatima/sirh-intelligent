# SIRH Intelligent

Recherche de compétences et matching candidats–postes explicable.
Projet collaboratif DevOps — EMSI 2026-2027.

## Architecture

| Dossier | Contenu |
|---|---|
| `backend/` | API Spring Boot (Java 21) |
| `frontend/` | React / TypeScript |
| `ai-service/` | FastAPI + Docling + OpenRouter CV analysis |
| `backend/src/main/resources/db/migration/` | Schéma candidats et passages pgvector |
| `database/` | Scripts PostgreSQL + pgvector |
| `devops/` | Monitoring, MLflow, scripts |
| `docs/` | Documentation |

## Workflow Git

- `main` : version stable
- `develop` : intégration de l'équipe
- `feature/SCRUM-xx-nom` : une branche par tâche, créée depuis `develop`
- Pas de push direct sur `main` ou `develop` : toujours une Pull Request avec 1 review.
- Commits : `feat:`, `fix:`, `chore:`, `docs:`

## Lancer le projet

```bash
cp .env.example .env
# Renseigner au minimum POSTGRES_PASSWORD, JWT_SECRET, CONSEILLER_PASSWORD,
# SESSION_SECRET, AI_SERVICE_TOKEN et OPENROUTER_API_KEY (voir .env.example).
docker compose up --build
```

Les secrets peuvent être générés avec `openssl rand -base64 48`.

### Développement du frontend en local

```bash
cd frontend
npm ci
npm run dev          # http://127.0.0.1:3000
```

`frontend/.env.local` doit définir `SPRING_BOOT_URL`, `SESSION_SECRET` et
`NEXT_ALLOWED_HOSTS`. Les API du backend et du service IA ne sont exposées que
sur l'interface de bouclage (`127.0.0.1`).

### Premier CV analysé : téléchargement des modèles

Le service IA télécharge les modèles Docling au premier CV (environ 1 Go,
conservés dans le volume `docling_models`). Sur une connexion lente, cette
première analyse peut dépasser `AI_SERVICE_CV_TIMEOUT_MS` (10 min) et le job
échoue avec « Délai d'extraction FastAPI dépassé ». Relancer l'import une fois
les modèles en cache suffit ; sinon augmenter `AI_SERVICE_CV_TIMEOUT_MS`.

### Variables de sécurité

| Variable | Rôle | Défaut |
|---|---|---|
| `JWT_SECRET` | Clé HMAC des jetons Conseiller (32 octets minimum) | requis |
| `SESSION_SECRET` | Chiffrement AES-GCM du cookie de session Next.js (16 caractères minimum) | requis en production |
| `AI_SERVICE_TOKEN` | Jeton partagé backend → service IA (`X-Service-Token`) | vide (dev uniquement) |
| `NEXT_ALLOWED_HOSTS` | Hôtes acceptés par le frontend (protection contre le Host header) | `localhost:3000,127.0.0.1:3000` |
| `AI_SEARCH_MAX_CANDIDATES` | Nombre maximal de CV vérifiés par recherche IA | `40` |
| `RATE_LIMIT_*` | Quotas des routes coûteuses (voir `application.properties`) | voir fichier |

Le détail du durcissement, les scans et les risques résiduels sont décrits dans
[`docs/security/AUDIT_REPORT.md`](docs/security/AUDIT_REPORT.md).