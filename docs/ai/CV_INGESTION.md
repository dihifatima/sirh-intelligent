# Ingestion des CV

```mermaid
flowchart TD
    A[PDF et SHA-256] --> B[Job persistant par hash et version]
    B --> C[Docling et OCR]
    C --> D[JSON DeepSeek et preuves littérales]
    D --> E[Règles Python et référentiels]
    E --> F[Embeddings plus index texte]
    F --> G[Transaction PostgreSQL]
    C -->|CV vide| R[NEEDS_REVIEW]
    D -->|Validation épuisée| R
```

PDF de 10 Mio maximum. Spring valide la signature et FastAPI valide aussi l’extension. Le worker revendique un job par `SKIP LOCKED`, utilise un bail de 30 minutes, contrôle le jeton à l’écriture et nettoie le PDF à la fin du traitement. Le stockage de la file utilise le volume PostgreSQL protégé. Un job terminé ou à revoir est réutilisé pour une empreinte et une version compatibles. L’API publique conserve `RUNNING` et `SUCCEEDED` pour les états internes `PROCESSING` et `DONE` et ajoute `NEEDS_REVIEW`.

Docling conserve le Markdown local et les blocs avec pages et références. La première conversion active la détection OCR régionale et garde la lecture structurée des tableaux. Une sortie pauvre déclenche une conversion OCR pleine page. La limite Docling héritée est de dix pages et 24 000 caractères extraits. Le Markdown et les fichiers de conversion vivent dans le répertoire temporaire. Les blocs conservés permettent de retrouver les preuves.

Le schéma strict couvre identité, localisation, résumé, expériences, formation, compétences, projets, langues et certifications. Les champs textuels sont reliés à des citations littérales. Les réponses invalides sont retentées deux fois avec des codes et chemins d’erreur. Les réponses invalides persistantes et les documents presque vides rejoignent la revue.

## Règles dérivées

Les dates partielles produisent des bornes prudentes. Une date numérique ambiguë reste à vérifier. Les mois sont calculés sur l’union de périodes avant arrondissement. L’expérience professionnelle, les stages et l’alternance sont distincts. La politique peut inclure l’alternance dans le filtre stage et dans le filtre professionnel + stage, tout en conservant le champ d’alternance. Un projet reste un projet. Le type inconnu reçoit une classification lexicale pour les mentions explicites de stage ou d’alternance. Les autres cas restent incomplets.

Les seuils de séniorité initiaux 0, 24, 60 et 96 mois professionnels sont **à valider**. Le titre sert à l’affichage et un écart de deux niveaux est signalé. Les langues déclarées suivent l’échelle A1–C2 et `unspecified`. `courant` et `fluent` sont associés à C1 dans la politique par défaut. `natif` reste `unspecified`.

Pour recalculer un JSON exporté sans PDF et sans modèle, depuis `ai-service` :

```powershell
Get-Content profiles.ndjson -Encoding utf8 | python -m app.ai_v2.recompute --as-of 2026-12-13
```

L’entrée peut contenir un profil par ligne ou un objet `{"candidate_id": 1, "profile": {...}}`. Une mise à jour du JSON dérivé et une réindexation des représentations qui en dépendent passent par une opération d’administration testée sur une copie. Pour reprendre des CV historiques, régler `AI_V2_BACKFILL_BATCH` entre 1 et 20. Les dossiers sont relus depuis les blocs stockés et appliqués au même candidat. Le worker répertorie les profils à vérifier dans `ai_v2.backfill_reviews`.
