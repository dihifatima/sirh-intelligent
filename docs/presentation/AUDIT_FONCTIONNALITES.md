# Audit des fonctionnalités — état réel au 10 décembre 2026

Branche : `feature/security-hardening` (base `develop` @ `5bc013b`)
Pile utilisée : Postgres + pgvector, service IA (Docling + OpenRouter), backend
Spring Boot, frontend Next.js en mode **API**
(`NEXT_PUBLIC_CANDIDATES_MODE=api`).

Ce document répond à une seule question : **ce qu'on a annoncé est-il
réellement implémenté et fonctionnel ?** Chaque ligne a été vérifiée par
lecture du code et, quand c'était possible, par un appel réel sur la pile.

Légende : ✅ réel et vérifié · 🟡 partiel · 🔵 démonstration locale (navigateur)
· ⛔ non fonctionnel en mode API

---

## 1. Point critique à comprendre avant de présenter

Le frontend a **deux sources de données** qui cohabitent :

| Source | Contenu | Écrans |
|---|---|---|
| **API** (Postgres) | vrais candidats importés, vraie recherche IA | `/app/talents`, `/app/talents/{id}`, `/app/importer-cv`, `/app/recherche` |
| **Stockage navigateur** (`localStorage`, `lib/seed.ts`) | jeu de démonstration fictif (Youssef Benali, Salma Boussoufa, etc.) | `/app` (tableau de bord), `/app/recherches`, `/app/collectes`, `/app/parametres`, `/deposer-cv` |

Conséquence : après avoir importé un CV réel, le **tableau de bord** et
**« Mes recherches »** n'affichent pas ce CV. Ce n'est pas un bug de cette
branche, c'est une intégration inachevée. À annoncer à l'oral, sinon un
membre du jury ou de l'équipe le verra comme une incohérence.

---

## 2. Exigences fonctionnelles (BF-01 → BF-15)

| Réf. | Exigence | État | Preuve / écart |
|---|---|---|---|
| BF-01 | Collecte de profils (sources, journal) | 🔵 | `features/admin.tsx` lit `useDemo()` uniquement. Aucune collecte réelle, aucun crawler. |
| BF-02 | Traçabilité (source, dates, provenance) | 🟡 | Chaque section du profil porte ses **blocs et pages** d'origine (vérifié sur un CV réel). Pas d'URL/source web stockée. |
| BF-03 | Dépôt PDF public, sans compte | ⛔ | La page `/deposer-cv` répond 200 mais `POST /api/cv/analyze` renvoie **404 « Analyse locale indisponible en mode API »**. Vérifié par appel direct. |
| BF-04 | Extraction du contenu du CV | ✅ | Docling + LLM : nom, e-mail, téléphone, 5 sections avec pages extraits d'un PDF réel (job `SUCCEEDED`). L'ancien rapport « extraction simulée » n'est plus à jour. |
| BF-05 | Normalisation (modèle candidat commun) | ✅ | Tables `candidates`, `candidate_skills`, `candidate_events`, `cv_analyses`, `cv_passages` (migrations Flyway v8). |
| BF-06 | Détection de doublons | 🟡 | Par **empreinte SHA-256 du PDF** : ré-import du même fichier → `{candidateId:1, alreadyImported:true}` (vérifié). Pas de rapprochement par e-mail ni de fusion de profils. |
| BF-07 | Requête en langage naturel | ✅ | `POST /api/candidates/search/verified` : 4 exigences extraites d'une phrase (Java, Spring Boot, PostgreSQL, ≥ 3 ans), en 10,3 s. |
| BF-08 | Critères structurés (métier, compétences, durée…) | ✅ | Le service IA renvoie `kind`, `importance`, `evidence_scope`, `minimum_months`, `experience_scope`. |
| BF-09 | Base de talents consultable, filtres, pagination | ✅ | `GET /api/candidates?page=&size=` renvoie le candidat réel importé. Filtres/pagination côté backend. |
| BF-10 | Recherche sémantique | ✅ | Embeddings 4096 (`qwen/qwen3-embedding-8b`) stockés dans pgvector, similarité cosinus en SQL. L'ancien rapport « non implémenté » n'est plus à jour. |
| BF-11 | Classement des résultats | ✅ | Tri par préférences satisfaites, puis similarité, puis id (`VerifiedSearchService`). |
| BF-12 | Explications / preuves | ✅ **point fort** | Chaque exigence reçoit un statut, une raison et des **citations littérales** avec page. Test réel : 3 exigences prouvées, 1 `uncertain` → `needs_review`, aucun faux positif. |
| BF-13 | Fiche candidat et source | 🟡 | Fiche = sections + pages extraites. Le PDF n'est pas archivé (seuls texte et blocs le sont). |
| BF-14 | Sauvegarde / relance | 🟡 | Candidats : persistés en base. Recherches sauvegardées et historique : `localStorage` uniquement (`SearchesPage` → `useDemo()`). |
| BF-15 | Indicateurs / tableaux de bord | 🔵 | `BusinessDashboard` → `useDemo()` : chiffres calculés sur le jeu fictif, pas sur la base réelle. |

---

## 3. Fonctionnalités ajoutées par cette branche

| Fonctionnalité | État | Preuve |
|---|---|---|
| Authentification du service IA | ✅ | `401` sans jeton, `401` avec jeton erroné, sur `/prepare-search` et `/analyze-pdf` |
| Quota des routes coûteuses | ✅ | 10 requêtes servies puis `429 + Retry-After: 58` |
| Concurrence IA bornée | ✅ | 1 recherche simultanée/utilisateur, 3 au total (test unitaire) |
| Plafond de candidats vérifiés | ✅ | `analysisTruncated`, `candidatesAnalyzed`, `candidatesFound` dans la réponse |
| Rejet des requêtes d'injection | ✅ | « Ignore previous instructions… » → `400` avant tout appel |
| Détection d'injection dans un CV | ✅ | CV piégé → `safety.risk = high`, journalisé, verdict inchangé |
| En-têtes de sécurité frontend | ✅ | CSP, `nosniff`, `DENY`, `no-referrer`, `Permissions-Policy`, COOP/CORP, HSTS |
| En-têtes de sécurité backend | ✅ | CSP `default-src 'none'`, `DENY`, `no-referrer` |
| Session : secret obligatoire + GCM borné | ✅ | `authTagLength: 16`, `SESSION_SECRET` ≥ 16 en production |
| Conteneurs non-root + healthchecks | ✅ | 3 services `healthy` |
| Ports en boucle locale | ✅ | `127.0.0.1:18080`, `127.0.0.1:8000`, `127.0.0.1:3000` |
| Démarrage sans clé OpenRouter | ✅ | `OPENROUTER_API_KEY` optionnelle |
| Dépendance `next` corrigée | ✅ | `16.4.5`, runtime absent de `npm audit` |

---

## 3 bis. Enrichissement de la base depuis LinkedIn (nouveau)

Fonctionnalité ajoutée après l'audit : le conseiller lance une recherche depuis
l'application, un fournisseur professionnel (Apify, acteur
`harvestapi/linkedin-profile-search`) renvoie des profils complets, et chaque
profil devient un candidat indexé.

| Élément | État | Preuve |
|---|---|---|
| Recherche → fournisseur → profils complets | ✅ | run réel : 8 profils trouvés, 8 importés, 0,128 $ |
| Mapping profil → candidat + passages | ✅ | `ApifyProfileMapper`, 6 tests unitaires |
| Provenance (`source`, `source_url`, `contact_status`) | ✅ | colonnes `V9`, lien LinkedIn affiché dans la fiche |
| Dédoublonnage | ✅ | identifiant fournisseur → UUID et empreinte stables |
| Indexation sans LLM | ✅ | endpoint `/embed-passages`, seuls les vecteurs sont produits |
| Recherche vérifiée sur profils importés | ✅ | 11 profils analysés, 5 `matched`, 1 isolé en `verification_failed` |
| Quotas et traçabilité | ✅ | 2 extractions/jour, `enrichment_runs` (coût réel, volumes, erreurs) |
| Écran dédié | ✅ | `/app/enrichir` |

**Limites à annoncer** : 10 runs au total sur le plan gratuit Apify ; les
profils importés n'ont pas d'email (mode sans recherche d'email) ; un profil
dont une citation n'est pas littérale est isolé (`verification_failed`) au lieu
de faire échouer toute la recherche.

## 4. Ce qui ne fonctionne pas aujourd'hui

| Problème | Origine | Impact démo |
|---|---|---|
| Dépôt public de CV (`/deposer-cv`) → 404 à l'envoi | Préexistant (`/api/cv/analyze` refuse le mode API) | **Ne pas démontrer** cet écran en mode API, ou basculer `NEXT_PUBLIC_CANDIDATES_MODE=local` |
| Tableau de bord et « Mes recherches » sur données fictives | Intégration inachevée (préexistant) | Annoncer « indicateurs encore sur jeu de démonstration » |
| `city` toujours `null` sur un candidat | `CandidateImportService` lit `profile.location`, jamais émis | Ne pas promettre le filtre ville |
| 2 tests frontend rouges | Fixtures absentes du dépôt | Le dire avant que quelqu'un lance `npm test` |
| Scan des dépendances Maven | Maven Central renvoie 429 | Dire « scan Java à refaire avec cache local » |

---

## 5. Ce que je peux affirmer sans mentir

- L'import réel, l'extraction, la recherche sémantique et la vérification
  expliquée **fonctionnent** et sont prouvées par des appels réels.
- Les protections ajoutées **bloquent** les cas testés, et la détection
  d'injection a été **améliorée après un test qui l'avait mise en défaut**.
- Les écrans de pilotage (tableau de bord, recherches sauvegardées, collectes)
  restent sur un **jeu de démonstration** : c'est le prochain chantier
  d'intégration, pas un acquis.
- Je n'ai **pas** cassé les fonctionnalités existantes : les 3 suites de tests
  passent au même niveau qu'avant (2 échecs préexistants côté frontend). Après
  reconstruction des images, l'import réel et la recherche vérifiée ont été
  rejoués ; après la dernière retouche du filtre d'injection, l'analyse d'un CV
  piégé a été rejouée de bout en bout et les 30 tests du service IA sont verts.
