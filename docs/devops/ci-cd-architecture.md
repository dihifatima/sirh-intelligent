# Architecture CI/CD - SIRH Intelligent

## Vue d'ensemble

```mermaid
flowchart LR
    A[CODE<br/>feature/SCRUM-xx] -->|Pull Request<br/>vers develop| B

    subgraph CI [CI : un workflow par service]
        direction LR
        B[1. ANALYSE<br/>lint / compilation] --> C[2. TESTING<br/>tests unitaires] --> D[3. SONARQUBE<br/>qualité du code]
    end

    D -->|PR validée + 1 review<br/>merge develop puis main| E

    subgraph CD [CD : commun à tous les services]
        E[4. DEPLOYMENT<br/>build + push images Docker<br/>docker compose up]
    end
```

## Workflows

| Fichier | Service | Déclencheur |
|---|---|---|
| `ci-backend.yml` | Spring Boot | PR sur `backend/**` |
| `ci-frontend.yml` | React / TypeScript | PR sur `frontend/**` |
| `ci-ai-service.yml` | FastAPI | PR sur `ai-service/**` |
| `ci-scraper.yml` | Scraper | PR sur `scraper/**` |
| `cd-deployment.yml` | Tous | Push sur `main` |

## Principe

GitHub Actions n'a pas de mot-clé `stages:` (propre à GitLab CI).
L'ordre des étapes est garanti par `needs:` : un job ne démarre que si le
précédent a réussi. Si une étape échoue, la PR est bloquée.