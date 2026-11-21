# Parcours chronologique final — extraction et chemin ondulé

Validation du **1er novembre 2026**, projet existant `C:\sirh-intelligent-scenario-b`.

Le CV fictif de la démonstration a été retrouvé dans les téléchargements, lu et examiné visuellement. L’erreur de **16 événements au lieu de 10** a été reproduite sur ce document réel. La version corrigée extrait les **10 événements attendus**, avec leurs catégories, organismes et périodes vérifiés individuellement. Le nouveau parcours est un trait bleu ondulé horizontal, continu sur plusieurs rangées alternées, avec points interactifs et panneau de détails.

## 1. Causes identifiées

- La segmentation typographique utilisait la plus petite police du bloc comme référence. Une description légèrement plus grande que le nom de l’établissement devenait parfois une nouvelle ancre : « Option… » et « Mention Très Bien » étaient séparées du diplôme.
- Une période suivie de « (prévu) » n’était pas reconnue comme une ligne de dates seule. Elle créait une fausse étape « prévu », puis décalait l’association des dates suivantes.
- « Informations complémentaires » ne terminait pas la section projets. Disponibilité, mobilité et portfolio pouvaient alors être pris pour des projets.
- Un tiret dans un titre de projet était interprété comme un séparateur titre/organisme : « MedTrack - Gestion de rendez-vous » était tronqué.
- Le nettoyage des dates supprimait une parenthèse finale même lorsque le titre ne contenait pas de date.
- L’ancien rendu était une frise verticale à cartes alternées, incompatible avec la nouvelle direction visuelle demandée.

`pdf-text.ts` a été inspecté : sur ce PDF, PDF.js restitue correctement le texte, les deux colonnes et les styles. Il n’a pas été réécrit. Les corrections portent sur la segmentation, la normalisation et le rendu.

## 2. Corrections de l’extraction

Version : **`local-cv-blocks-4.0`**.

Les champs personnels explicites sont exclus des ancres et des blocs d’événements. Les options, mentions, spécialisations et attributs de diplôme restent attachés à leur formation, dans sa description et sa preuve source. Une section « Informations complémentaires » ferme la section précédente.

Les ancres typographiques doivent désormais appartenir au groupe des tailles de titre, et non simplement dépasser la police la plus petite. Les ancres sémantiques existantes restent utilisées. Les périodes prévues sont reconnues ; les parenthèses des intitulés sont conservées. Les titres de projet gardent leurs tirets descriptifs, tandis qu’un organisme explicitement indiqué sur la ligne suivante reste associé au projet.

Plus de deux dates concurrentes dans une période déclenchent une incertitude : début et fin restent inconnus au lieu de choisir arbitrairement une période. Les autres précisions connues, preuves, pages, positions et descriptions sont conservées.

La déduplication reste limitée aux passages strictement identiques avec les mêmes champs. Deux événements de la même année et du même établissement ne sont pas fusionnés. Un test spécifique couvre ce cas. Aucun nom de candidat, d’organisme ou de fichier ne déclenche un résultat prédéfini. Un test remplace l’identité du document et vérifie que les événements restent identiques.

## 3. Résultat sur le PDF de démonstration

Copie de régression inchangée : `tests/fixtures/cv-reference-ten-events.pdf`. Elle correspond à `CV_Test_SIRH_Yasmine_El_Amrani.pdf`, retrouvé localement. Les attentes ont été annotées d’après la page rendue et le texte, puis comparées à l’extraction dans `tests/final-journey.test.ts`.

| Ordre | Type          | Intitulé                                | Organisme                         | Début   | Fin                            |
| ----: | ------------- | --------------------------------------- | --------------------------------- | ------- | ------------------------------ |
|     1 | Formation     | Baccalaureat sciences mathématiques     | Lycée Ibn Tofail - Agadir         | 2021-06 | Inconnue                       |
|     2 | Formation     | Licence en informatique                 | Université Cadi Ayyad - Marrakech | 2021-09 | 2024-06                        |
|     3 | Stage         | Stagiaire Data Analyst                  | Maghreb Data Studio - Agadir      | 2023-07 | 2023-08                        |
|     4 | Projet        | DataViz Ventes - Analyse commerciale    | Université Cadi Ayyad             | 2024-03 | 2024-06                        |
|     5 | Certification | Scrum Fundamentals Certified            | SCRUMstudy                        | 2024-04 | Sans objet                     |
|     6 | Formation     | Cycle ingénieur informatique            | EMSI - Marrakech                  | 2024-09 | 2027-06, prévue dans la source |
|     7 | Emploi        | Développeuse Full Stack (temps partiel) | NovaWorks Studio - Marrakech      | 2024-09 | 2025-06                        |
|     8 | Projet        | MedTrack - Gestion de rendez-vous       | EMSI Marrakech                    | 2025-02 | 2025-06                        |
|     9 | Certification | AWS Certified Cloud Practitioner        | AWS Training                      | 2025-11 | Sans objet                     |
|    10 | Stage         | Stagiaire DevOps et automatisation      | Atlas Cloud Lab - Casablanca      | 2026-06 | 2026-08                        |

Résultat : **3 formations, 2 stages, 1 emploi, 2 projets, 2 certifications ; 0 événement manquant et 0 événement parasite selon ces annotations**. Les dix catégories, organismes et couples début/fin correspondent aux attentes. La mention du bac et l’option du cycle ingénieur sont conservées dans leurs descriptions. Les missions sur plusieurs lignes et les preuves page 1 restent consultables.

Les deux débuts de septembre 2024 sont égaux à la précision disponible : leur ordre source est conservé et l’incertitude relative apparaît dans les détails. La formation et l’emploi restent deux étapes distinctes.

Les huit PDF fictifs du corpus précédent sont également retestés : 24 événements attendus conservés et rejet OCR attendu du PDF image. Ce résultat et celui de la démonstration ne constituent pas une estimation de précision sur tous les CV réels.

Comparaison conservée : [extraction avant/après](validation-parcours-final/extraction-before-after.json).

## 4. Algorithme chronologique

`compareCareerStarts` compare les bornes inférieures des dates de début reconnues. Les bornes servent uniquement au tri : elles ne sont ni affichées ni enregistrées comme une précision nouvelle. Les dates complètes, mois/années et années seules gardent leur forme originale.

`orderCareerEvents` applique ce comparateur puis l’indice source pour départager des clés égales. Les dates inconnues ou non exploitables sont séparées. Les intervalles de début partiellement connus qui se recouvrent sont marqués incertains. Les chevauchements de périodes sont calculés séparément, en conservant « En cours » pour les périodes ouvertes.

Un stage pendant une formation reste dans la même liste, à sa place selon sa date de début. Aucun branchement ni regroupement par catégorie n’intervient. Les périodes simultanées sont signalées discrètement dans le panneau de détails.

Le composant `CareerPath` prépare le modèle ordonné et le transmet à `CareerJourney`. Le moteur de positions reçoit uniquement le nombre de points et la largeur ; le rendu ne retrie jamais les événements. L’ordre reste identique après sérialisation, réouverture et rechargement du profil, ce qui a été testé dans Chrome.

## 5. Architecture du tracé

| Responsabilité                   | Module                                           |
| -------------------------------- | ------------------------------------------------ |
| Lecture des fragments PDF        | `pdf-text.ts`, inchangé                          |
| Segmentation et structuration    | `cv-blocks.ts`, `cv-dates.ts`, `cv-structure.ts` |
| Validation et chronologie        | `career.ts`                                      |
| Positions et chemin SVG          | `career-layout.ts`, nouveau                      |
| Adaptation des profils existants | `career-path.tsx`                                |
| Étiquettes, points et détails    | `career-journey.tsx`, nouveau                    |

Le nombre de colonnes s’adapte à la largeur utile : jusqu’à cinq sur grand écran, deux sur mobile courant et une pour les conteneurs très étroits. Le point d’indice `i` conserve son indice chronologique. Le rang détermine le sens : première rangée gauche → droite, deuxième droite → gauche, puis alternance.

Des courbes de Bézier relient les points avec une légère ondulation. Les changements de rangée utilisent des virages arrondis dans les marges, pour éviter de passer derrière les étiquettes. Le trait fait 2,5 px ; de petites flèches et les numéros indiquent le sens. Les points HTML sont placés aux mêmes coordonnées que le SVG. Un `ResizeObserver` recalcule la géométrie lorsque la largeur utile change.

Les étiquettes présentent période, catégorie, titre et organisme ; une ligne de description apparaît lorsque la largeur le permet. Sur mobile, certains textes sont tronqués mais restent disponibles intégralement dans le panneau. Le tracé n’a pas d’axes et ne représente pas les durées à l’échelle.

Le panneau sous le parcours présente missions, période complète, organisme, compétences, incertitudes et passage source. Tab/Entrée activent les contrôles ; les flèches avancent/reculent dans l’ordre chronologique, Début/Fin atteignent les extrémités. Le focus est visible. Le rendu ne comporte pas d’animation nécessaire à sa compréhension.

## 6. Organisation de la page et intégration

Après analyse : résumé candidat avec compétences et nombre d’étapes → parcours académique et professionnel → détails sélectionnés → dates à préciser → informations techniques repliées → actions. La localisation est affichée lorsqu’elle est reconnue. Un lien permet de revenir à la Base de talents.

L’import reste automatique et la correction facultative. L’enregistrement, les PDF IndexedDB, le store, les doublons et la réanalyse gardent leur fonctionnement existant. Chrome confirme que la réanalyse met à jour le même identifiant sans augmenter le nombre de profils. Les essais utilisent un contexte navigateur isolé, sans toucher au stockage du navigateur habituel de l’utilisateur.

Les empreintes du Dashboard, du matching, de la recherche, du dépôt public, du formulaire historique, des données initiales, du provider et du stockage CV ont été vérifiées : inchangées. Aucune dépendance produit ni service supplémentaire n’a été ajouté.

## 7. Fichiers livrés

- Modifiés : `src/services/cv-blocks.ts`, `cv-dates.ts`, `cv-structure.ts`, `career.ts` ; `src/components/career-path.tsx` ; `src/features/import-cv.tsx` ; `src/styles/import-cv.css`.
- Ajoutés : `src/services/career-layout.ts`, `src/components/career-journey.tsx`.
- Tests : `tests/career.test.ts`, `tests/import-cv.test.tsx` modifiés ; `tests/final-journey.test.ts` et `tests/fixtures/cv-reference-ten-events.pdf` ajoutés.
- Validation : `scripts/check-cv-browser.mjs` adapté au nouveau parcours ; résultats et captures dans `docs/validation-parcours-final/`.
- Documentation : `README.md` et ce rapport.

## 8. Vérifications exécutées

| Contrôle                             | Résultat                                                                                       |
| ------------------------------------ | ---------------------------------------------------------------------------------------------- |
| Tests ciblés extraction et interface | Réussis, dont les dix événements annotés individuellement                                      |
| `npm test`                           | 83 tests réussis                                                                               |
| `npm run typecheck`                  | Réussi                                                                                         |
| `npm run lint`                       | Réussi                                                                                         |
| `npm run format:check`               | Réussi                                                                                         |
| `npm run build`                      | Réussi, Next.js 16.4.2                                                                         |
| `npm run test:cv-api`                | 4 PDF vérifiés par HTTP                                                                        |
| `npm run test:routes`                | 34 routes/redirections/404, aucun échec                                                        |
| Chrome 156.0.8078.76                 | Import réel, 10 étapes, détails, sauvegarde, rechargement et réanalyse sans doublon            |
| Responsive Chrome                    | 1440, 768 et 390 px, aucun débordement involontaire                                            |
| Variantes de tracé                   | 1, 3, 5, 10 et 15 points, rangées alternées et clavier ; tests de géométrie jusqu’à 100 points |

Le test Chrome compare les nœuds à des points échantillonnés sur le chemin SVG (tolérance 1,5 px), contrôle le sens de chaque rangée et les rectangles des étiquettes. Il vérifie également que le tracé ne passe pas derrière leurs textes. Les mesures attendent la stabilisation des styles après le redimensionnement. Les cas de rendu supplémentaires sont explicitement synthétiques ; le test principal utilise le PDF de démonstration réel.

Captures inspectées : [bureau](validation-parcours-final/parcours-1440.png), [tablette](validation-parcours-final/parcours-768.png), [mobile](validation-parcours-final/parcours-390.png), [15 étapes](validation-parcours-final/parcours-15-etapes.png). [Résultats Chrome](validation-parcours-final/chrome-results.json). L’en-tête fixe est masqué uniquement pendant les captures longues du composant pour éviter sa superposition.

## 9. Tester le résultat

```powershell
cd C:\sirh-intelligent-scenario-b
npm run build
npm run start -- --port 3014
```

Ouvrir `http://127.0.0.1:3014/connexion`, lancer la session Conseiller de démonstration, puis importer `tests/fixtures/cv-reference-ten-events.pdf`. Vérifier les dix étapes, le retour droite → gauche de la deuxième rangée, puis sélectionner les points. Enregistrer et rouvrir la fiche, onglet « Parcours professionnel ». Réanalyser le PDF et mettre à jour le profil pour vérifier la conservation de son identifiant.

Le port 3014 a été utilisé pour la validation, car 3012 était déjà occupé. Un serveur déjà ouvert doit être redémarré pour servir le nouveau build ; ne pas utiliser les captures d’une version antérieure pour comparer le résultat.

Test Chrome automatisé dans un autre terminal, avec l’installation Playwright isolée déjà disponible sur cette machine :

```powershell
$env:TEST_BASE_URL = 'http://127.0.0.1:3014'
$env:PLAYWRIGHT_MODULE = 'C:\sirh-intelligent-frontend\.cache\cv-browser-eval\node_modules\playwright\index.mjs'
node scripts/check-cv-browser.mjs
```

## 10. Limites restantes

Le parseur demeure heuristique. Les dispositions inhabituelles, titres non reconnus et documents mal encodés peuvent encore nécessiter une correction. Les PDF images nécessitent toujours un OCR ; aucun événement n’est fabriqué dans ce cas. Le lexique technique reste borné et aucune précision sémantique générale n’est revendiquée.

Deux dates de début partiellement connues ne permettent pas toujours de déterminer un ordre exact ; cette incertitude est conservée. Les noms longs sont tronqués sur les petites étiquettes, avec accès au texte complet dans les détails. Les très longs parcours nécessitent du défilement vertical entre rangées.

Les résultats établissent la correction sur le PDF de démonstration et l’absence de régression sur le corpus testé, pas une précision absolue sur tous les CV ni un audit exhaustif de tous les navigateurs.
