# Service IA CV

Python FastAPI indépendant. Nécessite Ollama local et `qwen2.5:1.5b-instruct`.

```powershell
cd C:\sirh-intelligent-ollama\ai-service
python -m venv .venv
.\.venv\Scripts\Activate.ps1
pip install -r requirements.txt
ollama pull qwen2.5:1.5b-instruct
uvicorn app.main:app --host 127.0.0.1 --port 8000
```

`POST http://127.0.0.1:8000/extract` avec `{"text":"...texte du CV..."}`. `OLLAMA_URL` configure l'adresse d'Ollama. Tests : `python -m pytest -q`.

`OLLAMA_TIMEOUT_SECONDS` règle le délai HTTP de l'appel à Ollama (120 s par défaut). Cette valeur par défaut reste inférieure au délai Spring Boot de 180 s pour l'import CV.

`GET /health` renvoie `{"status":"UP"}` sans contacter Ollama.

`POST /extract-pdf` reçoit un fichier multipart nommé `file` (`.pdf`, 10 Mo maximum). La réponse contient l'extraction validée, les blocs de texte, `identity_sources` et `event_sources` avec page, numéro de bloc et extrait exact. Les descriptions sont reprises des blocs voisins lorsqu'elles sont vérifiables. Les PDF sans texte nécessitent un OCR et sont refusés. Seuls les 20 000 premiers caractères sont transmis à Ollama ; une troncature est signalée.

Limites de parsing configurables : `PDF_MAX_PAGES=20`, `PDF_MAX_BLOCKS=2000`, `PDF_MAX_EXTRACTED_CHARS=100000`, `PDF_PARSE_TIMEOUT_SECONDS=15`. Un dépassement renvoie HTTP 413 avant l'appel Ollama. Le délai est contrôlé entre les opérations PyMuPDF ; une opération native isolée ne peut pas être interrompue immédiatement.
Le flux multipart complet est limité à 11 Mo avant le parsing par FastAPI, même si `Content-Length` est absent ou erroné.

La capture brute Ollama est désactivée, y compris si l'ancienne variable `AI_CAPTURE_OLLAMA_RAW` est définie. Les scripts de mesure affichent uniquement des durées, des nombres de tokens et des comptes d'événements ; ils n'enregistrent ni texte CV ni réponse brute. Les anciens fichiers sous `.diagnostics/` et `tests/extract_pdf_*.json` restent en place : les examiner puis les supprimer manuellement si leur conservation n'est plus nécessaire. Ils peuvent contenir des données personnelles et doivent rester hors Git.
