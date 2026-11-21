# Backend SIRH

Module Maven indépendant, Spring Boot et Java 21. PostgreSQL 16 est lancé avec Docker Compose ; Flyway crée uniquement la table technique `app_metadata` en V1. Les packages `entity` et `repository` restent réservés à une évolution ultérieure.

Dans PowerShell :

```powershell
$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-21.0.13.9-hotspot'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
cd C:\sirh-intelligent-ollama
if (-not (Test-Path .env)) { Copy-Item .env.example .env }
# Définir POSTGRES_PASSWORD dans .env avant le premier démarrage.
docker compose up -d postgres
cd C:\sirh-intelligent-ollama\backend
mvn test
mvn spring-boot:run
```

Le backend lit `../.env` au lancement depuis `backend/`. Les paramètres `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME` et `SPRING_DATASOURCE_PASSWORD` peuvent remplacer ses valeurs. Le port PostgreSQL local par défaut est `5434` ; les données persistent dans le volume Docker `postgres_data`. Hibernate utilise `ddl-auto=validate` et Flyway applique les migrations au démarrage. Spring Boot écoute par défaut sur `127.0.0.1:18080` ; `SPRING_SERVER_ADDRESS` et `SPRING_SERVER_PORT` permettent de changer l'adresse et le port. Définir `SPRING_BOOT_URL=http://127.0.0.1:18080` dans le `.env` local de Next.js : `localhost` peut se résoudre en `::1`, où ce backend n'écoute pas. Redémarrer Next.js après ce changement de variable d'environnement.

## Authentification Conseiller

Flyway V6 ajoute uniquement `conseiller_accounts` ; les profils existants restent intacts. Définir dans `.env` (ignoré par Git) `CONSEILLER_USERNAME`, `CONSEILLER_PASSWORD` (12 caractères minimum) et `JWT_SECRET` (32 octets UTF-8 minimum, valeur aléatoire unique). `JWT_EXPIRATION_SECONDS` vaut 3600 par défaut (60 à 86400). Au démarrage, le compte est créé ou son hash BCrypt est actualisé si le mot de passe de configuration change. Sans identifiants configurés, aucun compte n'est créé et la connexion est refusée. Une clé JWT éphémère est utilisée uniquement quand aucun compte n'est configuré.

`POST /api/auth/login` accepte `{"username":"...","password":"..."}` et renvoie `accessToken`, `tokenType` et `expiresIn`. Envoyer ensuite `Authorization: Bearer <token>` sur toutes les API candidats, recherche, matching et import. Seuls `/api/health`, `/api/ai/health` et la connexion sont publics. Les jetons expirés ou à signature invalide donnent 401 ; un jeton valide sans autorité Conseiller donne 403.

Les échecs de connexion sont limités par adresse IP de la connexion TCP **et** identifiant (5 tentatives sur 300 s par défaut). La tentative atteignant le plafond et les suivantes répondent HTTP 429 avec `Retry-After` en secondes ; la fenêtre expire sans verrouillage permanent. Régler `LOGIN_MAX_ATTEMPTS`, `LOGIN_WINDOW_SECONDS` et `LOGIN_MAX_ENTRIES` (10000 entrées maximum). Le limiteur est borné, conservé en mémoire et remis à zéro au redémarrage ; il ne se partage pas entre plusieurs instances. Les en-têtes `X-Forwarded-For` et `Forwarded` ne sont pas utilisés pour identifier le client. Derrière Next.js ou un reverse proxy, les requêtes partagent l'IP du proxy : appliquer aussi la limitation au proxy de confiance si un déploiement multi-utilisateur est envisagé.

Pour exposer l'application hors du poste local, placer Spring Boot derrière un reverse proxy TLS correctement configuré, restreindre son accès réseau et utiliser HTTPS entre les composants si le réseau n'est pas privé. Ne pas exposer directement le port 18080 en HTTP. Vérifier l'écoute locale avec `Get-NetTCPConnection -State Listen | Where-Object LocalPort -eq 18080 | Select-Object LocalAddress,LocalPort` et les statuts avec `curl.exe -i http://127.0.0.1:18080/api/health` puis `curl.exe -i http://127.0.0.1:18080/api/candidates` (200 et 401 attendus). Les tests : configurer Java 21 comme ci-dessus puis `cd backend; mvn test` avec PostgreSQL de test disponible.

Depuis `backend/`, avec PostgreSQL actif et Java 21 configuré ci-dessus : `mvn test`. Le proxy Next.js conserve le JWT côté serveur derrière un cookie de session opaque `HttpOnly` ; ne jamais placer le jeton dans `NEXT_PUBLIC_*`, `localStorage` ou l'URL.

## Préparation de la recherche sémantique locale

L'image `pgvector/pgvector:0.8.7-pg16-trixie` conserve PostgreSQL 16 et le volume Compose existant. Depuis la racine du projet : `docker compose pull postgres`, puis `docker compose up -d postgres` ; ne pas utiliser `down -v`. Flyway V4 active l'extension `vector` au prochain démarrage du backend. Vérification : `docker compose exec -T postgres psql -U sirh -d sirh -c "SELECT extversion FROM pg_extension WHERE extname = 'vector';"`.

Modèle local conseillé : `embeddinggemma:300m-qat-q4_0` (multilingue, environ 239 Mo, adapté à une machine CPU de 16 Go). Installer avec `ollama pull embeddinggemma:300m-qat-q4_0`. Tester l'API dans PowerShell :

```powershell
$body = @{ model = 'embeddinggemma:300m-qat-q4_0'; input = 'Développeuse Java et Spring Boot à Rabat' } | ConvertTo-Json
$response = Invoke-RestMethod -Uri 'http://127.0.0.1:11434/api/embed' -Method Post -ContentType 'application/json' -Body $body
$response.embeddings.Count
$response.embeddings[0].Count
```

Le premier nombre doit être 1 et le second positif. Le backfill des profils enregistrés se lance explicitement depuis `backend/` avec Java 21 et PostgreSQL/Ollama démarrés :

```powershell
mvn spring-boot:run '-Dspring-boot.run.arguments=--spring.main.web-application-type=none --embedding.backfill.run=true'
```

Configurer au besoin `EMBEDDING_OLLAMA_URL` (défaut `http://127.0.0.1:11434`), `EMBEDDING_MODEL` (défaut `embeddinggemma:300m-qat-q4_0`) et `EMBEDDING_TIMEOUT_SECONDS` (défaut 60). Flyway V5 crée `candidate_embeddings` avec `vector(768)`. Le texte inclut seulement compétences, titres, organismes et descriptions ; le hash et le modèle évitent les recalculs inchangés. En cas d'erreur Ollama, la commande échoue sans supprimer les profils ou les événements.

Après chaque import PDF sauvegardé, l'indexation démarre en arrière-plan. Le job reste `SUCCEEDED` si Ollama est temporairement indisponible ; une réconciliation relit les candidats toutes les `EMBEDDING_RETRY_SECONDS` secondes (60 par défaut), y compris après redémarrage, et ne recalcule que les textes ou modèles modifiés. Le backfill manuel ci-dessus reste disponible pour la maintenance. La reprise est locale au processus Spring Boot ; un candidat nouvellement importé peut ne pas apparaître dans le matching sémantique avant la fin de son indexation. Les tests de contrôleur peuvent désactiver le worker avec `embedding.indexing.enabled=false`.

`GET http://localhost:8080/api/health` renvoie `{"status":"UP"}`.

Le relais `GET /api/ai/health` contacte réellement FastAPI `GET /health`. Configurer `$env:AI_SERVICE_URL = 'http://127.0.0.1:8000'` avant `mvn spring-boot:run` pour changer son adresse ; cette valeur locale est utilisée par défaut. En cas de délai dépassé ou d'indisponibilité, le relais renvoie HTTP 503 avec un statut `DOWN` et un détail explicite.

`POST /api/cv/jobs` reçoit un PDF multipart nommé `file` (10 Mo maximum) et renvoie HTTP 202 avec `jobId`. `GET /api/cv/jobs/{id}` expose `PENDING`, `RUNNING`, `SUCCEEDED` (résultat JSON) ou `FAILED` (erreur). Un traitement à la fois et huit en attente ; les 100 derniers jobs au maximum restent en mémoire jusqu'au redémarrage. Régler le délai FastAPI avec `AI_SERVICE_CV_TIMEOUT_MS` (180000 ms par défaut).
