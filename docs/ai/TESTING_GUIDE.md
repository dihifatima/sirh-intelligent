# Tests et exploitation

Le conteneur AI et le CI utilisent Python 3.12. Les dépendances d’exécution du conteneur sont verrouillées dans `ai-service/requirements.lock` et les outils de test sont épinglés dans `requirements-test.txt`.

```powershell
Set-Location ai-service
py -3.12 -m venv .venv
.\.venv\Scripts\Activate.ps1
python -m pip install -c requirements.lock fastapi pydantic httpx python-multipart python-dotenv click -r requirements-test.txt
python -m pytest --cov=app --cov-report=term
python -m ruff check app/ai_v2 evaluation tests/test_ai_v2.py
```

Le test SQL avec pgvector doit tourner sur une base jetable migrée de V1 à V9. Exécuter `psql -v ON_ERROR_STOP=1 -f backend/src/test/resources/ai_v2_integration.sql` et, pour comparer les vecteurs, `psql -v ON_ERROR_STOP=1 -f backend/src/test/resources/ai_v2_vector_benchmark.sql`. Les fixtures SQL et l’index temporaire sont annulés en fin de script.

Les tests Maven requièrent Java 21 ou supérieur et PostgreSQL jetable. Configurer `CANDIDATE_TEST_DATABASE_URL` et `POSTGRES_PASSWORD` pour l’instance de test dédiée, puis exécuter `mvn test` dans `backend`. Lancer `npm ci`, `npm test` et `npm run typecheck` dans `frontend`.

Pour inclure le test JDBC V2 dans Maven, préparer une deuxième base jetable nommée `sirh_ai_final` avec les migrations V1–V9, le rôle de test `sirh` et le même mot de passe de test. Définir `AI_V2_TEST_DATABASE_URL` avec son URL JDBC. Le test vérifie le nom de la base et annule sa transaction. Il utilise le SQL du service et un serveur HTTP simulé pour les réponses FastAPI.

Dans l’image AI avec les dépendances Docling, à partir de la racine `ai-service`, `python -m evaluation.ocr_smoke` génère un PDF raster fictif et vérifie le retour au texte avec ancrage de page. Les poids publics de Docling et de l’OCR peuvent être téléchargés au premier lancement.

## Services MLOps optionnels

Configurer le mot de passe local de Grafana `AI_GRAFANA_ADMIN_PASSWORD` puis lancer depuis la racine :

```powershell
docker compose -f docker-compose.yml -f devops/compose.ai-mlops.yml --profile ai-mlops up -d
```

Prometheus collecte `/metrics` sur FastAPI. Grafana est accessible en boucle locale sur le port 3002 et présente la latence P95, l’issue des appels et le volume OpenRouter. MLflow est accessible sur le port 5000. Installer le client MLflow dans l’environnement d’évaluation et définir `MLFLOW_TRACKING_URI=http://127.0.0.1:5000` pour publier la mesure avec `evaluation.measure --mlflow`. Les labels techniques comprennent uniquement des noms d’étapes et des catégories d’issue.
