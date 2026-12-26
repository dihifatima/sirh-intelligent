# Recherche intelligente

```mermaid
flowchart TD
    A[Demande recruteur FR ou EN] --> B[Parsing Pydantic et règles]
    B -->|ambiguïté importante| C[NEEDS_CLARIFICATION]
    B --> D[Critères SQL et compteurs]
    D -->|aucun admissible| E[Explication et arrêt]
    D --> F[Cosinus profil et expériences, FTS, HyDE optionnel]
    F --> G[RRF et présélection]
    G --> H[Preuves du CV et reranking]
    H --> I[Décision et candidats proches]
    I --> J[Action du conseiller]
```

La route publique demeure `POST /api/candidates/search/verified`. La version historique reste accessible via `POST /api/candidates/search/verified/legacy`. L’API V2 accepte une phrase ou une offre jusqu’à 12 000 caractères. Expérience sans qualificatif signifie expérience professionnelle. Les stages sont inclus dans l’union lors d’une demande explicite. Une demande d’années par compétence devient compétence requise et durée professionnelle globale, avec une notification dans les résultats. Une langue sans niveau peut passer le filtre de présence.

Les valeurs SQL sont `MET`, `MISSING` et `UNVERIFIED`. `AI_V2_INCLUDE_UNVERIFIED` pilote la présence des cas indéterminés dans la recherche. Les préférences restent exclues de l’éligibilité. Chaque filtre expose avant, après, éliminés et inconnus dans l’ordre d’application. Sans candidat éligible, Spring répond avant la génération des vecteurs, avec le critère ayant le plus réduit le résultat si disponible.

La réponse ajoute `decision`, `structuredQuery`, `filters`, `notices`, `searchId` et le nombre de profils historiques restant à indexer. Les profils les plus proches sont présentés dans le groupe des profils à vérifier ou écartés. Le résultat filtré peut être vide.

Les actions explicites `SHORTLIST` et `REJECT` sont envoyées à `POST /api/candidates/search/verified/{searchId}/actions`, avec `candidateId` et `action`. Un rejet exige aussi `reasonCode` parmi `REQUIREMENTS`, `RELEVANCE` et `AVAILABILITY`. Les actions enregistrent les identifiants et la catégorie de décision. L’exploitation pour une évaluation repose sur un export pseudonymisé contrôlé.
