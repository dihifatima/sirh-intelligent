# Données et migration

| Table | Contenu |
| --- | --- |
| `candidates`, `cv_analyses`, `cv_passages` | Identité et documents historiques, blocs Docling et embeddings de passages |
| `ai_v2.cv_jobs` | Empreinte, version, état, bail et PDF temporaire |
| `ai_v2.profiles` | JSON structuré, blocs V2, projection compatible, dérivés, FTS, vecteur et versions |
| `ai_v2.experiences` | Expériences et embeddings 4 096 |
| `ai_v2.entities`, `aliases`, `entity_links` | Référentiels, alias, preuves et résolutions |
| `ai_v2.entity_audit`, `backfill_reviews` | Revue, fusions et documents historiques à examiner |
| `ai_v2.search_events`, `search_candidates`, `recruiter_actions` | Décision, compteurs, identifiants internes et actions |

```mermaid
erDiagram
    CANDIDATE ||--o| CV_ANALYSIS : "conserve"
    CV_ANALYSIS ||--o{ CV_PASSAGE : "contient"
    CANDIDATE ||--o| PROFILE_V2 : "indexe"
    CANDIDATE ||--o{ CV_JOB : "produit"
    PROFILE_V2 ||--o{ EXPERIENCE : "contient"
    PROFILE_V2 ||--o{ ENTITY_LINK : "justifie"
    ENTITY o|--o{ ENTITY_LINK : "résout"
    ENTITY ||--o{ ALIAS : "accepte"
    SEARCH_EVENT ||--o{ SEARCH_CANDIDATE : "évalue"
    SEARCH_CANDIDATE ||--o{ RECRUITER_ACTION : "trace"
```

## Sauvegarde et retour arrière

Un exercice sur le conteneur PostgreSQL temporaire a couvert le dump au format personnalisé d’une base V8 avec un dossier fictif, la lecture du manifeste, la restauration dans une seconde base, V9, les assertions SQL et le renommage de retour arrière. Le contrôle final a retrouvé le dossier et le schéma conservé. La base réelle exige sa propre sauvegarde vérifiée.

1. Faire un dump dans un emplacement chiffré et à accès restreint avec `pg_dump --format=custom --file=pre-ai-v2.dump`. Vérifier la présence des entrées avec `pg_restore --list pre-ai-v2.dump` et restaurer sur une copie isolée avec `pg_restore --exit-on-error --dbname=sirh_ai_v2_trial pre-ai-v2.dump`. Les commandes utilisent les paramètres de connexion de l’environnement de l’administrateur. Consigner aussi le hash de la sauvegarde et vérifier les comptes de lignes et les requêtes historiques clés.
2. Sur la copie, activer l’emplacement Flyway V9. Vérifier la migration, les jobs, les requêtes et le retour arrière. Le schéma V9 est additif. Les versions V1–V8 restent éditées uniquement par Flyway, selon l’historique existant.
3. Pour le retour applicatif, désactiver `AI_V2_ENABLED` et redémarrer. Garder le second emplacement Flyway dans la configuration après application de V9, afin que Flyway puisse valider l’historique.
4. Si un isolement SQL est requis, arrêter les écritures AI V2 et exécuter `psql -v ON_ERROR_STOP=1 -f docs/ai/rollback_v9.sql`. Le script renomme le schéma et préserve les données V2. Pour réactiver, restaurer son nom par `ALTER SCHEMA ai_v2_retained_v9 RENAME TO ai_v2;` avant de démarrer les workers. La sauvegarde vérifiée couvre le cas où une restauration entière devient nécessaire.

La même suppression d’un candidat, si effectuée par un administrateur habilité dans le cadre de la politique validée, propage les clés étrangères vers profils V2, expériences, liens et actions rattachées. Les alias orphelins, dumps, jobs sans candidat et données détenues par des prestataires exigent un traitement distinct dans cette politique.
