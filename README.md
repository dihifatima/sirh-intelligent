# SIRH Intelligent

Plateforme de recrutement intelligent : extraction structurée de CV PDF, enrichissement de profils LinkedIn et recherche hybride explicable (SQL + recherche sémantique `pgvector` + vérification fondée sur les preuves).

Projet collaboratif DevOps — EMSI 2026-2027.

---

## Fonctionnalités principales

- **Import de CV PDF (`/app/importer-cv`)** : lecture via Docling, extraction structurée V2 avec preuves par bloc, normalisation déterministe (expériences, durées sans double comptage, compétences canoniques, langues CEFR, résidence) et indexation vectorielle (`qwen/qwen3-embedding-8b`, 4096 dimensions).
- **Enrichissement LinkedIn (`/app/enrichir`)** : collecte de profils via Apify (`harvestapi~linkedin-profile-search`), normalisation déterministe directe dans le schéma V2 (sans appel LLM supplémentaire), déduplication automatique et reprise gratuite d'un dataset Apify existant.
- **Recherche hybride V2 (`/app/recherche`)** : compréhension de requêtes en français ou anglais (groupes `ET` / `OU`, préférences, clarification interactive), filtrage SQL sur les faits normalisés, similarité cosinus `pgvector`, fusion RRF et vérification explicable.
- **Base de talents (`/app/talents`)** : annuaire filtrable et fiche candidat détaillée avec origine du profil (`CV PDF` ou `LinkedIn`), lien LinkedIn réel et tiroir des preuves d'extraction.

---

## Architecture du dépôt

| Dossier | Rôle | Stack |
|---|---|---|
| `frontend/` | Interface recruteur | Next.js 16, React 19, TypeScript |
| `backend/` | API métier, auth JWT, SQL hybride, Apify & Flyway (`V1` → `V10`) | Spring Boot 3.5, Java 21 |
| `ai-service/` | Analyse CV PDF, ingestion LinkedIn V2, planification & vérification | Python 3.13, FastAPI, Docling, OpenRouter |
| `database/` | Scripts SQL de diagnostic (`verify_v2_facts.sql`) | PostgreSQL 16 + `pgvector` |
| `docs/` | Documentation technique et architecture | Markdown |

---

## Démarrage rapide avec Docker

### 1. Configurer les variables d'environnement

```bash
cp .env.example .env
```

Renseignez au minimum dans `.env` :
- `POSTGRES_PASSWORD`
- `JWT_SECRET` (32 caractères minimum)
- `CONSEILLER_PASSWORD`
- `OPENROUTER_API_KEY`
- `APIFY_TOKEN` *(optionnel — requis uniquement pour l'enrichissement LinkedIn)*

### 2. Lancer toute la stack

```bash
docker compose up --build
```

### 3. Accéder aux services

| Service | URL |
|---|---|
| Frontend | `http://localhost:3000` |
| Backend API | `http://127.0.0.1:18080` |
| AI Service (Swagger) | `http://127.0.0.1:8000/docs` |
| PostgreSQL | `127.0.0.1:5434` (base `sirh`) |

> **Premier CV analysé :** Docling télécharge ses modèles (~1 Go) au premier import puis les conserve dans les volumes Docker (`docling_models` et `hf_models`).

---

## Lancer en local sans Docker (développement)

Démarrez uniquement PostgreSQL avec Docker :

```bash
docker compose up -d postgres
```

Puis ouvrez 3 terminaux :

1. **AI Service** (`http://127.0.0.1:8000`)
   ```powershell
   cd ai-service
   .\.venv\Scripts\uvicorn.exe app.main:app --host 127.0.0.1 --port 8000
   ```
2. **Backend Spring Boot** (`http://127.0.0.1:18080` — applique automatiquement Flyway jusqu'à `V10`)
   ```powershell
   cd backend
   .\mvnw.cmd spring-boot:run
   ```
3. **Frontend Next.js** (`http://localhost:3000`)
   ```powershell
   cd frontend
   $env:NEXT_PUBLIC_CANDIDATES_MODE="api"
   npm run dev
   ```

---

## Variables d'environnement utiles

| Variable | Requis | Description |
|---|---|---|
| `POSTGRES_PASSWORD` | Oui | Mot de passe PostgreSQL |
| `JWT_SECRET` | Oui | Clé HMAC-SHA256 des jetons JWT (≥ 32 octets) |
| `CONSEILLER_USERNAME` / `CONSEILLER_PASSWORD` | Oui | Identifiants de connexion recruteur |
| `OPENROUTER_API_KEY` | Oui | Clé OpenRouter (DeepSeek V4.1 Flash + Qwen3 Embedding 8B) |
| `APIFY_TOKEN` | Optionnel | Jeton Apify pour `/app/enrichir` |
| `ENRICHMENT_REQUIRE_EMAIL` | Optionnel | `true` par défaut ; mettre `false` pour importer aussi les profils sans e-mail |
| `ENRICHMENT_DAILY_RUNS` | Optionnel | Quota quotidien d'appels Apify (défaut : `5`) |

---

## Workflow Git

- `main` : version stable
- `develop` : branche d'intégration de l'équipe
- `feature/<nom>` : une branche dédiée par évolution, intégrée par Pull Request avec review
- Convention de commits : `feat:`, `fix:`, `chore:`, `docs:`
