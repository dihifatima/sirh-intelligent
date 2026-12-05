# SIRH Intelligent — Talent Search · Scénario B

## Mode API intégré

Depuis la racine du dépôt, définir les secrets dans `.env`, puis lancer
`docker compose up -d --build postgres ai-service backend frontend` et ouvrir
`http://localhost:3000/connexion`. La connexion Conseiller utilise les
identifiants `CONSEILLER_USERNAME` et `CONSEILLER_PASSWORD` de `.env`.

En mode API, l'import CV crée un job Spring, puis la fiche affiche les sections
originales du CV et leurs pages. La recherche appelle
`/api/candidates/search/verified` : seuls les profils dont toutes les exigences
obligatoires sont établies apparaissent parmi les résultats. Les profils
écartés restent consultables avec leurs raisons. La similarité cosinus affichée
n'est pas un pourcentage de correspondance. Les exigences de ville, compétence
et durée doivent figurer dans la question de recherche.

Les indications ci-dessous décrivent le mode de démonstration historique.

Prototype universitaire frontend en français, recentré exclusivement sur la **Proposition B** du cahier des charges v0.3 du 18 octobre 2026. Il adapte le prototype existant et conserve son thème SaaS clair, sa sidebar marine, ses composants Lucide/Recharts, son store et son matching explicable.

Un seul espace métier **Espace Conseiller** et un **dépôt public de CV sans compte**. L’import Conseiller extrait réellement le texte des PDF et structure localement le parcours. L’authentification, la collecte web, l’IA et la persistance serveur restent simulées ; le dépôt public conserve son fonctionnement historique. Utiliser uniquement des données fictives.

## Installation et lancement

**Dernière refonte du parcours (1er novembre 2026)** : le CV de démonstration retrouvé localement produit désormais ses **10 événements réels, au lieu de 16**, avec un chemin ondulé horizontal sur des rangées alternées et un panneau de détails. Voir le [rapport chronologique final](docs/RAPPORT_PARCOURS_CHRONOLOGIQUE_FINAL.md) pour la liste des fichiers, les 83 tests, la validation Chrome, les captures et les limites. Cette version remplace la frise verticale décrite dans le rapport précédent.

Mise à jour du **1er novembre 2026** : extraction par blocs, périodes à année partagée (« Juin – août 2026 »), preuves spatiales, chronologie compacte avec nœuds interactifs et détails repliables. Le [rapport d’amélioration extraction et timeline](docs/RAPPORT_AMELIORATION_EXTRACTION_TIMELINE.md) contient la comparaison PDF.js/PyMuPDF/Docling, les fichiers modifiés, les mesures et les instructions Chrome. Sur huit PDF fictifs annotés, 24 événements sur 24 sont correctement structurés ; ce résultat ne garantit pas la précision sur un CV réel quelconque.

Correction du 31 octobre : reconstruction des colonnes décalées, titres de sections stylisés, compétences filtrées et statut incomplet explicite. Depuis une fiche candidat, **Réanalyser le CV** puis **Mettre à jour ce profil** conserve le même identifiant. Le nouveau [rapport de correction du parcours](docs/RAPPORT_CORRECTION_PARCOURS_CV.md) détaille le diagnostic, les tests et les limites. Le PDF fictif `tests/fixtures/cv-nora-deux-colonnes.pdf` doit produire neuf étapes sans saisie préalable.

Node.js **22.13.0 minimum** et npm. Aucune clé API ni configuration `.env` nécessaire.

Le module Conseiller `/app/importer-cv` lit désormais réellement le PDF avec PDF.js côté serveur, structure son texte et génère le parcours courbé sans formulaire préalable. Les corrections sont facultatives. Les PDF numérisés sans texte affichent « OCR nécessaire » ; aucun service externe n’est utilisé. Le dépôt public historique reste inchangé. Voir le [rapport d’extraction réelle](docs/RAPPORT_EXTRACTION_REELLE_CV.md) pour les limites et les PDF fictifs fournis.

```powershell
cd C:\sirh-intelligent-scenario-b
npm ci
npm run dev
```

Ouvrir **http://127.0.0.1:3000/connexion** puis « Ouvrir la session Conseiller de démonstration », ou saisir une adresse e-mail valide et un mot de passe fictif de huit caractères minimum. Le mot de passe n’est jamais conservé ni vérifié par un serveur.

Les accès `/app` sans session RH reviennent à `/connexion` côté navigateur. Cette garde sert uniquement au parcours de démo et n’est pas un contrôle de sécurité réel.

```powershell
npm run build
npm run start
```

Arrêter le serveur précédent avant de réutiliser le port. Autre port : `npm run dev -- --port 3001`. Utiliser la même origine pendant la démonstration : `localhost`, `127.0.0.1` et différents ports ont des stockages séparés.

## Pages

| Route                  | Fonction                                                                                         |
| ---------------------- | ------------------------------------------------------------------------------------------------ |
| `/`                    | Présentation et deux entrées : RH, dépôt public                                                  |
| `/connexion`           | Session RH simulée et validation des champs                                                      |
| `/deposer-cv`          | PDF, aperçu, correction et validation sans compte                                                |
| `/depot-confirme?id=…` | Récapitulatif et référence locale du dépôt                                                       |
| `/app`                 | Dashboard alimenté par le store commun                                                           |
| `/app/importer-cv`     | Lecture réelle du PDF, parcours généré automatiquement, correction facultative et enregistrement |
| `/app/recherche`       | Requête naturelle, critères, filtres, résultats classés                                          |
| `/app/talents`         | Base commune, filtres texte/compétence/ville/expérience/source/statut                            |
| `/app/talents/[id]`    | Parcours, formation, contact fictif, provenance et matching contextuel                           |
| `/app/recherches`      | Recherches sauvegardées, historique, relance et suppression                                      |
| `/app/collectes`       | Sources de démonstration, simulation et journal des traitements                                  |
| `/app/parametres`      | Session, préférences simples, règles et déconnexion                                              |

Les anciennes routes candidat, conseiller, administrateur et recruteur redirigent explicitement vers le parcours pertinent. Les offres, candidatures, rapprochements et rôles n’ont plus d’écran fonctionnel accessible. `/inscription` redirige vers le dépôt public. Aucune boucle de redirection.

## Démonstration conseillée

1. Ouvrir `/deposer-cv` sans session, sélectionner un PDF fictif de **5 Mo maximum**. Le format, l’extension et la signature `%PDF-` sont contrôlés ; ce contrôle ne certifie pas la structure complète du PDF. L’aperçu utilise le lecteur natif du navigateur.
2. Vérifier la mention de simulation, renseigner nom et e-mail fictifs, corriger les compétences, l’expérience, la formation et la ville. Cocher la vérification puis valider.
3. Examiner la confirmation et sa référence locale. Aucun compte candidat ni candidature ne sont créés.
4. Ouvrir la session RH et la base de talents : le nouveau profil a la provenance **CV candidat**. Le dashboard actualise ses compteurs.
5. Rechercher « Je cherche un développeur React et TypeScript avec 3 ans d’expérience à Marrakech. ». Affiner les filtres et ouvrir une fiche. Requête et filtres sont conservés au retour.
6. Examiner les correspondances, écarts et points évalués/neutres. Enregistrer la recherche, la relancer puis éventuellement la supprimer.
7. Dans « Sources et collectes », lancer une simulation : un profil est ajouté, un traitement brut et une erreur sont journalisés. Relancer la même source signale le doublon sans réimporter le profil. Le journal permet aussi de normaliser un brut et de réessayer une erreur.
8. Actualiser : profils, recherches, sources et PDF restent disponibles sur la même origine.

## Données et migration

- **17 profils fictifs initiaux**, couvrant Frontend, Backend, Full Stack, DevOps, Data Engineering, Data Science, cybersécurité et mobile, plusieurs villes et niveaux d’expérience.
- Les 14 profils historiques et leurs identifiants sont conservés. Trois profils complémentaires sont ajoutés de façon additive, y compris lors de la lecture d’un ancien stockage V1, sans remplacer un identifiant ou e-mail existant.
- `localStorage`, clé inchangée `sirh-talent-search-v1` : état métier commun. Les anciens champs offres/candidatures/utilisateurs restent conservés pour compatibilité, sans parcours public associé.
- IndexedDB, base inchangée `sirh-cv-demo` : PDF associé à l’identifiant stable du profil. Les documents déjà présents ne sont pas effacés.
- Chaque nouvelle visite au dépôt public prépare un profil indépendant. Une nouvelle adresse est nécessaire pour un nouveau dépôt ; un e-mail déjà présent est signalé et aucun profil existant n’est écrasé. Une nouvelle validation du même brouillon met à jour son identifiant.
- Les champs optionnels `ingestedAt` et `processingStatus` complètent la traçabilité. Pour les anciens profils, la date historique `updatedAt` et le statut normalisé servent de repli. Les anciens champs `source` restent compatibles : `CV déposé` est affiché « CV candidat », `Collecte démo` est affiché « Collecte web simulée ». « Profil direct » est conservé comme provenance historique explicite.
- Une ancienne session candidat/conseiller/administrateur est fermée lors de la restauration. Ses données sont conservées ; il suffit d’ouvrir la session RH.
- JSON incompatible : sauvegarde sous `sirh-talent-search-v1-recovery` (suffixée si nécessaire), alerte et jeu temporaire. Si la sauvegarde échoue, la valeur originale n’est pas écrasée. Stockage indisponible : état en mémoire et avertissement.
- Synchronisation des onglets par `storage`. Aucune gestion serveur des écritures concurrentes.

Aucune remise à zéro n’est nécessaire pour passer au scénario B. Pour repartir volontairement de zéro, sauvegarder d’abord la valeur JSON avec les outils de développement et télécharger les PDF utiles depuis les fiches. Effacer ensuite uniquement la clé `sirh-talent-search-v1` et la base IndexedDB `sirh-cv-demo` de cette origine puis recharger. Cette suppression manuelle est irréversible. Les sauvegardes JSON n’incluent pas les PDF ; une restauration manuelle consiste à remettre le JSON dans la même clé, puis à recharger. Conserver séparément les documents.

## Matching de démonstration

Règles **`demo-rules-1.0`**, formule existante conservée :

| Critère       | Poids et calcul                                    |
| ------------- | -------------------------------------------------- |
| Compétences   | 60 × proportion de compétences demandées présentes |
| Expérience    | 20 × min(années du profil / minimum demandé, 1)    |
| Ville         | 10 si correspondance normalisée                    |
| Disponibilité | 10 si correspondance au critère demandé            |

Chaque facteur est arrondi avant addition. Un critère absent reçoit son maximum et reste marqué **neutre** ; sans compétences, un métier reconnu peut alimenter le facteur de 60 points. Les filtres avancés sont stricts ; les critères de la phrase influencent le score. La liste avec compétences conserve les profils ayant au moins une compétence demandée, triés par score, expérience puis nom.

Le vocabulaire de détection a été complété pour les trois spécialités ajoutées ; **aucun poids ni calcul de points n’a été changé**. Aucune compréhension sémantique générale, aucun embedding ni recherche vectorielle. Un score de 100 avec critères neutres n’équivaut pas à 100 points évalués. La fiche ouverte sans recherche active n’affiche pas de score. Ces scores simulés aident à explorer les profils et ne constituent jamais une décision de recrutement.

## Architecture et intégration future

```text
src/app/                         Routes publiques et routeur de l’espace RH
src/components/                  Shell, garde de session, store, UI et cadre public
src/features/business-dashboard.tsx  Dashboard B
src/features/public-deposit.tsx  Dépôt et confirmation publics
src/features/search.tsx          Recherche et sauvegardes
src/features/talents.tsx         Base et fiches
src/features/candidate.tsx       Formulaire et workflow PDF réutilisés
src/features/admin.tsx           Sources et journal réutilisés
src/services/                   Matching, profils, contexte, stockage et simulations
src/lib/                        Types et données initiales
src/styles/                     Design validé et règles responsive
```

Les modules historiques du scénario A sont inaccessibles depuis le routeur et restent dans les sources pour préserver les dépendances et les données. Les contrats dans `src/services/contracts.ts` et [API_INTEGRATION.md](docs/API_INTEGRATION.md) préparent les futures intégrations ; aucune intégration Spring Boot, PostgreSQL/pgvector, parsing, collecte ou service IA n’est réalisée ici.

## Vérifications

Validation du 1er novembre 2026 : **78 tests réussis**, typecheck, lint, format et build réussis, 34 routes sans échec et 4 PDF contrôlés par l’API HTTP. Chrome réel a vérifié l’import, le rechargement, la réanalyse sans doublon, le clavier et les largeurs 1440/768/390 px. Captures et résultats : [rapport courant](docs/RAPPORT_AMELIORATION_EXTRACTION_TIMELINE.md). L’évaluation Python et le test Playwright utilisent des installations isolées, sans nouvelle dépendance du produit.

```powershell
npm run typecheck
npm run lint
npm test
npm run format:check
npm run build
npm audit
# Avec le serveur lancé :
npm run test:routes
```

Autre port : `$env:TEST_BASE_URL = 'http://127.0.0.1:3001'` avant `npm run test:routes`.

Le 24 octobre 2026 : 39 tests passent, 33 routes contrôlées sans échec, typecheck/lint/format/build réussis et audit npm à zéro vulnérabilité. Les tests historiques vérifient aussi les modules conservés, sans réexposer leurs écrans. Les nouveaux tests B couvrent dépôt sans session, PDF lié, nouveau profil recherchable, confirmation, persistance, doublons, filtres, migration et session RH.

Les tests React utilisent JSDOM et IndexedDB simulé : ils ne certifient pas à eux seuls l’affichage natif du PDF ou le responsive. La tentative historique via Computer Use avait été interrompue ; elle est maintenant complétée par le test Playwright dans Chrome du module CV et les captures 1440/768/390 px. Cette validation ciblée ne constitue pas une revue visuelle exhaustive de toutes les pages.

Voir [l’inventaire des interfaces](docs/SCENARIO_B_INTERFACES.md) et [le rapport de réalisation](docs/RAPPORT_SCENARIO_B.md).
