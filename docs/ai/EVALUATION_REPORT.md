# Évaluation AI V2

Le corpus `ai-service/evaluation/synthetic.json` contient 10 CV fictifs. Quatre dossiers et quatre requêtes sont réservés à l’ajustement. Six dossiers et six requêtes sont réservés au test. Les annotations indépendantes couvrent stages, expérience senior, début de carrière, alternance, profils incomplets, multilinguisme, scan et absence de profil adapté. L’annotation « pertinent » correspond à la recherche métier formulée sur chaque ligne.

## Baseline locale mesurée

Commande exécutée depuis `ai-service` : `python -m evaluation.measure --k 3`. Cette baseline locale classait par recouvrement lexical. Le rappel, NDCG et MRR sont calculés sur les requêtes annotées positives. L’absence de résultat est mesurée sur les requêtes négatives.

| Jeu | P@3 | R@3 | NDCG@3 | MRR@3 | F1@3 | Aucun candidat |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Ajustement | 0,250 | 1,000 | 1,000 | 1,000 | 0,500 | 1/1 |
| Test | 0,278 | 1,000 | 0,980 | 1,000 | 0,575 | 1/2 |

Sur le jeu de test, P@3 vaut 0,500 pour les requêtes courtes et 0,167 pour les descriptions et les offres de stage. Les deux requêtes négatives comptaient une description et une offre de stage. L’offre de stage négative a produit un résultat lexical. La latence locale moyenne était de 0,031 ms et le P95 de 0,096 ms. Cette commande a effectué zéro appel OpenRouter.

## Capture sur modèles et PostgreSQL

Préparer une base dédiée vide `sirh_ai_eval` migrée jusqu’à V9 et fournir l’URL via `SIRH_AI_EVAL_DSN`. Installer `psycopg[binary]` dans l’environnement d’évaluation. Le script insère les profils fictifs dans une transaction annulée et exclut les CV de l’autre jeu de chaque requête. Utiliser `--scanned-pdf` pour que le dossier raster passe réellement par Docling. L’option est pertinente pour le jeu de test.

```powershell
python -m evaluation.capture --env-file ../.env --split tuning --output tuning.runs.json
python -m evaluation.measure --runs tuning.runs.json --calibrate --k 3
$env:AI_V2_MATCH_THRESHOLD = 'SEUIL_RETENU_SUR_AJUSTEMENT'
python -m evaluation.generate_scanned scan.pdf
python -m evaluation.capture --env-file ../.env --split test --scanned-pdf scan.pdf --output test.runs.json
python -m evaluation.measure --runs test.runs.json --k 3
```

Le scénario d’évaluation compare mots-clés SQL, sémantique, hybride, hybride HyDE et hybride HyDE avec reranking. Les mesures indiquent les faux négatifs des filtres, le rappel des profils incomplets, la couverture des compétences annotées, l’exactitude de l’ancrage des citations, les appels fournisseur et les coûts lorsqu’ils sont disponibles dans les réponses. Le seuil se choisit sur les observations de l’ajustement. Les métriques du jeu de test restent des observations de validation séparées.

Une vérification en ligne a reçu **4 096 dimensions** du modèle Qwen sur une requête fictive. Les résultats pgvector sur des vecteurs synthétiques sont dans [HYBRID_SEARCH.md](HYBRID_SEARCH.md).

## Ajustement avec OpenRouter et PostgreSQL

Les quatre requêtes ont été exécutées avec DeepSeek et Qwen sur les quatre premiers CV fictifs. Chaque variante partage le parsing et les filtres SQL. Le temps et les appels moyens incluent le parsing, hors ingestion et transport Spring. Les appels au reranker bénéficient du cache HyDE rempli par la variante précédente. Les durées sont donc indicatives.

| Variante | P@3 | R@3 | NDCG@3 | MRR@3 | F1@3 | Aucun candidat | Moyenne / P95 en s | Appels moyens | USD moyens |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Texte SQL | 0,083 | 0,333 | 0,333 | 0,333 | 0,167 | 1/1 | 2,90 / 4,89 | 1 | 0,000070 |
| Sémantique | 0,250 | 1 | 1 | 1 | 0,500 | 0/1 | 5,47 / 8,67 | 2 | 0,000070 |
| Hybride | 0,250 | 1 | 1 | 1 | 0,500 | 0/1 | 5,17 / 7,72 | 2 | 0,000070 |
| Hybride et HyDE | 0,250 | 1 | 1 | 1 | 0,500 | 0/1 | 12,32 / 23,36 | 3 | 0,000135 |
| Hybride, HyDE et reranking | 0,083 | 0,333 | 0,333 | 0,333 | 0,167 | 1/1 | 8,48 / 11,87 | 6 | 0,000347 |

La calibration choisit 1,0 en maximisant le F1 des paires présélectionnées, avec priorité à un faible nombre de faux positifs puis au seuil le plus élevé. La dernière ligne réapplique ce seuil aux verdicts enregistrés sur l’ajustement. Avant calibration, les dossiers satisfaisant les exigences étaient en revue. Deux requêtes positives sur trois perdent leur profil attendu au reranking. Le taux de faux négatifs des filtres est nul sur cet échantillon. Toutes les compétences de référence ont été retrouvées et les citations produites étaient localisables dans les blocs sources. Ces deux contrôles ne mesurent ni les compétences ajoutées à tort ni la pertinence métier de la citation.

## Test indépendant sur les six autres CV

Les cinq variantes ont été exécutées avec le seuil fixé à 1,0 avant la capture. Le script a traité les blocs fictifs, y compris la transcription du dossier prévu pour le scan. Le test du PDF image est distinct. Les [mesures détaillées](evaluation_metrics.json) contiennent les moyennes par catégorie et le coût lorsque renvoyé par le fournisseur.

| Variante | P@3 | R@3 | NDCG@3 | MRR@3 | F1@3 | Aucun candidat | Moyenne / P95 en s | Appels moyens |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Texte SQL | 0 | 0 | 0 | 0 | 0 | 2/2 | 3,06 / 4,17 | 1 |
| Sémantique | 0,278 | 1 | 1 | 1 | 0,575 | 0/2 | 5,08 / 6,40 | 2 |
| Hybride | 0,278 | 1 | 1 | 1 | 0,575 | 0/2 | 6,40 / 10,73 | 2 |
| Hybride et HyDE | 0,278 | 1 | 1 | 1 | 0,575 | 0/2 | 8,64 / 11,24 | 3 |
| Hybride, HyDE et reranking | 0,167 | 0,500 | 0,500 | 0,500 | 0,325 | 2/2 | 11,02 / 15,77 | 7 |

Dans les deux requêtes courtes positives, le rappel final vaut 1. L’offre de stage positive et la fiche de poste positive ont toutes deux un rappel final nul. La présélection hybride avait retrouvé les dossiers attendus et les filtres ont conservé tous les candidats pertinents. Le seul dossier annoté à la fois incomplet et pertinent a été retrouvé. La couverture des compétences annotées est de 83,3 % et l’ancrage littéral des citations produites atteint 100 %. Le jeu est trop petit pour conclure à une généralisation. HyDE a ajouté du temps sans gain de rappel mesuré dans cet essai. Le cache et l’ordre des variantes influencent les coûts et les durées.

Le calcul SQL de texte utilise les termes de l’offre entière avec `websearch_to_tsquery`. Sa sélectivité explique pourquoi la baseline lexicale en mémoire et le classement SQL ont des résultats différents. Les lignes de rappel concernent les requêtes positives. Les variantes sans reranking fournissent des présélections, tandis que la dernière applique la règle d’admission. Le seuil expérimental reste hors de la configuration par défaut.

Ces mesures correspondent aux exécutions de capture avant le dernier ajustement qui évite d’ajouter un critère sémantique lorsqu’il répète une liste de compétences. Conserver ce jeu de test comme historique et utiliser un nouveau jeu indépendant pour valider les changements ultérieurs.
