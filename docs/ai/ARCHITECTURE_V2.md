# Architecture AI V2

Le navigateur utilise les routes Next.js existantes. Spring Boot authentifie les conseillers, gère les jobs et possède PostgreSQL. FastAPI exécute Docling, la validation Pydantic, les règles Python et les appels OpenRouter. Les modèles restent DeepSeek et Qwen3 Embedding 8B. Les décisions présentent des preuves vérifiables dans le CV et le conseiller choisit la suite.

```mermaid
flowchart LR
    U[Conseiller] --> N[Next.js]
    N --> S[Spring Boot]
    S <--> DB[(PostgreSQL et pgvector)]
    S --> F[FastAPI]
    F --> D[Docling et OCR local]
    F --> O[OpenRouter]
    P[Prometheus] --> F
    G[Grafana] --> P
    E[Évaluation sur données fictives] --> M[MLflow]
```

## Activation

Le réglage par défaut conserve le pipeline historique. Pour un environnement jetable ou une copie vérifiée, ajouter les variables suivantes à l’environnement du backend avant démarrage.

```dotenv
AI_V2_ENABLED=true
AI_V2_FLYWAY_LOCATIONS=classpath:db/migration,classpath:db/ai-v2
AI_V2_BACKFILL_BATCH=0
AI_V2_HYDE_ENABLED=false
AI_V2_INCLUDE_UNVERIFIED=true
```

Lancer `docker compose up --build`. Avant toute activation sur une base réelle, suivre la procédure de [sauvegarde et retour arrière](DATA_MODEL.md). Sans seuil calibré, les dossiers évaluables restent en revue. Le traitement d’anciens CV et HyDE s’activent séparément.

## Modèles et versions

Le manifeste Python porte les versions de pipeline, d’extraction, de parsing et de règles. PostgreSQL stocke ces versions avec les profils, et la version du parsing avec les événements de recherche. Tout changement opérationnel de règles, de taxonomie, de modèle ou de gabarit exige de réviser le manifeste et de vérifier la cohérence avec la version attendue côté Spring.

La [procédure de test](TESTING_GUIDE.md) décrit la validation disponible. Le [rapport d’évaluation](EVALUATION_REPORT.md) contient les résultats pour lesquels une mesure a été exécutée.
