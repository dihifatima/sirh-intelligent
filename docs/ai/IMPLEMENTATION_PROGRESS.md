# Suivi de l’implémentation

| Phase | État et validation |
| --- | --- |
| 1. Audit et tests de référence | Contrats CV, vérification, migrations, frontend et CI recensés. Dépendances de test récupérées après l’échec initial d’accès réseau. |
| 2. Schémas et données | Pydantic strict, V9 additive, script de retour arrière. Migrations V1–V9 et assertions SQL exécutées sur pgvector 0.8.7 jetable. |
| 3. Ingestion et OCR | Jobs persistants, déduplication de version, OCR et revue. Reprise OCR vérifiée par simulation. Test du scan réel interrompu pendant le téléchargement des poids. |
| 4. Entités et taxonomie | Alias, seuils, file et fusion auditée. Confirmation et fusion vérifiées en PostgreSQL. |
| 5. Dérivés | Bornes prudentes, unions, séniorité, langues déclarées et commande de recalcul. Tests des périodes, alias et niveaux. |
| 6. Représentations | Gabarit, expérience, FTS et passages compatibles. Qwen confirmé à 4 096 dimensions et benchmark exact/binaire réalisé sur des vecteurs synthétiques. |
| 7. Parsing et filtres | Préférences, inconnus, diagnostics et arrêt anticipé. Tests unitaires et assertions réelles SQL. |
| 8. HyDE, hybride et RRF | Les variantes et la dégradation de HyDE sont testées avec modèle simulé. Mesures du stockage et des opérateurs PostgreSQL. |
| 9. Reranking | Preuves littérales, statut de revue, décision et actions. Tests FastAPI et des verdicts. |
| 10. Évaluation | Capture des cinq variantes sur les deux jeux fictifs avec OpenRouter et PostgreSQL. Après reranking, rappel à trois résultats de 0,5 et deux recherches négatives sur deux correctement vides. |
| 11. Qualité et MLOps | Ruff et TypeScript réussis, 34 tests Python, 78 Spring, 122/124 frontend. Deux fixtures historiques absentes. Profil MLOps validé par Compose. |
| 12. Documentation | Architecture, modèle, lancement, rollback, résultats et limites réunis dans `docs/ai`. |
