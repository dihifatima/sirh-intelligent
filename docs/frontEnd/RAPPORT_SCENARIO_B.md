# Rapport de transformation — SIRH Talent Search, scénario B

Réalisation du 24 octobre 2026 dans `C:\sirh-intelligent-scenario-b`. Aucun fichier du dossier original `C:\sirh-intelligent-frontend` n’a été modifié. La copie fournie ne contient pas de dépôt Git exploitable ; aucun commit n’a été créé.

## 1. Audit du projet initial et stratégie

Le README, le cahier des charges v0.3, les deux références PNG de `design/references/`, le routage, les composants, les données et les tests ont été examinés avant modification. Les guides locaux Next.js de `node_modules/next/dist/docs/` ont été lus pour les pages/layouts asynchrones, paramètres de route et redirections.

Le prototype combinait A et B : quatre rôles sélectionnables, un routeur dynamique par rôle, un store local partagé, 14 talents, offres, candidatures, rapprochements et administration. Le dépôt CV existant mettait à jour le candidat principal `talent-1`. Le matching isolé utilisait déjà les poids 60/20/10/10 avec explications et neutralité des critères absents.

Le design validé était déjà implémenté : sidebar marine, fond clair, bleu d’action, turquoise IA, cartes arrondies, Lucide, Recharts, règles responsive et états interactifs. Les briques de stockage étaient robustes : clé localStorage V1, stockage PDF IndexedDB, récupération de JSON incompatible, avertissements de quota et synchronisation inter-onglets.

**Stratégie retenue :** adapter le routeur et les écrans existants, conserver les services et le design, isoler un espace métier `/app`, réutiliser le dépôt avec un brouillon public indépendant, regrouper sources et traitements, enrichir les filtres et préserver le calcul du score. Les modules A ont été débranchés du routage, sans effacer leurs données ou casser les services communs.

## 2. Pages conservées

Recherche naturelle et sauvegardes ; base de talents et fiches ; sources de collecte et journal ; préférences simples. Les composants de tableau, cartes, badges, modales, boutons, champs et scores restent ceux du prototype. Le moteur de règles, le stockage et la simulation de collecte sont réutilisés.

## 3. Pages adaptées et nouvelles interfaces

- **Accueil :** deux parcours RH/dépôt, suppression des quatre cartes d’espaces et du vocabulaire multi-acteurs, conservation du hero et du visuel produit.
- **Connexion :** rôle RH unique, e-mail et mot de passe fictif validés, erreurs, affichage du mot de passe, entrée directe dans la démo. Aucun mot de passe conservé.
- **Espace RH :** routes `/app`, garde de session locale, sidebar limitée à B, menu de session sans changement de rôle, aide adaptée.
- **Dashboard B :** statistiques issues du store, profils collectés et CV, journal de recherches sans compter les sauvegardes comme des exécutions, recherche et suggestions, matchs de la dernière recherche ou exemple identifié, profils récents, pipeline et provenances.
- **Résultats :** provenance, correspondances et écarts sur chaque ligne, scores explicitement simulés.
- **Fiche :** suppression de l’évaluation par offre et du rapprochement ; requête/filtres conservés dans le lien aller-retour ; aucun score sans recherche active ; contact fictif et traçabilité visibles.
- **Base :** filtres compétence, expérience et statut ajoutés aux filtres texte, ville et source existants ; remise à zéro cohérente.
- **Dépôt public :** formulaire partagé et validations PDF existantes, brouillon indépendant, nom/e-mail à saisir, exemples de compétences explicites, nouvel identifiant stable, PDF associé, provenance CV candidat et ajout à la base commune.
- **Confirmation :** écran public dédié, référence, résumé, date, document et limites de traitement ; état vide si référence absente.
- **Sources et collectes :** écrans existants réunis dans l’espace RH ; simulation, doublons, normalisation et reprise d’erreur conservés.
- **Paramètres :** session RH, préférences simples, règles versionnées, limites et déconnexion.

Les 12 interfaces de la mission correspondent à 11 routes : les résultats partagent la recherche et les collectes partagent leur page avec les sources. L’inventaire détaillé figure dans `SCENARIO_B_INTERFACES.md`.

## 4. Pages retirées du parcours

Les tableaux de bord candidat/conseiller/administrateur, profils candidats authentifiés, catalogue d’offres, candidatures, rapprochements, gestion d’utilisateurs/rôles et inscription ne sont plus accessibles comme espaces fonctionnels. Les anciennes URL redirigent vers `/app`, `/deposer-cv` ou `/` selon leur usage. Les anciennes fonctions n’existent pas sous `/app` et affichent un état 404.

Le code historique de certains domaines et ses tests restent présents afin de conserver la compatibilité et d’éviter une suppression de dépendances non nécessaire. Leur présence dans les sources ne crée aucune route accessible.

## 5. Composants et services réutilisés

`DemoProvider` et `withActivity`, composants `ui.tsx`, `AppShell`, `SearchComposer`, `TalentRow`, `TalentDetail`, `CVViewer`, champs et lecture de formulaire de `candidate.tsx`, `DistributionChart`, `SourcesPage`, `CollectionsPage`, services `matching`, `mock`, `cv-storage`, `storage`, `profiles`, types et jeu initial.

## 6. Données, migration et fonctions développées

Le schéma racine reste en version 1 et utilise la même clé `sirh-talent-search-v1` et la même base IndexedDB `sirh-cv-demo`. Les documents existants ne sont ni supprimés ni déplacés.

Trois profils sont ajoutés aux 14 existants : Aya Benomar (Data Engineer), Samir El Amrani (cybersécurité) et Inès Amrani (mobile). La restauration d’un ancien jeu V1 ajoute uniquement les profils complémentaires absents, en protégeant les identifiants/e-mails existants et les corrections. Les anciennes sessions de rôle A sont fermées ; les données historiques restent conservées.

Le service de profils prépare un brouillon public sans réutiliser `talent-1`, refuse un e-mail appartenant à un autre profil et insère/met à jour un même identifiant. Le dépôt n’ouvre aucun compte candidat. La validation sauvegarde d’abord le PDF, puis le profil normalisé ; une erreur de persistance n’est pas présentée comme un dépôt durable confirmé. Les métadonnées optionnelles `ingestedAt` et `processingStatus` sont validées à la lecture. Les anciens profils utilisent `updatedAt` et « Normalisé » comme repli.

Les libellés affichés distinguent « CV candidat », « Collecte web simulée » et « Profil de démonstration historique ». Les valeurs internes restent compatibles avec V1.

La récupération des données incompatibles et l’alerte lorsque le stockage est indisponible sont préservées. La migration additive s’effectue à la lecture et est durablement écrite à la prochaine modification ; une nouvelle lecture reste idempotente. La procédure facultative de sauvegarde, restauration et remise à zéro est documentée dans le README. Aucun reset automatique n’a été appliqué au navigateur de l’utilisateur.

## 7. Matching et fonctions simulées

La formule `demo-rules-1.0` est inchangée : compétences 60 %, expérience 20 %, ville 10 %, disponibilité 10 %. Les critères absents gardent leurs points neutres. Le dictionnaire de détection a été étendu à Spark, Airflow, Flutter, Dart, React Native, SIEM, cybersécurité et aux métiers associés. Cette extension de vocabulaire est explicitement documentée ; elle ne change aucun poids ou calcul de points.

Le score est présenté comme un indicateur simulé, sans décision automatisée. Les explications distinguent points évalués, points neutres, compétences présentes et manquantes. La fiche directe sans recherche ne montre aucun score.

Restent simulés : authentification, lecture/extraction du PDF, collecte web, interprétation générale du langage, embeddings/recherche vectorielle, service IA et persistance backend. Le formulaire propose des exemples corrigibles ; il ne prétend pas lire le document. Le code n’intègre aucun Spring Boot, PostgreSQL, pgvector ou service Python.

## 8. Fichiers créés ou modifiés

| Groupe | Fichiers |
|---|---|
| Routage et métadonnées | `src/app/(workspace)/[role]/layout.tsx`, `src/app/(workspace)/[role]/[[...path]]/page.tsx`, `src/app/layout.tsx`, `src/app/inscription/page.tsx` |
| Routes publiques créées | `src/app/deposer-cv/page.tsx`, `src/app/depot-confirme/page.tsx` |
| Composants | `src/components/app-shell.tsx`, `src/components/ui.tsx` |
| Composants créés | `src/components/business-workspace.tsx`, `src/components/public-frame.tsx` |
| Écrans créés | `src/features/business-dashboard.tsx`, `src/features/public-deposit.tsx` |
| Écrans adaptés | `src/features/public.tsx`, `src/features/search.tsx`, `src/features/talents.tsx`, `src/features/candidate.tsx`, `src/features/admin.tsx`, `src/features/settings.tsx`, `src/features/dashboard.tsx` |
| Modèle et services | `src/lib/types.ts`, `src/lib/seed.ts`, `src/services/profiles.ts`, `src/services/storage.ts`, `src/services/mock.ts`, `src/services/matching.ts` |
| Contexte de recherche créé | `src/services/search-context.ts` |
| Styles | `src/styles/responsive.css` |
| Vérifications | `tests/interactions.test.tsx`, `tests/matching.test.ts`, `tests/scenario-b.test.tsx` (créé), `scripts/check-routes.mjs` |
| Documentation | `README.md`, `docs/SCENARIO_B_INTERFACES.md`, `docs/RAPPORT_SCENARIO_B.md` |

Aucune dépendance ajoutée ni mise à jour. Le PDF de référence et les PNG de design n’ont pas été modifiés.

## 9. Tests exécutés et résultats

Exécution sous Windows le 24 octobre 2026. Les commandes Node qui créent des sous-processus ont d’abord rencontré `spawn EPERM` dans la sandbox ; elles ont ensuite été autorisées hors sandbox et exécutées. Il ne s’agit pas d’un échec des tests métier.

| Vérification | Résultat |
|---|---|
| `npm run typecheck` | Réussi |
| `npm run lint` | Réussi, aucun avertissement |
| `npm test` | **39 tests, 39 réussis, 0 échec** |
| `npm run format:check` | Réussi |
| `npm run build` | Réussi, compilation de production Next.js |
| `npm run test:routes` | **33 contrôles, 0 échec** : pages B, redirections A et routes invalides |
| `npm audit --json` | **0 vulnérabilité** à la date du contrôle ; aucune correction forcée |

Des attentes historiques devenues obsolètes ont été adaptées : sélection d’une offre en fiche, changement d’espace et taille fixe de 14 profils. Les fonctions conservées continuent d’être testées, même si leurs routes ont été retirées.

### Parcours obligatoires de la mission

| Test demandé | Vérification réalisée |
|---|---|
| 1 Navigation | 11 pages B, 16 redirections et 6 routes invalides par HTTP ; menu sans fonctions A par composants |
| 2 Recherche IA | Critères, classement, explications 60/20/10/10, résultat et fiche par tests métier/React |
| 3 Filtres | Combinaisons ville, compétence, expérience, disponibilité et provenance/statut ; état vide et remise à zéro |
| 4 Dépôt CV | Format/signature/taille, état de préparation, iframe, corrections, validation, IndexedDB et confirmation dans JSDOM |
| 5 Nouveau profil | Dépôt sans session → ajout distinct → base et recherche adaptée ; ancien candidat inchangé |
| 6 Collecte | Ajout, provenance, date, doublon, journal, reprise et normalisation par tests de service et composants |
| 7 Recherches sauvegardées | Enregistrement, lien de relance et rétablissement des filtres |
| 8 Persistance | Sauvegarde/restauration V1, migration additive idempotente, PDF dans IndexedDB simulé, synchronisation via événement storage |
| 9 Responsive | Règles existantes conservées et complétées ; **revue visuelle multi-largeurs non terminée** |

La nouvelle suite B comprend aussi validation de connexion, absence de mot de passe dans le stockage, garde de session, conservation des filtres dans le lien fiche/retour, absence de score sans contexte et mise à jour des compteurs du dashboard sans compter une sauvegarde comme une recherche exécutée.

Les tests de composants ne lancent pas un navigateur réel : les contrôles du PDF vérifient l’iframe et l’association au fichier, pas son rendu natif. La restauration du JSON en test ne constitue pas un rafraîchissement E2E réel.

## 10. Limites et vérifications non réalisées

Une tentative de revue dans Chrome a été effectuée avec Computer Use. L’outil s’est arrêté car il ne pouvait pas déterminer l’URL courante sous Windows avec assez de certitude pour appliquer sa politique. Aucun autre pilotage du navigateur n’a été utilisé après cet arrêt. La revue desktop/laptop/tablette/smartphone et l’E2E navigateur restent donc explicitement non validés.

Les références de design ont été inspectées, et leurs composants/couleurs ont été conservés ; aucune nouvelle capture du prototype final n’a pu être certifiée. Il faut revoir les pages à 1440, 1280, 768 et 390 px, le lecteur PDF, le glisser-déposer et les interactions natives.

Le jeu initial de 17 profils convient à cette maquette ciblée ; il ne couvre pas la volumétrie de centaines/milliers de profils du futur MVP. Le dictionnaire reste limité. La déduplication repose sur l’e-mail, sans fusion automatique ni recherche de similarité. Les dates historiques utilisent un repli faute de date d’ingestion distincte d’origine.

Les indicateurs de recherche comptent les activités présentes dans le journal local, limité à 80 entrées toutes catégories confondues ; ils ne sont pas un compteur analytique serveur permanent. Les compteurs de profils sont calculés directement sur la base courante.

La garde de session et le stockage navigateur ne protègent pas des données réelles. Les origines sont isolées et les onglets peuvent subir des écritures concurrentes. Un échec local peut laisser les modifications en mémoire uniquement avec avertissement. Les PDF préchargés n’existent pas : le lecteur affiche un message clair si aucun document n’a été déposé.

## 11. Suite du projet

Avant soutenance : revue visuelle aux quatre largeurs et parcours E2E navigateur incluant vrai PDF, dépôt public, confirmation, connexion, recherche du nouveau talent, collecte et actualisation. Contrôler aussi l’absence de débordement horizontal et les lecteurs PDF mobiles.

Lors de l’intégration réelle, hors mission : authentification du rôle métier côté Spring Security, API profils/recherches/provenances, stockage de documents, extraction PDF, source de collecte autorisée, NLP/embeddings/pgvector, déduplication plus complète, tests de charge et observabilité. Les simulations doivent être remplacées derrière des services dédiés sans modifier les composants métier inutilement.

## 12. Lancement et adresse de vérification

```powershell
cd C:\sirh-intelligent-scenario-b
npm ci
npm run dev
```

**Accueil : http://127.0.0.1:3000**. **Dépôt public : http://127.0.0.1:3000/deposer-cv**. **Connexion RH : http://127.0.0.1:3000/connexion**. Le serveur de développement a été démarré et les routes ont été vérifiées à cette adresse pendant la réalisation. Ouvrir la session RH de démonstration pour accéder à `/app`.

Pour la version optimisée : arrêter le serveur de développement, puis `npm run build` et `npm run start`. Conserver la même origine pour retrouver les données locales.
