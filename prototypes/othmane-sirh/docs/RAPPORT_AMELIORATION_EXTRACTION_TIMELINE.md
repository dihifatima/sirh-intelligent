# Amélioration de l’extraction CV et de la chronologie

Validation finale : **1er novembre 2026**, projet `C:\sirh-intelligent-scenario-b`.

Le module existant a été corrigé sans recréer l’application. PDF.js est conservé avec une structuration par blocs en deux passes. Sur les huit PDF fictifs annotés, les 24 événements attendus sont retrouvés avec leur catégorie, leur organisme et leur période exacte, y compris les dates inconnues. Ce résultat mesure ce corpus, pas la précision sur tous les CV réels. Le CV réel évoqué dans la demande n’était pas joint : son extraction reste à vérifier.

## 1. Diagnostic des pertes d’information

| Étape auditée      | Constat et correction                                                                                                                                                                                                                                        |
| ------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| Fragments PDF      | La lecture PDF.js restitue le texte. Les informations typographiques n’étaient pas suffisamment exploitées ; police et largeur des lignes sont maintenant conservées.                                                                                        |
| Lignes et colonnes | La reconstruction des deux colonnes existe déjà et reste utilisée. Les coordonnées et pages traversent désormais le modèle jusqu’aux preuves des événements.                                                                                                 |
| Sections           | Les sections bilingues et les titres stylisés sont reconnus. La segmentation reste bornée par la section pour éviter de mélanger certifications, études et stages.                                                                                           |
| Regroupement       | Le regroupement précédent pouvait absorber plusieurs titres dans un bloc. `cv-blocks.ts` identifie d’abord les ancres de titres avec leur sens et leur typographie, puis rattache les lignes et périodes.                                                    |
| Dates              | « Juin – août 2026 » perdait son premier mois faute d’année répétée. `cv-dates.ts` traite la période à année partagée comme une seule plage et conserve la précision disponible. L’association respecte les dispositions avec dates avant ou après le titre. |
| Classification     | La catégorie dépend de la section et du titre. Les passages strictement dupliqués sont éliminés. Les objets incohérents sont rejetés par les validateurs existants.                                                                                          |
| Chronologie        | Les dates inconnues restent inconnues ; les périodes simultanées possibles et l’ordre relatif incertain sont signalés.                                                                                                                                       |
| Rendu              | La ligne utilisait 240 px par étape et de grandes cartes. Elle utilise 152 px, des cartes compactes et des nœuds interactifs.                                                                                                                                |

Un défaut supplémentaire a été trouvé uniquement dans Chrome : `NextURL` transforme `127.0.0.1` en `localhost`, ce qui faisait refuser l’origine légitime du navigateur par l’API. L’exception ajoutée est limitée aux adresses loopback `127.0.0.1`/`[::1]`, au même protocole et port, et exige `Sec-Fetch-Site: same-origin`. Elle ne se fonde ni sur `Host` ni sur les en-têtes transférés. Les requêtes cross-site, sans ce signal, avec un autre port/protocole ou une origine invalide restent refusées dans ce cas. La première proposition fondée sur `Host` a été rejetée par la revue automatique ; elle n’a pas été appliquée.

Les diagnostics conservés sont des compteurs : lignes, sections, blocs, événements datés/non datés et propositions rejetées. Aucun texte personnel n’est ajouté aux logs d’analyse. Les preuves textuelles restent dans le profil local comme demandé. Les fichiers de benchmark contiennent exclusivement les documents fictifs du corpus.

## 2. Comparaison technique réellement exécutée

Les mêmes huit PDF générés sont soumis aux trois moteurs. Les résultats spatiaux Python passent ensuite dans le même structurant TypeScript. Les attentes sont définies manuellement dans `tests/helpers/cv-reference.ts`, séparément du parseur. Aucun nom de fichier, candidat ou organisme ne sélectionne un résultat prédéfini dans l’application.

| Variante mesurée                               | Titres corrects / 24 | Catégories / 24 | Périodes exactes / 24 | Organismes / 24 | Événements inattendus |
| ---------------------------------------------- | -------------------: | --------------: | --------------------: | --------------: | --------------------: |
| PDF.js + ancien structurant v2                 |                   21 |              21 |                    17 |              21 |                     0 |
| PDF.js 6.4.299 + blocs v3                      |                   24 |              24 |                    24 |              24 |                     0 |
| PyMuPDF 2.0 + blocs v3                         |                   24 |              24 |                    24 |              24 |                     0 |
| Docling 2.145.0 + adaptateur évalué + blocs v3 |                   18 |              18 |                    11 |               9 |                     7 |

Les quatre variantes ne produisent aucun doublon exact ni compétence incorrecte selon les annotations de ce corpus ; elles retrouvent les 14 associations de compétences attendues au niveau des documents. Le pipeline Docling produit 25 propositions dont 18 correspondent à un titre attendu. Ces chiffres ne sont pas une mesure indépendante de la qualité intrinsèque de Docling : **l’adaptateur simple testé fusionne certains paragraphes et ne restitue pas leur typographie**. Une intégration spécialisée pourrait améliorer ces résultats.

| Moteur  | Temps observés sur cette machine Windows                                                                                                            | Intégration                                                                                    |
| ------- | --------------------------------------------------------------------------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------- |
| PDF.js  | Première lecture : 1 089,8 ms ; lecture + structuration : 1 240 ms. Lectures suivantes avec texte : 7,6–12,9 ms ; total : 9–16,5 ms.                | Déjà présent dans l’API Next.js, sans processus supplémentaire.                                |
| PyMuPDF | Initialisation/import : 2 474,2 ms ; premier PDF : 35,9 ms ; suivants : 2,1–3,5 ms.                                                                 | Plus rapide à chaud, mais Python et un pont ou service à déployer, sans gain d’exactitude ici. |
| Docling | Initialisation/import : 14 166,8 ms ; premier PDF : 51 183,5 ms, incluant la récupération/initialisation du modèle ; suivants : 2 207,6–5 513,9 ms. | Python, dépendances de modèle, poids locaux et adaptateur à affiner.                           |

Mesures ponctuelles, sans répétitions statistiques ni comparaison matérielle contrôlée. Les phases de démarrage diffèrent : ne pas interpréter les premières lectures comme un classement reproductible de latence. Les `readMs` des benchmarks TypeScript utilisant des JSON Python mesurent la lecture du JSON, **pas** le moteur Python ; ses durées sont dans les fichiers `metrics.json`.

Résultats bruts : [avant](benchmarks/baseline-v2.json), [PDF.js final](benchmarks/pdfjs-final.json), [PyMuPDF structuré](benchmarks/pymupdf-v3.json), [Docling structuré](benchmarks/docling-v3.json), [temps PyMuPDF](benchmarks/pymupdf/metrics.json), [temps Docling](benchmarks/docling/metrics.json). `blocks-v3.json` conserve une mesure intermédiaire.

**Choix : PDF.js avec reconstruction de blocs améliorée.** Le gain provient ici surtout de la structuration et des périodes. Aucun microservice FastAPI n’est ajouté.

Références officielles consultées : [PDF.js](https://mozilla.github.io/pdf.js/), [extraction spatiale PyMuPDF](https://pymupdf.readthedocs.io/en/latest/recipes-text.html), [options locales Docling](https://docling-project.github.io/docling/usage/advanced_options/), [installation Docling](https://docling-project.github.io/docling/getting_started/installation/).

## 3. Dépendances et évaluation sémantique

`package.json` et le verrou de dépendances de l’application n’ont pas changé pour cette refonte. PyMuPDF et Docling ont été installés dans un environnement d’évaluation Python isolé sous `C:\sirh-intelligent-frontend\.cache\cv-eval-venv`. Les modèles de mise en page Docling ont été téléchargés localement ; aucun CV n’a été envoyé à un fournisseur. L’OCR, la reconnaissance des tableaux et les services distants étaient désactivés pour cette comparaison.

Playwright est installé uniquement dans `C:\sirh-intelligent-frontend\.cache\cv-browser-eval`, pour utiliser Chrome déjà présent. Le test accepte un autre chemin via `PLAYWRIGHT_MODULE` ; aucune dépendance navigateur n’est ajoutée au produit.

Un modèle local de structuration sémantique pourrait résoudre des titres ambigus et des descriptions libres, mais nécessiterait un modèle disponible, un budget mémoire/latence et une validation source par source. Aucun runtime Ollama préinstallé n’a été trouvé et aucun modèle sémantique CV n’a été évalué empiriquement. Le modèle de mise en page de Docling ne remplace pas cette évaluation. Aucun gain sémantique non mesuré n’est revendiqué. Le fonctionnement retenu reste déterministe, local et traçable ; toute future proposition de modèle devra passer les validations de schéma et de preuves avant sauvegarde.

## 4. Modèle et extraction

La version du structurant est `local-cv-blocks-3.0`. Les étapes sont séparées : extraction des lignes spatiales → sections → ancres de titres → association des lignes/périodes → classification et normalisation → validation → chronologie.

Les événements conservent leurs descriptions complètes, compétences, texte source, pages et positions. `confidence` et `warnings` sont des champs optionnels additifs. La confiance est un indicateur heuristique, **pas une probabilité calibrée** ; elle n’est pas présentée en pourcentage à l’utilisateur. Les périodes ambiguës, les dates ou organismes manquants sont signalés.

Les compétences globales proviennent des sections dédiées et des événements reconnus. Le vocabulaire normalise les variantes prises en charge et déduplique ; il ne transforme pas les langues humaines ni des phrases entières en compétences. L’affichage regroupe langages, frameworks, outils, compétences fonctionnelles et autres technologies. Le matching continue à recevoir la liste plate existante.

Le corpus contient : ingénieur à deux colonnes (8 événements), emplois multiples (3), études/stage simultanés (2), certifications multiples (3), dates partielles (3), multipage (3), PDF image sans texte (0, rejet OCR attendu), sections bilingues (2).

Le cas prioritaire produit trois formations indépendantes, trois certifications indépendantes, un projet et **un seul stage HPS de juin à août 2026**, avec ses deux lignes de missions conservées. Sept événements sont placés sur la courbe ; la certification sans date reste dans « Dates à préciser ».

## 5. Interface et conservation des données

La trajectoire est une courbe SVG cubique, avec cartes alternées sur grand écran et une seule colonne sur écran étroit. Le pas de 152 px remplace 240 px, soit **36,7 % de hauteur en moins pour la trajectoire** à nombre d’étapes égal. La distance graphique n’est pas proportionnelle à la durée et cette convention est explicitée dans l’interface.

Chaque carte affiche catégorie, période, titre, organisme disponible et première ligne de description. Les nœuds et cartes ouvrent les mêmes détails : texte complet, compétences regroupées, dates, source et incertitudes. La sélection met le nœud en valeur ; le clavier et la réduction des animations sont pris en charge. Quatre compteurs résument les catégories ; les dates inconnues restent séparées sans date inventée. Les chevauchements possibles sont signalés.

Après analyse : résumé candidat, résumé d’extraction, parcours, détails techniques repliés, puis actions de réanalyse/correction/enregistrement. Aucune saisie manuelle n’est nécessaire pour générer le parcours.

L’enregistrement conserve le PDF en IndexedDB et le profil dans le store existant. Chrome confirme le rechargement des huit événements et la réanalyse avec le même identifiant et le même nombre de profils. Les tests existants de migration, doublons, échecs de stockage et matching passent. Les essais navigateur utilisent un contexte isolé, sans accéder au profil Chrome ou aux données habituelles de l’utilisateur.

Les empreintes des fichiers Dashboard, matching, recherche, dépôt public, formulaire candidat historique, données initiales, provider et stockage CV ont été contrôlées : **inchangées**.

## 6. Fichiers modifiés ou ajoutés

| Fichiers                                                                                               | Objet                                                           |
| ------------------------------------------------------------------------------------------------------ | --------------------------------------------------------------- |
| `src/services/cv-dates.ts` (nouveau)                                                                   | Normalisation des périodes et précision des dates.              |
| `src/services/cv-blocks.ts` (nouveau)                                                                  | Segmentation des événements en deux passes.                     |
| `src/services/pdf-text.ts`                                                                             | Police et largeur des lignes PDF.                               |
| `src/services/cv-structure.ts`                                                                         | Intégration des blocs, preuves, validation et diagnostics.      |
| `src/services/career.ts`                                                                               | Validation additive, chevauchements et trajectoire compacte.    |
| `src/services/skill-groups.ts` (nouveau)                                                               | Groupes de compétences pour l’affichage.                        |
| `src/lib/types.ts`                                                                                     | Champs optionnels de traçabilité et diagnostics.                |
| `src/components/career-path.tsx`                                                                       | Compteurs, cartes compactes, nœuds et détails.                  |
| `src/features/import-cv.tsx`                                                                           | Hiérarchie du résultat d’importation et détails repliables.     |
| `src/styles/import-cv.css`                                                                             | Frise compacte et responsive.                                   |
| `src/app/api/cv/analyze/route.ts`                                                                      | Correction du contrôle d’origine locale normalisée par NextURL. |
| `tests/helpers/cv-reference.ts`, `tests/cv-quality.test.ts` (nouveaux)                                 | Corpus annoté et qualité de l’extraction.                       |
| `tests/career.test.ts`, `tests/import-cv.test.tsx`, `tests/pdf-analysis.test.ts`                       | Courbe, interactions et régression d’origine navigateur.        |
| `scripts/benchmark-cv.ts`, `scripts/compare-pdf-engines.py`, `scripts/check-cv-browser.mjs` (nouveaux) | Mesures reproductibles et test Chrome.                          |
| `tests/fixtures/reference/*.pdf` (8 nouveaux PDF)                                                      | Corpus fictif généré.                                           |
| `docs/benchmarks/**`, `docs/validation-cv/**`                                                          | Résultats, extractions fictives et captures.                    |
| `README.md`, ce rapport                                                                                | Instructions et validation actuelle.                            |

## 7. Vérifications effectuées

| Vérification           | Résultat final                                                                                                                                                                     |
| ---------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Tests ciblés PDF/API   | 12/12 réussis après la correction d’origine.                                                                                                                                       |
| `npm test`             | **78/78** réussis.                                                                                                                                                                 |
| `npm run typecheck`    | Réussi.                                                                                                                                                                            |
| `npm run lint`         | Réussi.                                                                                                                                                                            |
| `npm run format:check` | Réussi après formatage final.                                                                                                                                                      |
| `npm run build`        | Réussi, Next.js 16.4.2 ; API Node incluse.                                                                                                                                         |
| `npm run test:cv-api`  | 4 PDF contrôlés par HTTP : trois analyses et un rejet OCR attendu.                                                                                                                 |
| `npm run test:routes`  | 34 routes/redirections/404, aucun échec.                                                                                                                                           |
| Chrome 156.0.8078.76   | Import PDF réel, période HPS et description complète, détails repliés, sauvegarde, rechargement, réanalyse sans doublon.                                                           |
| Responsive Chrome      | 1440, 768 et 390 px : aucune largeur débordante, alternance bureau et colonne mobile.                                                                                              |
| Courbe Chrome          | 1, 3, 7 et 15 étapes, activation des nœuds par Entrée, sélection visible ; les comptes supplémentaires sont des données synthétiques de rendu, séparées du test d’extraction réel. |

Les captures ont été inspectées : [bureau](validation-cv/timeline-1440.png), [tablette](validation-cv/timeline-768.png), [mobile](validation-cv/timeline-390.png). Les captures longues du composant masquent temporairement l’en-tête fixe uniquement pendant la capture pour éviter sa superposition ; l’application n’est pas modifiée par ce réglage. [Résultat automatisé Chrome](validation-cv/chrome-results.json). Ce contrôle n’est pas un audit exhaustif d’accessibilité ni une validation sur tous les navigateurs.

## 8. Reproduire dans Chrome

```powershell
cd C:\sirh-intelligent-scenario-b
npm run build
npm run start -- --port 3012
```

1. Ouvrir `http://127.0.0.1:3012/connexion` dans Chrome et cliquer « Ouvrir la session Conseiller de démonstration ».
2. Aller dans « Importer un CV », choisir `tests/fixtures/reference/reference-hps.pdf`, puis « Analyser le CV ».
3. Vérifier les huit événements, les trois formations séparées, le stage HPS juin–août 2026 et la certification dans « Dates à préciser ».
4. Cliquer une carte ou activer un nœud au clavier ; vérifier missions complètes, compétences et texte source. Vérifier que les détails techniques sont initialement repliés.
5. Enregistrer, consulter la fiche, ouvrir « Parcours professionnel », recharger, puis « Réanalyser le CV » et « Mettre à jour ce profil ». Le profil conserve son identifiant.
6. Refaire l’affichage à 1440, 768 et 390 px et essayer les autres PDF fictifs. Le PDF image doit demander un OCR.

Test automatisé, dans un second terminal (Chrome installé et Playwright disponible) :

```powershell
$env:TEST_BASE_URL = 'http://127.0.0.1:3012'
$env:PLAYWRIGHT_MODULE = 'C:\sirh-intelligent-frontend\.cache\cv-browser-eval\node_modules\playwright\index.mjs'
node scripts/check-cv-browser.mjs
npm run test:cv-api
npm run test:routes
```

Le chemin Playwright ci-dessus est celui de cette machine. Adapter `PLAYWRIGHT_MODULE` à une autre installation isolée. Le test utilise un contexte neuf et le ferme à la fin. Voir [navigateurs Playwright](https://playwright.dev/docs/browsers) et [chargement de fichiers](https://playwright.dev/docs/input).

Recalculer les mesures :

```powershell
npx tsx scripts/benchmark-cv.ts pdfjs-final
# Facultatif : Python avec pymupdf/docling installés dans un venv séparé.
python scripts/compare-pdf-engines.py pymupdf
python scripts/compare-pdf-engines.py docling
npx tsx scripts/benchmark-cv.ts pymupdf-v3 docs/benchmarks/pymupdf
npx tsx scripts/benchmark-cv.ts docling-v3 docs/benchmarks/docling
```

## 9. Limites connues

- Corpus petit, synthétique et utilisé pendant le développement : le résultat parfait sur ces 24 événements est optimiste et n’établit pas une précision générale. Ajouter des CV réels anonymisés et annotés, non utilisés pour ajuster le parseur, avant de conclure sur sa robustesse.
- Pas d’OCR intégré. Un PDF image nécessite un traitement OCR distinct ; aucun parcours n’est fabriqué.
- La segmentation reste heuristique. Les mises en page très denses, plus de deux colonnes, les titres inconnus, des dates avant et après les titres dans une même section ou les ruptures de page atypiques peuvent demander une correction.
- Certains espaces ou mots collés sont normalisés, mais aucune réparation linguistique générale n’est garantie.
- Le vocabulaire de compétences est borné : des compétences absentes du lexique peuvent être omises. La catégorie d’affichage d’une technologie ambiguë reste approximative.
- Le score de confiance n’est pas calibré. Les preuves et avertissements permettent la vérification humaine, sans certifier l’exactitude.
- Les cartes tronquent l’affichage à une ligne de description ; les détails conservent le contenu complet. Les longues frises restent verticales, sans navigation par période ajoutée.
- L’architecture demeure un prototype local : aucun service sémantique général, persistance serveur ou authentification de production n’est ajouté.
