# Correction de l’extraction et de la réanalyse des CV

Projet : `C:\sirh-intelligent-scenario-b` — 31 octobre 2026.

## Diagnostic vérifiable

Le PDF utilisé par l’utilisateur n’était pas joint à cette demande. Le diagnostic ci-dessous est établi sur le code et sur un nouveau PDF fictif reproduisant les caractéristiques décrites ; il ne prétend pas identifier chaque particularité du document original.

Avant correction, le test du CV informatique français `cv-nora-deux-colonnes.pdf` échouait avec **0 événement au lieu de 9**, alors que PDF.js lisait bien le texte et l’identité.

Trois défauts se combinaient :

1. La détection de colonnes recherchait au moins trois grands espaces sur des lignes ayant la même ordonnée. Des colonnes dont les lignes sont décalées pouvaient donc être entrelacées. Les dates, titres et descriptions perdaient leur voisinage.
2. Les expressions de titres de sections étaient ancrées sur des libellés presque exacts. Les puces initiales, titres à lettres espacées, titres sur deux lignes et libellés bilingues n’étaient pas correctement reconnus. Sans section de parcours reconnue, aucun groupe d’événements n’était construit.
3. Le contenu d’une section « compétences » était ajouté presque librement sous forme de segments pouvant atteindre 60 caractères. Une section suivante manquée pouvait ainsi transformer des descriptions en compétences. Enfin, `candidateFromImport` attribuait systématiquement « Normalisé », même avec zéro événement.

La courbe existante était fonctionnelle : elle ne recevait simplement aucun événement daté. Elle a été conservée.

## Modifications

### Lecture géométrique

`pdf-text.ts` regroupe les fragments selon leurs coordonnées et leur hauteur, les trie horizontalement et construit des segments. Il recherche une séparation entre des ensembles de lignes de prose sur toute la page, sans exiger des lignes alignées entre colonnes. Une simple colonne de dates n’est pas considérée comme une colonne de prose. L’en-tête supérieur et les lignes traversantes sont distingués. Les lignes fournissent désormais également la colonne et la taille de police au parseur.

Le mécanisme reste heuristique : deux colonnes de texte séparées sont mieux reconnues, mais des tableaux complexes, des lignes traversantes au milieu de plusieurs blocs ou plus de deux colonnes peuvent encore perturber l’ordre. Ce n’est pas un moteur universel de compréhension de documents.

### Sections, événements et dates

`cv-structure.ts`, version `local-cv-rules-2.0`, accepte les puces et décorations initiales, variantes françaises/anglaises, certains titres à lettres espacées, libellés séparés par `/`, `&` ou `|`, et titres de sections sur deux lignes proches. Un changement de colonne évite de prolonger arbitrairement la section précédente.

Les événements sont séparés par les dates, intitulés et espacements verticaux des blocs. Les descriptions narratives ne déclenchent pas de nouvel emploi à cause d’une année mentionnée dans une mission. Les phrases terminées par une ponctuation de fin ne sont plus utilisées comme organisations de repli. Les événements conservent leur page et leur passage source.

Les périodes `2025–2026`, `Juin 2026 – Août 2026`, `06/2026 – 08/2026`, `Depuis 2025`, `Septembre 2024 – Présent`, années seules et dates partielles sont couvertes. « Depuis » indique désormais une période en cours. Les catégories restent liées à la section ; une certification n’acquiert pas une période d’emploi. Aucune date manquante n’est inventée.

### Compétences

Les segments libres ne sont plus ajoutés à la liste. Seules les correspondances avec le vocabulaire de compétences/technologies sont proposées, avec limites de mots et libellés canoniques. Les variantes React.js, NodeJS et Postgres sont normalisées. Les titres de sections et coordonnées ne sont pas une source de compétences. Les descriptions peuvent fournir des technologies reconnues, sans être conservées comme compétences entières. Chaque événement possède ses propres correspondances dans son passage source.

Cette approche conservatrice peut manquer un outil absent du vocabulaire. Il reste visible dans le texte source et peut être ajouté lors de la correction facultative. Aucun LLM ni service externe n’a été ajouté.

### État incomplet et conservation

Le message **« Extraction du parcours incomplète »** est affiché lorsque le parcours manque. Sans événement daté exploitable, aucun succès de génération de chronologie n’est annoncé et le profil reste **« Brut »**. L’absence totale d’événements empêche également l’attribution automatique du badge de vérification humaine, même si la case a été cochée.

Le bouton **Réanalyser le CV** relance la lecture du document conservé. Un échec réseau ou d’analyse ne vide plus le résultat précédent. Le PDF, le texte déjà extrait et le brouillon restent disponibles. Les corrections restent facultatives ; elles ne sont pas requises pour faire apparaître le parcours du PDF de test.

Les anciens profils `pdf-text` sans événement daté sont affichés « Brut » par `profileStatus`, sans migration destructive de leur stockage.

### Réanalyse sans doublon

La fiche candidat propose **Réanalyser le CV** lorsqu’un PDF est référencé. Le lien ouvre `/app/importer-cv?reanalyze=<identifiant>` et recharge le fichier existant depuis IndexedDB. Après analyse, **Mettre à jour ce profil** remplace les données extraites sur le même identifiant. Il n’y a aucune création automatique si le profil demandé est absent.

L’origine, la couleur, la date d’entrée et les autres profils sont conservés. Les champs textuels non extraits ne remplacent pas des valeurs existantes par du vide ; l’expérience déclarée inconnue ne remet pas le total existant à zéro. Si aucun nouvel événement n’est extrait, le parcours précédent est conservé et le statut devient « Brut ». Lorsque des événements sont reconnus, ils remplacent le parcours de ce profil après l’enregistrement explicite. La revue de doublons éventuels exclut le profil lui-même et conserve les autres fiches.

Le PDF déjà chargé n’est pas réécrit dans IndexedDB lors d’une simple réanalyse. Si le fichier est absent, la page permet de le sélectionner de nouveau pour ce même profil. Les échecs de stockage conservent le comportement de reprise existant. Les clés de stockage, le moteur de matching, la recherche et le Dashboard n’ont pas été modifiés.

## Cas représentatifs validés

Le nouveau PDF informatique français comporte une page, un en-tête, deux colonnes décalées, un titre à lettres espacées, un titre sur deux lignes, des dates à droite et des périodes sur des lignes séparées.

| Événement | Catégorie | Période extraite |
| --- | --- | --- |
| Licence Informatique | Formation | 2022–2025 |
| Observatoire météo | Projet | 2023, fin inconnue |
| AWS Cloud Practitioner | Certification | 2024 |
| Stage Data | Stage | juin–août 2024 |
| Portail étudiant | Projet | septembre 2024–en cours |
| Master Informatique | Formation | 2025–2026 |
| Certification Python | Certification | 2025 |
| Développeuse web | Expérience | depuis 2025 |
| Stage développement | Stage | juin–août 2026 |

Les sept compétences attendues sont AWS, Docker, Git, Java, Python, React et SQL. Les neuf étapes sont issues de la lecture PDF réelle ; aucun résultat préfabriqué n’est injecté. La courbe existante est générée automatiquement à partir de ces événements. Les cartes et le texte source restent interactifs ; les événements non datés restent hors de la courbe.

Les CV fictifs Alice et Bilal continuent de produire des parcours distincts. Un autre test couvre un document compact bilingue, des compétences présentes sur la ligne du titre et des sections espacées de 16 points. Les tests existants couvrent aussi plusieurs pages, dates invalides, PDF corrompus et documents sans couche texte.

## Vérifications exécutées

| Contrôle | Résultat |
| --- | --- |
| Reproduction avant correction | Le PDF moderne réel produisait 0 événement au lieu de 9 |
| Tests ciblés PDF | 11 tests réussis après la dernière correction |
| Tests ciblés interface | Réanalyse du même profil et conservation après erreur réussies |
| `npm test` | **67 tests réussis**, aucun échec |
| `npm run typecheck` | Réussi ; le build final confirme également TypeScript |
| `npm run lint` | Réussi sans avertissement |
| `npm run format:check` | Réussi |
| `npm run build` | Réussi, route `/api/cv/analyze` incluse |
| `npm run test:cv-api` | **4 PDF** via le serveur de production local : Alice, Bilal et Nora en HTTP 200 avec noms et dates attendus ; PDF sans texte en HTTP 422 `OCR_REQUIRED` |
| `npm run test:routes` | **34 contrôles**, aucun échec |

Les tests d’interface remplacent uniquement le transport HTTP : ils exécutent réellement PDF.js et le parseur. Les tests HTTP utilisent les octets des quatre fichiers PDF et le build Next.js lancé sur `127.0.0.1:3012`. Ce serveur temporaire a ensuite été arrêté. Les tests couvrent la courbe automatique, la relecture du store après sauvegarde, le maintien de l’identifiant lors de la réanalyse, l’absence de doublon, la conservation des autres profils et le statut incomplet.

L’accès visuel a été essayé via Computer Use : le canal natif Windows est indisponible et l’hôte d’accès aux navigateurs est également indisponible. Aucune validation visuelle desktop/mobile en navigateur réel n’est revendiquée. Les tests JSDOM valident la présence du chemin SVG courbé, les cartes, la navigation, la persistance et la réanalyse ; ils ne valident pas les pixels. Le CSS et le composant de courbe existants sont conservés.

## Fichiers modifiés ou ajoutés

- `src/services/pdf-text.ts` : reconstruction et colonnes.
- `src/services/cv-structure.ts` : sections, événements, dates et compétences.
- `src/services/cv-extraction.ts` : statut incomplet et fusion de réanalyse.
- `src/services/profiles.ts` : affichage cohérent des anciens imports incomplets.
- `src/features/import-cv.tsx` : conservation des résultats, relance et mise à jour du même profil.
- `src/features/talents.tsx` : lien de réanalyse et message incomplet.
- `src/app/(workspace)/[role]/[[...path]]/page.tsx` : transmission de l’identifiant de réanalyse.
- `tests/helpers/pdf-fixtures.ts`, `tests/pdf-analysis.test.ts`, `tests/import-cv.test.tsx` : PDF réels et tests de régression.
- `scripts/generate-cv-fixtures.ts`, `scripts/check-cv-analysis.mjs` : fixture moderne et contrôle HTTP.
- `tests/fixtures/cv-nora-deux-colonnes.pdf` : nouveau PDF fictif. Les trois fixtures antérieures ont été régénérées avec le même contenu.
- `docs/RAPPORT_CORRECTION_PARCOURS_CV.md` et `README.md` : rapport et procédure.

Aucune nouvelle bibliothèque installée : PDF.js et pdf-lib déjà présents sont réutilisés. Les composants `career.ts` et `career-path.tsx` ont été examinés, sans modification nécessaire.

## Procédure de réanalyse

1. Redémarrer le serveur du projet (`npm run dev`, ou reconstruire puis lancer `npm run start`).
2. Ouvrir **Base de talents**, puis la fiche du profil concerné.
3. Cliquer **Réanalyser le CV**. Le PDF enregistré se charge automatiquement ; si le fichier manque dans ce navigateur, le sélectionner à nouveau.
4. Cliquer **Analyser le CV** et vérifier les événements et leur texte source. Les corrections sont facultatives.
5. Cliquer **Mettre à jour ce profil**. L’identifiant et le nombre de profils restent inchangés.
6. Actualiser la fiche et ouvrir **Parcours professionnel** pour consulter le schéma enregistré.

Pour un essai indépendant : importer `tests/fixtures/cv-nora-deux-colonnes.pdf`. Neuf événements doivent apparaître sans formulaire. Aucun profil réel ni stockage utilisateur n’a été supprimé pendant les tests ; les essais automatisés utilisent des données fictives et un stockage de test.

## Limites restantes

Le document réel ayant déclenché le signalement reste à vérifier directement. L’OCR n’est toujours pas implémenté : un PDF image conserve le message OCR nécessaire. Les formats très graphiques, colonnes irrégulières, tableaux imbriqués, blocs sans séparateurs et intitulés inconnus peuvent exiger une correction. Une technologie mentionnée dans le texte n’est pas une preuve de niveau de maîtrise. Le résultat structuré est une proposition traçable, pas une garantie d’exhaustivité.
