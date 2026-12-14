# Recherche hybride

Chaque requête éligible lance un classement cosinus sur les profils et un sur les expériences, pour le vecteur original et chaque vecteur HyDE. Côté expériences, la meilleure proximité d’un candidat fournit une seule entrée par liste. Le texte utilise `websearch_to_tsquery('simple', ...)` sur la demande d’origine et l’index GIN des textes professionnels nettoyés. La représentation s’appuie sur un gabarit de profil et une représentation par expérience. Les passages historiques sont conservés.

La fusion RRF additionne `1 / (k + rang)`. La valeur par défaut de `k` est 60 et la présélection est de 40 profils. Les propriétés Spring `AI_V2_RRF_K` et `AI_V2_SHORTLIST_SIZE` ajustent ces paramètres. Le score cosinus affiché est recalculé avec le seul vecteur d’origine pour les profils présélectionnés. Les scores cosinus, RRF et de critères ont des unités différentes.

## Vecteurs à 4 096 dimensions

PostgreSQL de test utilisait pgvector **0.8.7**. Les plafonds ANN sont 2 000 dimensions pour `vector` et 4 000 pour `halfvec`. La V2 choisit le calcul cosinus exact et conserve les vecteurs d’origine. [Documentation pgvector](https://github.com/pgvector/pgvector)

Le benchmark de dépôt a mesuré une seule requête top 20 sur 1 000 vecteurs 4 096 synthétiques. Le plan exact a pris **25,851 ms**. Le plan HNSW binaire, suivi d’un rescoring exact de 80 candidats, a pris **2,553 ms** et retrouvé **18 des 20** voisins du calcul exact. Temps d’indexation mesuré à **179,377 ms**. Le résultat varie selon les données, le conteneur et les filtres. L’index binaire a existé uniquement dans la transaction de benchmark. La réduction Matryoshka reste soumise à une décision et à une mesure sur le corpus d’évaluation.
