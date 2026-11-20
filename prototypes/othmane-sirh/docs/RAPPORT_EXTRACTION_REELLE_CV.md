# Correction : extraction réelle des CV

Projet : `C:\sirh-intelligent-scenario-b` — contrôles finaux du 31 octobre 2026.

## Résultat et parcours

Sur `/app/importer-cv`, le Conseiller sélectionne un PDF et clique **Analyser le CV**. Le fichier est réellement décodé par PDF.js sur le serveur de cette application. Le texte est structuré automatiquement, puis le parcours courbé apparaît sans saisie de formulaire. Les corrections et la case de vérification sont facultatives. Le profil peut ensuite être enregistré dans la base de talents avec son PDF, ses événements et leur texte source.

Le bouton d’exemple fictif et l’adaptateur manuel ont été retirés du module en production. Les données fictives qui subsistent dans les tests sont réservées à la vérification des composants. Elles ne participent pas à l’analyse d’un fichier importé.

## Mécanisme effectivement utilisé

1. Le navigateur contrôle le format, la taille et la signature, et propose un aperçu du fichier choisi.
2. `cv-analysis-client.ts` transmet les octets du PDF à **`POST /api/cv/analyze`**, sur la même origine que l’application. Aucun fournisseur externe n’est appelé.
3. `pdf-text.ts` utilise `getDocument({data: ...})`, `getPage()` et `getTextContent()` de **PDF.js 6.4.299**. Les positions des fragments sont utilisées pour reconstituer les lignes ; une séparation récurrente peut identifier deux colonnes simples. La lecture ne repose ni sur le nom du fichier, ni sur un jeu de données préchargé.
4. `cv-structure.ts` détecte les sections françaises/anglaises, regroupe leurs lignes, identifie les périodes, les intitulés et les organisations, puis construit les objets `CareerEvent`. Le classement réutilise le service chronologique existant.
5. `CareerPath` génère immédiatement la courbe SVG et les cartes depuis ces événements. Le détail d’un événement comporte le texte source et sa page. Le texte complet extrait peut également être consulté avant l’enregistrement.
6. Le stockage existant associe le PDF à un nouvel identifiant dans IndexedDB et ajoute le profil dans le store/localStorage. Les profils existants sont conservés, la revue des doublons reste disponible et les compteurs du Dashboard se mettent à jour.

La structuration est un **parseur local à règles**, pas un LLM ni une extraction simulée. Son identifiant est `local-cv-rules-1.0`. Référence de la bibliothèque et de son usage Node : [documentation PDF.js](https://mozilla.github.io/pdf.js/getting_started/), [exemple officiel de lecture des métadonnées et du texte](https://github.com/mozilla/pdf.js/blob/master/examples/node/getinfo.mjs).

## Bibliothèques et exécution

| Bibliothèque | Version | Usage |
| --- | --- | --- |
| `pdfjs-dist` | `6.4.299` | Dépendance de production, lecture réelle du PDF |
| `pdf-lib` | `1.17.1` | Dépendance de développement, génération de vrais PDF fictifs pour les tests |

PDF.js installe également sa dépendance native optionnelle de support Node, `@napi-rs/canvas`, selon la plateforme. L’analyse ne rend pas les pages en image et ne met pas en œuvre d’OCR.

Le prérequis Node passe à **22.13.0 minimum** ; les contrôles ont utilisé Node 24.15.0. L’API utilise le runtime Node de Next.js. `pdfjs-dist` et son support canvas sont déclarés dans `serverExternalPackages`. Les ressources de polices et de CMaps sont lues localement sous `node_modules/pdfjs-dist`, depuis la racine du projet utilisée par `npm run dev` / `npm run start`. Aucun CDN n’est nécessaire.

Un problème de transformation de `require.resolve` par Turbopack a été identifié grâce au test HTTP du build et corrigé. Les tests directs seuls ne suffisaient pas à détecter ce problème. Le build utilise maintenant des chemins de ressources locaux explicites. Un éventuel déploiement standalone devra embarquer ces ressources ; ce mode de packaging n’est pas validé ici.

## Informations extraites et informations absentes

- Nom lorsqu’il est identifié dans l’en-tête ou un champ nommé ; titre professionnel dans l’en-tête ou un emploi identifié.
- E-mail, téléphone et localisation lorsqu’ils sont identifiables.
- Formations, diplômes, établissements, emplois, stages, entreprises, postes, projets, certifications et organismes selon les sections et les blocs reconnus.
- Dates ISO, années seules, mois/année, dates numériques et mois français/anglais ; périodes en cours.
- Descriptions issues du texte et compétences identifiées par vocabulaire technique et section explicite de compétences ; langues et résumé lorsqu’une section correspondante existe.
- Nombre d’années d’expérience seulement lorsqu’il est explicitement déclaré dans le document, et disponibilité seulement lorsqu’elle est explicitement reconnue. Les durées d’événements ne sont pas additionnées arbitrairement.

Les champs non identifiés sont signalés dans le récapitulatif. Le parseur ne complète pas les valeurs absentes avec celles d’un candidat fictif. Les dates conservent leur précision ; une date invalide n’est pas remplacée par une date supposée. Les événements sans début connu restent hors de la ligne chronologique. Les dates de missions dans une description ne doivent pas produire un nouvel emploi ; ce cas possède un test dédié.

L’identification reste heuristique : une information présente peut être manquée ou attribuée au mauvais champ. Le texte source permet de le constater et la correction facultative permet de le rectifier.

## Modèle et compatibilité

Les structures existantes restent compatibles. Les ajouts sont optionnels :

```ts
CareerEvent.evidence?: { page: number; text: string };
Candidate.importMode?: "manual" | "demonstration" | "pdf-text";
Candidate.experienceYearsKnown?: boolean;
Candidate.extraction?: {
  engine: string;
  pageCount: number;
  analyzedAt: string;
  warnings: string[];
  missingFields: string[];
};
```

Les anciennes valeurs `manual` et `demonstration` restent lisibles pour les profils déjà enregistrés. Les nouveaux imports utilisent `pdf-text`. `cvValidated` indique une vérification facultative réellement cochée par le Conseiller : l’analyse seule ne produit pas un badge de vérification humaine.

Une disponibilité inconnue utilise la valeur explicite `Non renseignée`. Pour conserver le contrat numérique du moteur existant, l’expérience inconnue utilise la valeur technique `years: 0` accompagnée de **`experienceYearsKnown: false`**. Ce n’est pas une déclaration de zéro année d’expérience : la fiche, les résultats et le résumé affichent « Expérience non extraite ». Lorsqu’un minimum est demandé, aucun point d’expérience n’est attribué à une valeur inconnue. Les critères non précisés gardent le comportement neutre du moteur existant. Le champ peut être corrigé après l’analyse.

Les noms et titres absents restent vides dans les données, avec des libellés d’absence dans l’interface. Aucun pays n’est ajouté automatiquement aux profils issus du nouveau parseur. Les formations/expériences historiques de la fiche restent alimentées par projection des événements structurés.

Les fichiers du moteur de matching et de la recherche n’ont pas été modifiés. Les pondérations et formules existantes restent identiques. La restauration des profils historiques et des profils extraits est couverte par les tests. Les clés localStorage/IndexedDB ne changent pas et aucune donnée réelle du navigateur de l’utilisateur n’a été réinitialisée.

## Formats, limites et erreurs

Prise en charge : PDF numériques disposant d’une couche texte exploitable, incluant les fichiers avec flux compressés produits par la bibliothèque de test, les documents multipages et les colonnes simples identifiables. Les règles de structuration visent principalement les CV en français ou en anglais avec sections reconnaissables.

Limites applicatives : 5 Mo, 30 pages, 200 000 caractères de texte et 6 000 lignes. Une limite de durée de lecture de 20 secondes et un abandon client après 30 secondes évitent une attente indéfinie dans les cas courants. Deux analyses simultanées au maximum sont acceptées par processus. Ces limites ne constituent pas une isolation de production contre tous les documents malveillants.

| Cas | Comportement |
| --- | --- |
| Mauvaise extension ou type MIME | Rejet à la sélection |
| Fichier vide ou signature invalide | Erreur de lecture, sans profil proposé |
| PDF corrompu/non lisible | Erreur explicite, sans événements fictifs |
| PDF protégé par mot de passe | Invitation à importer une copie déverrouillée |
| PDF image/scanné ou texte inexploitable | Message **OCR nécessaire** ; aucune fausse extraction |
| Page sans texte dans un document mixte | Avertissement avec numéro de page ; traitement des pages lisibles |
| Texte lisible mais aucune section reconnue | Texte affiché, état de parcours vide et avertissement ; correction facultative possible |
| Dates partielles ou absentes | Précision conservée et absence signalée |
| Échec d’enregistrement local | Message d’erreur et reprise, sans écraser un autre profil |

Non opérationnels : OCR, compréhension sémantique générale, extraction garantie pour les mises en page très graphiques, tableaux complexes, colonnes irrégulières ou langues non couvertes. Les pages manuscrites et images nécessitent un OCR externe au module. Aucune clé API, aucun appel NLP/LLM externe et aucun service tiers n’ont été configurés.

Les règles peuvent fusionner des événements sans dates ni séparateurs clairs, manquer une entreprise ou confondre un intitulé avec une autre ligne. Les compétences inconnues du vocabulaire sont récupérées principalement dans la section de compétences explicite. Aucun taux de précision universel n’est revendiqué.

Le dépôt public historique `/deposer-cv` reste inchangé et conserve son fonctionnement de démonstration. La correction concerne le module Conseiller `/app/importer-cv`.

## Fichiers créés

- `src/services/pdf-text.ts` — lecture PDF réelle, reconstruction des lignes et erreurs.
- `src/services/cv-structure.ts` — structuration locale et traçabilité du texte source.
- `src/services/cv-analysis-client.ts` — transport vers l’API de même origine.
- `src/app/api/cv/analyze/route.ts` — endpoint Node borné, sans cache de réponse.
- `tests/pdf-analysis.test.ts` — tests de PDF réels et du contrat serveur.
- `tests/helpers/pdf-fixtures.ts` — génération des documents de test.
- `tests/helpers/import-draft.ts` — anciennes données fictives déplacées hors du code de production.
- `tests/fixtures/cv-alice-fictif.pdf`, `cv-bilal-fictif.pdf`, `cv-image-sans-texte.pdf` — trois PDF utilisables pour la démonstration.
- `scripts/generate-cv-fixtures.ts` — régénération des documents fictifs.
- `scripts/check-cv-analysis.mjs` — vérification HTTP sur le serveur réellement lancé.
- `docs/RAPPORT_EXTRACTION_REELLE_CV.md` — présent compte rendu.

## Fichiers modifiés

- `package.json`, `package-lock.json` — dépendances, prérequis Node et scripts de validation.
- `next.config.ts` — dépendances serveur externes.
- `src/lib/types.ts`, `src/services/storage.ts` — métadonnées optionnelles et compatibilité du store.
- `src/services/cv-extraction.ts` — contrat réel, champs absents autorisés et conversion vers le profil existant.
- `src/services/career.ts` — validation des corrections sans imposer les champs absents, preuve source optionnelle.
- `src/features/import-cv.tsx` — bouton d’analyse, état de progression, parcours immédiat, corrections facultatives et sauvegarde.
- `src/components/career-editor.tsx`, `src/components/career-path.tsx` — corrections sans saisie obligatoire et consultation du texte source.
- `src/features/talents.tsx`, `src/features/business-dashboard.tsx` — affichage explicite des valeurs absentes et statut de vérification.
- `src/styles/import-cv.css` — affichage du rapport, du texte extrait et de l’état d’analyse ; adaptations responsive conservées.
- `tests/career.test.ts`, `tests/import-cv.test.tsx` — retrait des assertions du mode manuel, tests de parcours avec vraie lecture PDF.
- `README.md`, `docs/RAPPORT_IMPORT_CV_PARCOURS.md` — documentation du nouveau parcours et indication du remplacement de l’ancienne spécification.

## Vérifications

Les tests d’interface remplacent uniquement le transport HTTP par l’appel direct à la route pour fonctionner dans JSDOM : **ils exécutent réellement PDF.js et le parseur**, sans résultat d’extraction préfabriqué. Le script HTTP complète ces tests sur le build Next.js.

| Vérification | Résultat |
| --- | --- |
| `npm test` | 62 tests réussis, aucun échec |
| `npm run typecheck` | Réussi |
| `npm run lint` | Réussi sans avertissement |
| `npm run format:check` | Réussi |
| `npm run build` | Réussi avec la route `/api/cv/analyze` |
| `npm run test:routes` | 34 routes sans échec |
| `npm run test:cv-api` | Deux PDF lus en HTTP 200 avec noms/dates attendus ; PDF sans texte rejeté en 422 `OCR_REQUIRED` |
| Installation npm | Audit annoncé à zéro vulnérabilité |

Les tests couvrent notamment deux CV différents, les cinq catégories, les dates et compétences issues des documents, l’ordre des événements, le schéma sans formulaire, la sauvegarde, la recherche/matching, la réouverture, les doublons, les erreurs de stockage, les fichiers invalides, le cas sans texte, les limites, les dates françaises/anglaises et les colonnes simples. La navigation, le dépôt public et les autres tests historiques restent présents.

Les contrôles JSDOM et HTTP ne valident pas le rendu natif du lecteur PDF ni les pixels. Aucune inspection visuelle en navigateur réel n’est revendiquée pour cette correction. Les règles responsive du parcours et du formulaire sont conservées ; une vérification visuelle desktop/mobile reste recommandée.

## Essai reproductible

Redémarrer le serveur après l’installation des dépendances :

```powershell
cd C:\sirh-intelligent-scenario-b
npm run dev
```

Dans la session Conseiller, ouvrir `/app/importer-cv`, choisir `tests/fixtures/cv-alice-fictif.pdf`, puis cliquer **Analyser le CV**. Sans remplir de formulaire, le nom **Alice Martin** et cinq étapes doivent apparaître, avec les débuts **2017**, **juin 2021**, **mars 2022**, **2023**, **février 2024**. Ouvrir une étape et son texte source, puis enregistrer directement le profil.

Recommencer avec `cv-bilal-fictif.pdf` : le nom **Bilal Mansouri**, les compétences Python/Spark et les périodes doivent être différents. Ses années d’expérience et sa disponibilité restent inconnues, puisqu’elles ne sont pas déclarées. Avec `cv-image-sans-texte.pdf`, le module doit demander un traitement OCR sans générer de profil.

Vérifier ensuite la recherche du nom dans la Base de talents, le parcours et le PDF après actualisation, puis le matching avec React/TypeScript ou Python/Spark. Tester les corrections facultatives, les dates partielles, le clavier et les largeurs 1440, 768 et 390 px.

```powershell
npm run test:fixtures
npm test
npm run typecheck
npm run lint
npm run format:check
npm run build
npm run start -- --port 3012
# Dans un second terminal :
$env:TEST_BASE_URL = 'http://127.0.0.1:3012'
npm run test:cv-api
npm run test:routes
```

Les fichiers analysés restent en mémoire sur le serveur pendant le traitement, puis sont conservés uniquement par le mécanisme local existant lors de l’enregistrement. L’API ne journalise pas le contenu du CV. Elle reste une API de prototype, sans authentification serveur de production ; ne pas exposer ce serveur avec des données personnelles réelles sur Internet sans sécurisation adaptée.
