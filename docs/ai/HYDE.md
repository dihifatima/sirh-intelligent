# HyDE

HyDE est désactivé par défaut. Avec `AI_V2_HYDE_ENABLED=true`, Spring le demande pour les requêtes de moins de 800 caractères. DeepSeek propose deux ou trois profils utilisant des variantes techniques. Pydantic impose les champs titre, compétences, outils, domaine et activités. Un contrôle local refuse les formulations interdites détectables et les variantes identiques.

Une mémoire LRU bornée à 128 entrées utilise l’intention sémantique normalisée et la version du prompt. Une erreur de génération déclenche la recherche avec le seul vecteur d’origine et expose `hydeDegraded`. Seuls les vecteurs servent au rappel. Les hypothèses sont absentes des filtres, preuves et entrées du reranker.

Le [rapport d’évaluation](EVALUATION_REPORT.md) distingue les requêtes courtes, descriptions et offres de stage. La comparaison quantitative avec et sans HyDE est réservée aux mesures enregistrées par le moteur.
