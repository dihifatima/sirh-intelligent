# Rapport AI V2

Les pipelines d’ingestion et de recherche sont raccordés aux routes existantes. L’activation est explicite, les tables V2 sont additives, et les anciens profils restent disponibles via les fiches et la recherche vérifiée historique. V9 a été exercée sur des bases de test isolées.

La grille de séniorité initiale reste à valider avec le métier. Le déploiement doit utiliser un seuil de matching validé sur un jeu indépendant. En son absence, l’interface peut présenter des dossiers à vérifier. Les durées d’expérience calculées sont globales. Une compétence peut être déclarée ou établie par l’activité décrite et le reranking s’appuie sur cette distinction.

## Données transmises et conservées

| Opération | Données utilisées hors du service |
| --- | --- |
| Extraction DeepSeek | Blocs textuels caviardés, leur identifiant et leurs pages. Le nom peut être nécessaire à l’extraction d’identité. Les coordonnées et adresses détectées restent locales. |
| Qwen ingestion | Représentations professionnelles avec retrait des données d’identité détectées. Les citations utilisées pour les passages restent rattachées aux blocs. |
| Parsing, Qwen requête et HyDE | Demande ou intention professionnelle après retrait des données personnelles détectées. |
| DeepSeek reranking | Critères professionnels, éléments structurés limités et extraits de travail, projet ou formation. Les états durs et les preuves restent contrôlés par le code. |
| Aide à la résolution | Libellé brut, contexte métier minimal et identifiants de la présélection de la base. Cette opération est à l’initiative du réviseur. |

La neutralisation du texte est fondée sur la sélection des champs, le caviardage et des contrôles de preuves. Des formulations libres peuvent échapper au caviardage. Vérifier sur des cas représentatifs avant un usage réel. Les traitements hérités restent documentés séparément et transmettent davantage de texte au fournisseur.

Les événements ne contiennent que la décision, des compteurs, des identifiants internes et des catégories d’actions. Le responsable du traitement doit fixer la durée de conservation, organiser les demandes d’effacement et examiner la base juridique, les sous-traitants et les transferts vers OpenRouter et ses fournisseurs. L’applicabilité du RGPD et la formalité applicable auprès de la CNDP pour la loi 09-08 dépendent du déploiement et doivent être confirmées. [RGPD, articles 5 et 17](https://eur-lex.europa.eu/eli/reg/2016/679/oj) · [CNDP, transferts de données à l’étranger](https://www.cndp.ma/transfert-de-donnees-a-letranger/)

Les actions de présélection et de rejet sont des décisions du conseiller. Le système ne réentraîne aucun modèle à partir de ces actions. Les opérations de revue d’entités alimentent le référentiel d’alias.

Pour exporter ces décisions à des fins d’évaluation, définir un secret d’export distinct d’au moins 32 octets dans `AI_FEEDBACK_EXPORT_SECRET`. Depuis `ai-service`, utiliser une connexion PostgreSQL en lecture seule et la commande suivante. Le filtre de sortie restreint l’export aux pseudonymes HMAC, à l’action et au code métier. Le secret doit être conservé à part. Le corpus ainsi obtenu reste soumis aux règles de confidentialité et à une validation des annotations.

```powershell
psql -X -At -v ON_ERROR_STOP=1 -c "SELECT json_build_object('search_id',search_id,'candidate_id',candidate_id,'action',action,'reason_code',reason_code) FROM ai_v2.recruiter_actions" | python -m evaluation.export_feedback
```

## Validation

Le test réel du PDF image a été interrompu après plus de 25 minutes de téléchargement des poids publics Docling. Trois fichiers de modèles restaient incomplets et le cache Docling existant était vide. La reprise pleine page a été testée avec un lecteur simulé. La qualité de l’OCR reste à mesurer sur le PDF raster avec les poids disponibles.

La suite Spring a réussi les 78 tests sur deux bases isolées, dont le test JDBC V2 avec réponses du service AI simulées. La machine utilisait le JDK 27 avec cible Java 21. La couverture JaCoCo a été désactivée pour cette exécution en raison de la version de classe du JDK local. Le contrôle TypeScript a réussi. La migration, le retour arrière et les opérateurs SQL ont été exercés sur des données fictives. Le [rapport d’évaluation](EVALUATION_REPORT.md) détaille le test en ligne de DeepSeek et Qwen et la perte de rappel observée au reranking. Les mesures utilisent la transcription du scan.

La suite Python compte 34 tests réussis et 69 % de couverture globale. Ruff a réussi sur le nouveau code. L’environnement local utilisait Python 3.14 et Pydantic 2.14.4. La cible Docker et CI est Python 3.12 avec la résolution Linux du dépôt. Le typage TypeScript a réussi et 122 des 124 tests frontend ont réussi. Les deux erreurs `ENOENT` concernent les fichiers historiques `frontend/ai-service/tests/extract_pdf_salma_hybrid_real.json` et `frontend/tests/fixtures/cv-reference-ten-events.pdf`. Les tests correspondants restent en place. Le générateur de fixtures existant produit quatre autres PDF.

La validation de la configuration Docker Compose incluant le profil MLOps a réussi. La réception des métriques par Grafana et l’enregistrement dans un serveur MLflow restent à vérifier en fonctionnement. La revue des entités passe par SQL et l’endpoint de suggestion interne. Les règles de conservation requièrent la durée et la politique d’effacement retenues par le responsable du traitement.
