# SIRH Intelligent — Talent Search : rapport d’améliorations V2

Date : 23 octobre 2026. Projet : `C:\sirh-intelligent-frontend`.

La V2 apporte des corrections ciblées au prototype existant. Les quatre espaces, les parcours métier, la structure Next.js et le calcul `demo-rules-1.0` sont conservés. Les vérifications techniques passent. La revue visuelle dans un véritable navigateur reste à effectuer : aucun navigateur pilotable n’était disponible pendant cette intervention.

## A. État initial

### Ressources et architecture

Le cahier des charges `docs/sirh_intelligent_cadrage_v03.pdf`, les deux images de `design/references/`, le README et `docs/API_INTEGRATION.md` ont été examinés au cours de la mission. Les guides locaux de Next.js sur les layouts/pages et les composants serveur/client ont été consultés. Le README référençait un `RAPPORT_REALISATION.md` absent ; ce lien est remplacé par le présent rapport, sans prétendre qu’un rapport antérieur existait.

Le projet repose sur Next.js 16.4.2, React 19.3.1, TypeScript, Tailwind CSS, Lucide et Recharts. Les versions de dépendances et le lockfile ont été conservés pendant la V2.

| Répertoire | Responsabilité existante conservée |
|---|---|
| `src/app` | App Router, pages publiques, layouts et validation des routes par rôle |
| `src/components` | Store partagé, navigation et composants UI communs |
| `src/features` | Dashboards, recherche, talents, offres, candidatures, CV, administration |
| `src/lib` | Types, jeu initial et utilitaires |
| `src/services` | Matching déterministe, simulation, stockage, contrats préparatoires |
| `src/styles` | Styles communs, styles métier et adaptations responsive |
| `tests`, `scripts` | Tests unitaires, composants JSDOM et contrôle HTTP des routes |

Les profils et opérations métier sont partagés via un store React, persisté sous `sirh-talent-search-v1` dans localStorage. Les PDF sont conservés séparément dans IndexedDB, base `sirh-cv-demo`.

### Interfaces et fonctions disponibles

- Public : accueil, connexion et inscription de démonstration.
- Candidat : tableau de bord, profil éditable, dépôt et aperçu PDF, offres et candidatures.
- Recruteur : indicateurs, recherche, filtres, tri, fiches, matching explicable, recherches sauvegardées, offres et candidatures.
- Conseiller : talents, recherche, offres, rapprochements et suivi local.
- Administrateur : utilisateurs, rôles, sources, collectes, statistiques et paramètres.

Le jeu initial comporte 14 talents, 6 offres dont 5 publiées, 5 candidatures, 4 utilisateurs, 2 sources, 4 traitements et 1 rapprochement. Les compteurs exploitent les tableaux du store ; ces valeurs ne sont pas des objectifs figés dans les écrans.

La base de tests comprenait 21 tests : 12 tests de services et 9 parcours de composants. Un script contrôlait 37 routes valides et 5 routes invalides. Il n’existait pas de validation visuelle automatisée dans un vrai navigateur.

## B. Problèmes détectés

1. De nombreux textes secondaires utilisaient des couleurs très pâles. Par exemple, le placeholder `#96a2b4` sur blanc avait un contraste calculé de **2,58:1**.
2. Les facteurs non précisés du matching recevaient leurs points neutres mais ressemblaient visuellement aux critères évalués. Un total de 100 % pouvait être mal interprété.
3. `simulateExtraction` remplaçait systématiquement le titre, la ville, l’expérience et les compétences par des valeurs fixes, même après correction du profil. Le message de simulation était trop tardif dans le parcours.
4. Plusieurs écrans supposaient que le profil principal était le premier élément du tableau. L’identité du compte administré pouvait diverger de celle du profil candidat.
5. Les rapprochements conservaient uniquement leur dernier statut, sans historique.
6. Les statistiques filtraient les dates par une borne inférieure seulement. Les dates futures pouvaient être incluses. Le sélecteur de période du dashboard administrateur ne modifiait aucun de ses compteurs globaux.
7. Les aides des champs n’étaient pas reliées par `aria-describedby`. Les onglets de fiche n’avaient pas de navigation par flèches et utilisaient des identifiants fixes. Le menu mobile n’encadrait pas le focus.
8. Certaines dispositions mobiles imposaient des rangées sans retour à la ligne. Les tableaux pouvaient défiler mais leur conteneur n’était pas accessible au clavier. Ces risques ont été identifiés dans le code ; ils n’ont pas été mesurés sur des captures navigateur.
9. Un JSON local incompatible déclenchait un jeu initial en mémoire, susceptible de remplacer ensuite la valeur d’origine sans copie de récupération.
10. Le sous-titre de recherche annonçait toujours un classement par correspondance, même avec le tri par expérience.
11. Le contrôle de routes invalides se basait partiellement sur un texte de page. Next.js peut renvoyer une réponse HTTP 200 contenant un signal de page introuvable après le début du streaming.

## C. Modifications effectuées

| Fichiers concernés | Correction et résultat |
|---|---|
| `src/styles/base.css` | Couleur secondaire commune `#52647b`, badges et scores plus lisibles, focus visible étendu aux champs, régions et résumés, retour à la ligne des libellés longs, styles des critères neutres et de l’historique. |
| `src/styles/dashboard.css`, `talents.css`, `jobs.css`, `candidate.css`, `admin.css`, `public.css`, `shell.css` | Harmonisation des descriptions, dates, légendes, métadonnées, aides et placeholders. Fonds clairs, sidebar marine, cartes, graphiques et identité conservés. Textes de sidebar éclaircis lorsque nécessaire ; focus adapté au fond sombre. |
| `src/styles/responsive.css` | Menu fermé masqué aussi pour le focus, contenu flexible, cartes et actions pouvant revenir à la ligne, modales limitées à la hauteur disponible, tableaux contenus, cibles de boutons principales agrandies sur mobile et champs moins petits. Les règles desktop restent en place. |
| `src/components/ui.tsx` | Bouton partagé de type `button` par défaut, avec `aria-busy` pendant le chargement ; formulaires conservant explicitement `type="submit"`. Aides reliées aux contrôles natifs. Modales avec titre unique et retour du focus après fermeture. Le libellé du score devient « Adéquation ». |
| `src/components/app-shell.tsx` | Menu mobile avec focus initial, boucle Tab, fermeture Échap, verrouillage du défilement et contenu extérieur `inert`. Fermeture lors du retour à une largeur desktop. Retour du focus depuis les menus de compte et notifications. |
| `src/lib/types.ts`, `src/services/matching.ts`, `src/features/talents.tsx` | Ajout de `ScorePart.evaluated`, séparation des points évalués et neutres, fond distinct et libellé « Non précisé — non évalué ». Navigation clavier des onglets : flèches, Début, Fin. Aucun changement de calcul ni de version du moteur. |
| `src/features/search.tsx` | Sous-titre conforme au tri choisi. État actif des boutons Sauvegardées/Historique exposé avec `aria-pressed`. Recherche, sauvegarde, relance et contexte de fiche conservés. |
| `src/services/mock.ts`, `src/features/candidate.tsx` | Le formulaire CV clone le profil actuel. Aucun contenu métier n’est remplacé arbitrairement. Message explicite avant dépôt, PDF sélectionné identifié séparément, état du formulaire prérempli/modifié et validation humaine. Délai réduit à 300 ms. Erreur de lecture du fichier gérée ; un chargement IndexedDB tardif ne remplace plus un fichier nouvellement sélectionné. |
| `src/features/candidate.tsx`, `src/components/demo-provider.tsx` | Le dépôt distingue une réussite IndexedDB d’un échec de persistance du profil JSON. En cas d’échec JSON, les saisies restent accessibles et la validation peut être relancée. |
| `src/services/profiles.ts`, `src/lib/seed.ts`, `src/services/storage.ts` | Profil principal recherché par ID `talent-1`. Lien explicite `User.candidateId` ; compatibilité additive avec les sauvegardes V1, sans réinitialisation. |
| `src/features/candidate.tsx`, `admin.tsx`, `public.tsx`, `jobs.tsx`, `dashboard.tsx`, `src/components/app-shell.tsx` | Les écrans concernés utilisent le profil central. Modifications du profil synchronisées vers le compte lié ; modifications administratives du nom/e-mail synchronisées vers ce profil. Une inscription candidat rattache explicitement le nouveau compte au scénario principal. Aucune déduction de métier à partir du nom. |
| `src/features/applications.tsx`, `src/lib/types.ts`, `src/lib/utils.ts`, `src/services/storage.ts` | Historique local optionnel des statuts de rapprochement avec date et heure du Maroc. Les anciennes données affichent leur seul état connu ; les étapes manquantes ne sont pas inventées. Notes et historique sont conservés dans le JSON. |
| `src/services/statistics.ts`, `src/features/dashboard.tsx`, `src/components/demo-provider.tsx` | Fenêtres de N jours bornées par la date de lecture/modification du store. Exclusion des dates futures. Dates de référence visibles, distinction des métriques globales et de période. Le dashboard administrateur affiche explicitement son état global. Axes des graphiques assombris. |
| `src/features/admin.tsx`, `applications.tsx` | Régions de tableaux nommées et accessibles au clavier. Mention visible de simulation locale sur Sources et Collectes. Contrôles existants d’e-mails en doublon, normalisation et nouvelle tentative conservés. |
| `src/components/demo-provider.tsx`, `src/services/storage.ts` | Copie du JSON incompatible avant toute nouvelle écriture. Si la sauvegarde échoue, l’original reste intact et les changements restent en mémoire. Tests spécifiques de corruption et de quota. |
| `src/features/settings.tsx` | Export JSON local, indication de téléchargement séparé du PDF avant réinitialisation, version d’interface V2. Aucun reset des données de l’utilisateur n’a été exécuté pendant l’intervention. |
| `scripts/check-routes.mjs` | Détection du signal `NEXT_HTTP_ERROR_FALLBACK;404` dans les réponses streamées ; contrôle également de son absence sur les routes valides. |
| `tests/interactions.test.tsx`, `tests/v2.test.ts` | Assertions adaptées à la présentation des points ; ajout de 11 tests ciblés et assertions d’historique. Total : 32 tests. |
| `README.md`, `docs/API_INTEGRATION.md` | Documentation du CV, des points neutres, des liens de profil, de l’historique, de la récupération et des résultats de sécurité actualisés. |

### Matching : formule maintenue

Le score reste la somme de quatre facteurs :

- Compétences : `arrondi(60 × compétences correspondantes / compétences demandées)` ; sans compétences, le métier reconnu peut servir de critère binaire 60/0. Sans compétences ni métier, 60 points neutres.
- Expérience : `arrondi(20 × min(années du profil / minimum demandé, 1))` ; sans minimum positif, 20 points neutres.
- Localisation : 10 si elle correspond, 0 sinon ; absente, 10 points neutres.
- Disponibilité : 10 si elle correspond, 0 sinon ; absente, 10 points neutres.

L’exemple DevOps demandé reste à **100 %**, avec Docker/Kubernetes/AWS et six ans pour quatre ans demandés. La fiche affiche **80/80 points évalués + 20 points neutres**. Le test couvre aussi une requête à un seul critère et une recherche textuelle sans facteur structuré.

Aucun score normalisé alternatif n’a été activé. Un éventuel calcul sur les seuls critères applicables demanderait une décision explicite et une autre version. Le score actuel est présenté comme un indicateur simulé d’adéquation, jamais comme une probabilité d’embauche.

### Contrastes mesurés

Calculs de luminance relative sur les couleurs CSS, sans capture navigateur :

| Texte / fond | Ratio |
|---|---:|
| Ancien placeholder `#96a2b4` / blanc | 2,58:1 |
| Secondaire `#52647b` / blanc | 6,06:1 |
| Secondaire `#52647b` / fond `#f5f7fb` | 5,65:1 |
| Secondaire `#52647b` / fond pâle `#e8f8f5` | 5,53:1 |
| Blanc / bouton bleu `#2868ea` | 4,93:1 |
| Secondaire sidebar `#a4b4cb` / marine `#10233f` | 7,47:1 |

Un test vérifie également le seuil de 4,5:1 pour les badges et scores partagés. Cela vérifie ces paires de couleurs, pas une conformité WCAG complète : transparences, superpositions, zoom et rendu effectif doivent être examinés dans le navigateur.

## D. Tests exécutés

### Résultats techniques

| Commande | Résultat final observé |
|---|---|
| `npm run typecheck` | Réussi, code de sortie 0 |
| `npm run lint` | Réussi, aucune erreur ni avertissement |
| `npm test` | **32 réussis, 0 échec, 0 ignoré** ; dernier passage : environ 16,25 s |
| `npm run format:check` | Réussi, tous les fichiers contrôlés conformes à Prettier |
| `npm run build` | Réussi avec Next.js 16.4.2 / Turbopack ; compilation, TypeScript et génération terminés |
| `npm run start -- --port 3002` | Serveur de production local démarré pour le contrôle HTTP |
| `npm run test:routes` avec `TEST_BASE_URL=http://127.0.0.1:3002` | **42 contrôles réussis, 0 échec** : 37 routes valides et 5 invalides |
| `npm audit --cache .cache/npm --offline=false --loglevel=http` | Réponse HTTP 200 du registre npm ; **0 vulnérabilité signalée** |
| `npm audit --omit=dev --cache .cache/npm --offline=false --loglevel=http` | Réponse HTTP 200 ; **0 vulnérabilité de production signalée** |

`--offline=false` force une consultation en ligne plutôt qu’une conclusion tirée d’un cache absent. Les tests et builds ont été autorisés hors du bac à sable pour permettre les processus Node locaux. Ils n’ont utilisé aucun compte utilisateur réel ni stockage d’un navigateur utilisateur.

Quatre routes invalides répondent HTTP 200 avant de signaler le not-found dans le flux Next.js. Le script vérifie ce signal ; il ne prétend pas qu’elles renvoient toutes un statut HTTP 404. Les tests HTTP ne vérifient pas l’hydratation ni les interactions du navigateur.

### Échecs intermédiaires corrigés

- Premier lint V2 : apostrophe ASCII non échappée dans un texte JSX, référence utilisée dans un nettoyage d’effet, variable de date inutilisée. Corrections appliquées, lint final propre.
- Après ajout du test de navigation : le faux routeur utilisait `hmrRefresh`, absent de l’interface de cette version Next.js. Lecture du type installé, remplacement par son champ requis `bfcacheId`, puis typecheck réussi.
- Aucun échec de scénario métier dans les passages de la suite V2 exécutés. Les assertions de libellés ont été mises à jour pour les points « obtenus ».
- L’inventaire des processus via CIM était refusé dans le bac à sable. Il n’a pas été nécessaire pour les tests : un serveur dédié sur le port 3002 a été lancé puis arrêté via sa session. Aucun serveur préexistant de l’utilisateur n’a été arrêté.

### Couverture des parcours demandés

| Parcours | Vérification effectuée | Limite |
|---|---|---|
| CV candidat | Faux PDF refusé, fichier valide, formulaire, correction, validation, lecture IndexedDB, conservation du métier/ville/années/compétences | Affichage natif du PDF non vérifié |
| Recherche recruteur | Analyse, chargement, filtres, sélection, contexte de fiche, explications et état vide | Revue visuelle et navigation réelle Next à faire |
| Recherche sauvegardée | Enregistrement, présence, lien de relance et restauration des filtres | Évaluation dans JSDOM |
| Recrutement | Création/modification d’offre, masquage du brouillon, candidature, blocage du doublon, changement de statut et retrait | Pas de workflow serveur |
| Conseiller | Création, statut, persistance et historique local | Pas d’historique serveur ni d’audit sécurisé |
| Administrateur | Ajout, rôle, désactivation, collecte répétée, doublon, réessai et normalisation | Simulation locale uniquement |
| Cohérence inter-espaces | Modification complète du profil, formulaire CV conservé, compte administrateur et fiche conseiller à jour, restauration JSON | Pas de comptes réellement isolés |
| Responsive/accessibilité | Règles CSS revues ; clavier menu, notifications, recherche globale, modale et onglets testés | Dimensions, débordements, lecteur d’écran et rendu natif à vérifier manuellement |

Les tests utilisent JSDOM et fake-indexeddb. Leur remise à zéro concerne uniquement cet environnement isolé. Le test de retour du focus d’une modale simule l’événement natif `cancel` associé à Échap ; il ne constitue pas un test E2E du gestionnaire natif de dialogue.

### Analyse des dépendances

Les journaux npm du 22 octobre conservaient l’alerte élevée [GHSA-vfj7-8cjw-p6xm](https://github.com/advisories/GHSA-vfj7-8cjw-p6xm), concernant un épuisement de pile par motifs profondément imbriqués dans `braces`. Les cinq entrées appartenaient à une même chaîne transitive de **développement** :

`eslint-config-next@16.4.2 → @next/eslint-plugin-next@16.4.2 → fast-glob@3.3.1 → micromatch@4.0.8 → braces@3.0.3`

`npm ls` confirme que ces versions restent installées. Les audits en ligne du **23 octobre 2026** renvoient maintenant zéro alerte, y compris pour le graphe complet. Ce résultat ne prouve pas que le code a été corrigé : aucune dépendance n’a changé pendant la V2 et la cause de la différence entre réponses du registre n’a pas été établie.

La rétrogradation auparavant proposée vers une configuration Next 14 n’a pas été appliquée. Aucun `npm audit fix --force`, override forcé ni changement majeur n’a été exécuté. Une éventuelle mise à jour compatible devra être examinée si l’alerte réapparaît. Les outils de lint ne sont pas incorporés au bundle navigateur, mais restent utilisés dans l’environnement de développement et de construction.

## E. État final et vérification dans le navigateur

### Fonctionnalités conservées et limites

Toutes les interfaces existantes et les parcours principaux sont conservés. Les composants partagés ont été corrigés sans reconstruction du projet. Aucun backend, scraping, service IA, stockage distant ou authentification réelle n’a été ajouté. Aucun push ni commande Git destructive n’a été exécuté.

Le prototype reste un scénario partagé avec un profil candidat principal. L’inscription candidat modifie l’identité de ce scénario ; elle ne crée pas une isolation multi-utilisateur. La recherche reconnaît un vocabulaire limité. Les catégories des graphiques utilisent des règles de démonstration et les données locales, pas une classification IA.

La persistance localStorage/IndexedDB n’est pas transactionnelle entre les deux bases. Une alerte signale les échecs, mais ce prototype ne fournit ni gestion serveur des conflits entre onglets, ni authentification, ni audit immuable. La date de référence des statistiques se renouvelle à la lecture ou modification du store ; actualiser la page pour renouveler une vue restée ouverte longtemps sans action.

Il n’existe pas de pagination artificielle : la petite base est affichée après filtrage. Les contrats de services restent préparatoires. `docs/API_INTEGRATION.md` décrit les futures frontières Spring Boot, REST, IA, extraction et collecte, sans annoncer d’intégration réalisée.

### Revue manuelle restant à effectuer

Utiliser un **profil navigateur séparé ou une fenêtre privée** pour les essais qui modifient des données, afin de préserver la démonstration personnelle. Pour tester la persistance après fermeture, préférer un profil de test persistant. Garder la même origine, notamment le même nom d’hôte et le même port.

Dans les outils de développement du navigateur, tester successivement :

| Largeur | Écrans et points à examiner |
|---:|---|
| 1920, 1440, 1366 px | Dashboards des rôles, graphique/légendes, sidebar et espacements ; recherche et fiche côte à côte lorsque prévu |
| 768 px | Menu mobile, empilement des colonnes, ouverture/fermeture des modales, formulaires CV et tableaux |
| 375, 390, 430 px | Noms longs, cartes, boutons, filtres, fiche candidat, modales défilables, tableau consultable horizontalement ; absence de débordement global inutile |

Procédure fonctionnelle courte :

1. `/candidat/profil` : modifier nom, titre, compétences, expérience et ville. Enregistrer puis actualiser.
2. `/candidat/cv` : déposer un PDF de test inférieur à 5 Mo. Vérifier le message « pas d’extraction automatique », le nom du fichier, l’aperçu et les informations précédemment corrigées. Modifier, cocher la validation et enregistrer. Vérifier le téléchargement.
3. `/recruteur/recherche` : chercher `Docker Kubernetes AWS, quatre ans minimum` sur un profil possédant ces compétences et six ans d’expérience. Ouvrir « Matching explicable » : 100 %, dont 80/80 évalués et 20 neutres. Vérifier aussi une recherche à une compétence, un filtre excluant tous les résultats et le tri par expérience.
4. Enregistrer puis relancer la recherche. Ouvrir la fiche complète et vérifier le contexte conservé.
5. Créer une offre publiée, postuler côté candidat, passer la candidature en Entretien côté recruteur, puis consulter le nouveau statut côté candidat.
6. `/conseiller/rapprochements` : associer un talent et une offre, modifier le statut, ouvrir l’historique, éditer la note et actualiser.
7. `/administrateur/utilisateurs` : vérifier l’identité liée, créer/modifier un compte fictif et essayer un e-mail déjà présent. Dans Sources, lancer deux collectes de la même source ; la seconde ne doit pas recréer Rayan. Dans Collectes, filtrer, ouvrir le détail, réessayer une erreur et normaliser un profil brut.
8. Au clavier : ouvrir le menu mobile, parcourir avec Tab/Shift+Tab, fermer par Échap ; ouvrir une modale et vérifier le retour au déclencheur. Dans une fiche, déplacer les onglets avec les flèches, Début et Fin. Vérifier la visibilité du focus, le zoom à 200 % et une lecture avec un lecteur d’écran.

Ces vérifications visuelles et natives ne sont **pas déclarées réussies** dans ce rapport. Elles constituent la dernière validation humaine avant la soutenance.

### Sauvegarde et récupération locales

Avant une réinitialisation volontaire : dans `/administrateur/parametres`, cliquer **Exporter les données JSON**. Télécharger séparément le PDF depuis `/candidat/cv`. Le JSON ne contient pas le binaire PDF. Aucune importation automatique n’est présentée dans l’interface.

Pour restaurer manuellement une sauvegarde compatible :

1. Conserver d’abord une copie des données et du PDF actuels. Fermer les autres onglets du prototype pour éviter une écriture concurrente.
2. Sur la même origine, ouvrir les outils du navigateur, Application/Stockage, puis localStorage. Remplacer uniquement la valeur de `sirh-talent-search-v1` par le JSON sauvegardé, intact, contenant `version: 1` et les tableaux du prototype. Ne pas modifier les autres clés ni vider tout le stockage.
3. Actualiser la page et vérifier les profils, offres et suivis. Redéposer et valider le PDF sauvegardé si nécessaire.

Si le JSON est incompatible, le programme conserve sa chaîne brute sous `sirh-talent-search-v1-recovery`, ou une clé suffixée par un horodatage si une copie existe déjà. Exporter également cette valeur pour diagnostic. Elle peut nécessiter une réparation ; ne pas la considérer automatiquement comme une sauvegarde exploitable. Si la copie est impossible, l’application bloque le remplacement de la valeur d’origine et conserve les nouvelles modifications en mémoire.

## F. Lancement

Les dépendances sont déjà présentes. Pour lancer le prototype :

```powershell
cd C:\sirh-intelligent-frontend
npm run dev
```

Ouvrir `http://127.0.0.1:3000/recruteur`, puis utiliser le menu du compte pour changer d’espace. Aucun secret ni fichier `.env` n’est requis. Si une réinstallation est nécessaire, exécuter `npm ci` avant le démarrage.

Version optimisée, après arrêt du serveur occupant le même port :

```powershell
npm run build
npm run start
```

Contrôle des routes avec un serveur disponible :

```powershell
npm run test:routes
```

Pour reproduire le contrôle sur le port de test dédié, dans un premier terminal :

```powershell
npm run start -- --port 3002
```

Puis, dans un second terminal :

```powershell
$env:TEST_BASE_URL = 'http://127.0.0.1:3002'
npm run test:routes
```

Arrêter le serveur avec `Ctrl+C`. Le serveur de validation lancé pour cette mission a été arrêté après les contrôles ; les serveurs préexistants n’ont pas été modifiés.
