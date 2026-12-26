# Entités et taxonomies

Les types pris en charge sont les compétences, entreprises, écoles, intitulés de poste, langues et localisations. Le référentiel de départ est `ai-service/app/ai_v2/policy.json`. Il comporte des alias, des parents de taxonomie et des règles de langue et de séniorité. Le service peut lire une politique versionnée via `AI_V2_POLICY_FILE`.

La résolution normalise accents, casse, ponctuation et suffixes d’entreprises. Elle vérifie les correspondances exactes et alias, puis compare les référentiels de départ selon les seuils `AI_V2_ENTITY_AUTO` et `AI_V2_ENTITY_REVIEW`, par défaut 0,97 et 0,83. Un résultat approximatif suffisamment fort et unique peut être accepté. Les acronymes courts des structures et localisations, les alias concurrents et les scores intermédiaires restent en revue. Spring consulte aussi les alias persistés. Une confirmation ajoute la valeur brute et sa clé à l’entité.

La taxonomie des métiers est une table enfant–parent extensible. Le titre indexé et la requête consultent la même politique. La hiérarchie sert au contexte de recherche et à l’affichage du titre.

Pour examiner les éléments en attente, interroger `ai_v2.entity_links WHERE entity_id IS NULL`. Les colonnes `raw_label`, `suggestions` et `provenance` permettent de décider avec le CV. L’administration SQL propose `ai_v2.resolve_review(link_id, kept_id, actor)` et `ai_v2.merge_entities(discarded_id, kept_id, actor)`. Une fusion déplace les liens et alias et consigne les identifiants et l’acteur dans le journal. Les liens confirmés par un humain sont conservés lors d’une nouvelle indexation.

La fonction PostgreSQL `ai_v2.review_candidates(link_id)` recherche au plus cinq entrées existantes par trigrammes et alias. Un opérateur peut transmettre ces identifiants et libellés à l’endpoint interne `POST /v2/suggest-entity` avec le type, la valeur brute et un contexte professionnel minimal comme la ville ou le secteur. DeepSeek renvoie un identifiant de la liste ou `null`. Le conseiller confirme sa décision avec `resolve_review`, qui vérifie le type de l’entité et consigne l’action. L’aide à la résolution garde les suggestions ambiguës hors des filtres.
