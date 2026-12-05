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
# Set POSTGRES_PASSWORD, JWT_SECRET, CONSEILLER_PASSWORD and OPENROUTER_API_KEY.
docker compose up --build
```
 docker compose up -d postgres ai-service backend