# Importation de CV et parcours professionnel — Scénario B

> **Rapport historique de la première version.** Le mode manuel décrit ci-dessous a été remplacé par une extraction réelle et automatique dans le module Conseiller. Consulter [le rapport de correction et les vérifications actuelles](RAPPORT_EXTRACTION_REELLE_CV.md). Le formulaire de correction reste facultatif après génération du parcours.

Date : 29 octobre 2026. Projet : `C:\sirh-intelligent-scenario-b`.

## Résultat

Le Conseiller peut ouvrir `/app/importer-cv` depuis le Dashboard ou la sidebar, choisir un PDF, saisir les informations et les étapes, vérifier une courbe interactive, puis enregistrer un nouveau profil. Le PDF et le parcours sont retrouvés depuis la Base de talents. Le parcours public existant est conservé.

La revue préalable a porté sur le README, les guides Next.js locaux, le dépôt public, les composants UI, le store, les modèles, la recherche, les fiches, le cahier des charges v0.3 et les deux références visuelles du dossier `design/references`. La direction visuelle existante reste utilisée : sidebar marine, fond clair, cartes blanches, actions bleues et typographie actuelle.

## Architecture

- Le routeur existant `[role]/[[...path]]` expose la nouvelle page dans le layout et la garde de session existants. Aucun nouveau rôle ni compte n’est créé.
- `ImportCVPage` gère les trois étapes, le document, le brouillon, les validations, la revue des doublons et la confirmation d’enregistrement.
- `CareerEditor` fournit le formulaire réutilisable des cinq catégories, avec ajout, modification et suppression d’entrées.
- `CareerPath` construit la visualisation SVG à partir des événements du profil et ouvre leurs détails dans le composant `Modal` existant.
- `career.ts` isole les dates partielles, les périodes, la validation, le classement et la géométrie de la courbe.
- `cv-extraction.ts` définit le contrat `CVExtractionGateway`, l’adaptateur manuel, le brouillon vide, l’exemple fictif explicite, la conversion vers `Candidate` et la création additive.
- Les composants `Card`, `PageHeader`, `Field`, `Button`, `ActionLink`, `Badge`, `Empty`, `Modal` et le lecteur PDF des fiches sont réutilisés. Les services PDF et le provider existants restent utilisés.

## Fichiers créés

| Fichier | Fonction |
| --- | --- |
| `src/features/import-cv.tsx` | Assistant d’importation et enregistrement |
| `src/components/career-editor.tsx` | Éditeur des événements |
| `src/components/career-path.tsx` | Courbe et détails interactifs |
| `src/services/career.ts` | Dates, classement, validation et tracé SVG |
| `src/services/cv-extraction.ts` | Contrat, mode manuel, exemple et création de profil |
| `src/styles/import-cv.css` | Styles du module et adaptations responsive |
| `tests/career.test.ts` | Six tests des services, de la migration et du scoring |
| `tests/import-cv.test.tsx` | Sept tests d’interactions et de stockage |
| `docs/RAPPORT_IMPORT_CV_PARCOURS.md` | Présent rapport |

## Fichiers modifiés

| Fichier | Modification |
| --- | --- |
| `src/lib/types.ts` | Modèle `CareerEvent`, champs optionnels et nouvelle provenance |
| `src/services/storage.ts` | Validation additive des champs de parcours et de la provenance |
| `src/services/profiles.ts` | Libellé de la provenance Conseiller |
| `src/features/business-dashboard.tsx` | Lien direct d’import, compteurs et derniers imports incluant le Conseiller |
| `src/features/talents.tsx` | Onglet du parcours visuel, filtre de provenance, contact et libellé de vérification |
| `src/components/app-shell.tsx` | Entrée « Importer un CV » |
| `src/app/(workspace)/[role]/[[...path]]/page.tsx` | Résolution de `/app/importer-cv` |
| `src/app/globals.css` | Import des styles du module |
| `scripts/check-routes.mjs` | Ajout de la route d’importation aux contrôles HTTP |
| `tests/scenario-b.test.tsx` | Vérification du lien direct remplaçant l’ancien modal préparatoire |

## Modèle de données et compatibilité

`Candidate` conserve tous ses champs historiques et reçoit les champs optionnels suivants :

```ts
careerEvents?: CareerEvent[];
contact?: string;
importMode?: "manual" | "demonstration";
```

```ts
type CareerEventKind =
  | "education"
  | "employment"
  | "internship"
  | "certification"
  | "project";

interface CareerEvent {
  id: string;
  kind: CareerEventKind;
  title: string;
  organization: string;
  start: string;
  end: string;
  ongoing: boolean;
  description: string;
  skills: string[];
}
```

Les dates sont stockées telles que renseignées : `AAAA`, `AAAA-MM`, `AAAA-MM-JJ` ou chaîne vide. Aucun mois, jour ou début n’est ajouté dans les données sauvegardées. Une certification utilise uniquement `start`. Un projet peut ne pas avoir d’organisation.

La provenance `CV importé par le Conseiller` complète les trois valeurs existantes. Les profils historiques restent valides sans les nouveaux champs. Le stockage conserve sa version V1, sa clé `sirh-talent-search-v1` et sa logique de récupération. La restauration préserve les événements et leur précision. Des tests vérifient la restauration d’anciens profils, les nouveaux champs, les événements invalides et les identifiants d’événements dupliqués.

Lors d’un nouvel import, les formations sont également projetées dans `education`, et les emplois/stages dans `experiences`, afin d’alimenter les sections historiques de la fiche. Aucun événement n’est inféré des anciennes chaînes de texte : la nouvelle vue reste explicitement vide pour un profil sans événements structurés.

## Importation et vérification

1. **Document PDF** : sélection ou glisser-déposer d’un fichier, remplacement, contrôle de l’extension, du type MIME, de la signature `%PDF-` et de la limite de 5 Mo. Le contrôle réutilisé ne valide pas la structure complète d’un PDF.
2. **Informations et étapes** : formulaire initialement vide, nom, titre, localisation, contacts, résumé, compétences principales, expérience confirmée, disponibilité, préférences et langues. Les cinq catégories acceptent plusieurs entrées. Les dates impossibles, les fins antérieures aux débuts connus et les périodes incohérentes sont signalées.
3. **Parcours et validation** : résumé, courbe, détails, retour à la correction, confirmation humaine obligatoire et enregistrement.

Les étapes sont annoncées dans un indicateur de progression. Les titres et résumés d’erreurs reçoivent le focus. Les champs obligatoires sont indiqués. Les données restent dans le brouillon lors d’un aller-retour entre étapes. Le remplacement du PDF conserve les informations saisies et impose une nouvelle confirmation.

Le mode **saisie manuelle** ne lit pas les informations du document. Le bouton d’exemple demande explicitement de remplacer les champs par des données fictives sans lien avec le PDF. Le mode de démonstration reste visible sur l’import et dans la provenance de la fiche enregistrée.

Le contrat `CVExtractionGateway.prepare(file)` permet d’isoler une future proposition de données de l’interface et de l’enregistrement. L’unique adaptateur utilisé actuellement renvoie un brouillon vide. Une intégration réelle devra préciser le mode d’extraction, sa version, ses avertissements et le traitement de ses résultats avant de conserver la même validation humaine. Aucun appel réseau ou service NLP n’est branché.

## Visualisation et chronologie

La route SVG est ouverte et constituée de courbes de Bézier cubiques, avec tangentes raccordées et positions alternées. Sa hauteur et le nombre de segments dépendent du nombre d’événements datés. Elle conserve une courbure pour un seul événement et s’allonge pour les parcours importants.

Les cartes blanches alternent autour de la route sur grand écran. Les couleurs des catégories restent discrètes. Chaque carte affiche la période, le type, le titre, l’organisation disponible, une description courte et jusqu’à trois compétences. Le texte complet et toutes les compétences sont accessibles dans le détail. La sélection colore la carte et agrandit le nœud associé.

Les cartes sont de vrais boutons accessibles avec Tab puis Entrée ou Espace. Le modal réutilisé présente les détails et les actions « Étape précédente » / « Étape suivante ». Sa fermeture restaure le focus. Le nouvel onglet de fiche conserve la navigation par flèches, Home et End des onglets existants.

Le classement utilise le début connu. Les intervalles internes de comparaison servent uniquement à tenir compte de la précision, jamais à produire une date affichée ou persistée. Les événements de même début ou dont les dates partielles ne permettent pas de décider de l’ordre sont marqués « ordre relatif incertain ». Les durées peuvent se chevaucher ; l’espacement graphique n’indique pas une durée. Un événement sans début, même s’il possède une date de fin, reste dans la zone séparée « Sans date de début connue », sans position chronologique prétendue.

Sur une zone de visualisation de moins de 640 px, la route courbée passe à gauche et les cartes restent dans une colonne à droite. Cette adaptation par conteneur fonctionne aussi dans une fiche compacte de recherche. Sous 600 px, les formulaires utilisent une colonne et les commandes se réorganisent. Les animations de sélection respectent `prefers-reduced-motion`. Ces règles ont été examinées dans le code ; le rendu réel reste à vérifier, voir les limites de validation ci-dessous.

## Stockage, doublons et reprise sur erreur

Le PDF est enregistré par `saveCV` dans IndexedDB (`sirh-cv-demo`, magasin `files`), sous l’identifiant UUID du nouveau candidat. Les informations et événements sont ajoutés au store partagé, puis persistés par le provider existant dans localStorage. Les URL d’aperçu sont révoquées lorsqu’elles sont remplacées ou quittées. Aucun PDF n’est envoyé à un tiers.

La détection simple signale un e-mail ou un nom identique après normalisation, ou un contact numérique identique d’au moins huit chiffres. Les contacts vides ne provoquent pas de doublon. Le Conseiller peut ouvrir la fiche existante dans un autre onglet, revenir à sa saisie ou confirmer la création d’un profil distinct. Les identifiants des profils examinés sont revérifiés lors de l’ajout. Aucun profil existant n’est écrasé. Une deuxième création avec le même identifiant est refusée.

En cas d’échec IndexedDB, aucun profil n’est ajouté et le brouillon reste disponible pour réessayer. Si localStorage échoue après le stockage du PDF, le comportement existant du store conserve le profil en mémoire ; l’interface annonce explicitement cette limite et propose une nouvelle sauvegarde locale sans créer un second profil. Il n’existe pas de transaction atomique entre IndexedDB et localStorage : une interruption entre les écritures peut laisser un PDF sans fiche. Les écritures concurrentes entre onglets restent soumises aux limites existantes du prototype local.

Le brouillon non enregistré n’est pas persistant. Quitter ou actualiser la page avant l’enregistrement perd la saisie. Les profils enregistrés et PDF restent disponibles sur la même origine ; changer entre `localhost`, `127.0.0.1` ou les ports change le stockage utilisé.

## Base de talents, Dashboard et matching

Le candidat ajouté rejoint immédiatement le tableau partagé `candidates`. Il apparaît dans les recherches par nom et compétences, dans le filtre de provenance, dans les derniers imports et dans les deux compteurs de profils/CV du Dashboard. Le troisième compteur conserve sa logique existante du journal des recherches.

Le matching continue d’utiliser `skills`, `years`, `city` et `availability`. Les années d’expérience sont saisies et confirmées ; elles ne sont pas calculées en additionnant des périodes susceptibles de se chevaucher. Les compétences d’un événement ne sont pas injectées implicitement dans les compétences principales : l’interface demande de les vérifier dans ce champ si elles doivent participer au matching.

Le fichier `src/services/matching.ts` et sa formule 60/20/10/10 n’ont pas été modifiés. La comparaison des empreintes SHA-256 confirme également que les services PDF, le provider, les données initiales, les parcours public/historique de CV et les fichiers de dépendances sont inchangés. Aucun nettoyage ni réinitialisation du stockage réel de l’utilisateur n’a été effectué.

## Vérifications exécutées

| Vérification | Résultat |
| --- | --- |
| `npm run typecheck` | Réussi |
| `npm run lint` | Réussi |
| `npm test` | 54 tests réussis, zéro échec, zéro test ignoré |
| `npm run format:check` | Réussi |
| `npm run build` | Réussi après le dernier ajustement responsive |
| `npm run test:routes` | 34 routes contrôlées sur le build final à `http://127.0.0.1:3012`, zéro échec |

Les 13 nouveaux tests couvrent les dates partielles et invalides, les chevauchements, les débuts absents, les courbes de 1 à 100 événements, le contrat manuel, la création additive, les doublons, les restaurations V1, la sélection et le remplacement d’un PDF, le glisser-déposer, les rejets de format/signature/taille, l’aperçu, les cinq catégories de saisie, l’édition et la suppression, la validation humaine, le clavier, la persistance, la réouverture de la fiche et du PDF, les compteurs et derniers imports, la présence dans la base et le scoring. Deux tests simulent aussi les échecs IndexedDB et localStorage ainsi que leur reprise.

Les tests historiques continuent de couvrir le dépôt public, la recherche, les sauvegardes, les filtres, la navigation, les migrations et les anciens modules conservés. Le test du Dashboard vérifie désormais le lien direct vers l’import.

## Limites et validation visuelle restante

- Les tests React utilisent JSDOM et IndexedDB simulé, avec uniquement des données fictives. Ils vérifient les interactions et états, pas les pixels ni le rendu natif du document PDF.
- L’accès au navigateur automatisé a été tenté dans cette session. Les outils signalent `The browser access host is unavailable` et `Computer Use native pipe is unavailable ... (os error 2)`. Aucune capture ni revue visuelle en navigateur réel n’a pu être réalisée.
- La validation visuelle responsive aux largeurs 1440, 1280, 768 et 390 px reste donc à effectuer. Ne pas confondre les règles CSS inspectées et les tests clavier réussis avec une validation visuelle réelle.
- L’extraction PDF/NLP, l’authentification serveur, le backend et le matching sémantique restent absents ou simulés selon les fonctions existantes. L’exemple est explicitement fictif ; aucune extraction réelle n’est annoncée.
- Les anciens parcours sans données structurées restent dans leurs sections historiques. La nouvelle courbe n’invente aucune étape pour les remplir.
- Le stockage du prototype n’est ni un coffre-fort documentaire, ni une base de données sécurisée de production. Utiliser uniquement des CV fictifs pour les démonstrations.

## Procédure de vérification dans le navigateur

```powershell
cd C:\sirh-intelligent-scenario-b
npm run dev -- --port 3000
```

1. Ouvrir `http://127.0.0.1:3000/connexion`, démarrer la session Conseiller de démonstration et ouvrir le Dashboard. Cliquer « Importer un CV » ; la page `/app/importer-cv` doit apparaître sans l’ancienne fenêtre préparatoire. Vérifier également le lien de sidebar.
2. Déposer un PDF fictif de moins de 5 Mo. Vérifier l’aperçu et le lien d’ouverture externe. Essayer un fichier non PDF, un faux `.pdf` et un fichier trop volumineux. Remplacer le document par un autre PDF valide.
3. Passer à la saisie. Vérifier que les champs sont vides. Ajouter manuellement une formation, un emploi, un stage, une certification et un projet. Saisir un contact fictif, des compétences et une expérience confirmée.
4. Essayer une fin avant le début et une date impossible ; la progression doit être refusée. Tester une année seule, un mois, deux événements la même année, un emploi en cours, des périodes qui se chevauchent et un projet sans date. Supprimer une entrée puis en ajouter une autre.
5. Tester séparément le bouton de démonstration : sa confirmation doit indiquer que les informations sont fictives et remplacent la saisie. Vérifier que les dates manquantes restent absentes.
6. Ouvrir la visualisation. Vérifier la ligne bleue non droite, les cartes, la distinction des catégories et la zone non datée. Ouvrir les détails, passer à l’étape suivante/précédente et fermer avec Échap. Refaire au clavier avec Tab et Entrée ; vérifier le retour du focus.
7. Revenir modifier une date et vérifier le nouvel ordre. Confirmer la vérification et enregistrer. Noter l’identifiant de la fiche. Vérifier la provenance, les formations et expériences historiques, le nouvel onglet, le PDF et les compteurs du Dashboard.
8. Actualiser sur la même origine. Rechercher le profil dans la Base de talents et filtrer sur « CV importé par le Conseiller ». Faire une recherche React/TypeScript, ouvrir le profil depuis les résultats et contrôler que le matching contextuel est toujours présent.
9. Refaire un import portant le même nom ou e-mail. Vérifier le signalement de doublon, l’ouverture de la fiche existante, l’annulation et, si souhaité pour le test, la création distincte sans écrasement.
10. Répéter les points visuels en 1440, 1280, 768 et 390 px : sidebar mobile, formulaire en une colonne, courbe encore serpentante, absence de débordement, lisibilité des cartes et boutons, modal défilable et focus visible. Vérifier aussi la fiche compacte depuis la recherche.

Arrêter le serveur de démonstration avec Ctrl+C une fois la vérification terminée.
