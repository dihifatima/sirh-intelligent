# Interfaces du scénario B

Version du 24 octobre 2026. Référence fonctionnelle : `sirh_intelligent_cadrage_v03.pdf`, v0.3 du 18 octobre 2026, notamment sections 5.2, 7 à 12 et 20. La décision de l’équipe demandée pour ce prototype est la Proposition B uniquement.

## Acteurs et navigation

Un seul rôle métier, **Utilisateur RH / Recruteur / Conseiller**, représenté dans le stockage par `recruteur`. Le candidat intervient uniquement par un formulaire public, sans compte. Collecteur, extracteur et moteur IA sont des composants techniques simulés, pas des rôles.

Sidebar : Tableau de bord → Recherche intelligente → Base de talents → Recherches sauvegardées → Sources et collectes. Paramètres dans la zone basse. Aucun accès aux offres, candidatures, rapprochements, utilisateurs ou gestion des rôles. Le menu du compte propose la session RH et la déconnexion.

## Inventaire des interfaces

| Écran | Route | Fonctionnalités |
|---|---|---|
| Accueil | `/` | Identité visuelle préservée, présentation de la base, compétences et matching, deux actions RH/dépôt public |
| Connexion RH | `/connexion` | E-mail, mot de passe fictif, erreurs, visibilité du mot de passe, entrée directe dans la démo, retour accueil |
| Dashboard RH | `/app` | Total de talents, collectés, CV reçus, recherches du journal, recherche naturelle, suggestions, meilleurs matchs, profils récents, activité du pipeline, répartition des compétences et sources |
| Recherche IA de démonstration | `/app/recherche` | Phrase libre, critères reconnus, suggestions, filtres ville/expérience/compétence/disponibilité, chargement, état vide, tri et sauvegarde |
| Résultats | Dans `/app/recherche` | Classement, identité, titre, ville, expérience, compétences, provenance, score simulé, correspondances et écarts par résultat, panneau de détail |
| Fiche candidat | `/app/talents/[id]` | Identité, contact fictif, formation, expériences, langues, compétences, disponibilité, PDF si présent, source/date/statut, explication du score pour une recherche active |
| Base de talents | `/app/talents` | Tous les profils normalisés, recherche texte, filtres compétence/expérience/ville/provenance/statut, cartes, état vide et remise à zéro |
| Dépôt public | `/deposer-cv` | Choix ou glisser-déposer PDF, validation 5 Mo, aperçu natif, exemple modifiable clairement signalé, vérification des informations, erreurs et confirmation |
| Confirmation | `/depot-confirme?id=…` | Réception locale, référence, résumé validé, document, date, traitement simulé, retour accueil ; état vide si dépôt absent |
| Sources et collectes | `/app/collectes` | Sources fictives, URL, date, activation/pause, simulation, journal filtrable, traitements bruts/normalisés/erreurs/doublons, détail et normalisation/reprise |
| Recherches sauvegardées | `/app/recherches` | Requête, date, filtres, nombre historique, relance sur la base actuelle, suppression locale et historique |
| Paramètres | `/app/parametres` | Identité de session, organisation, indicateur visuel d’activité, thème/langue, version des règles et limites, déconnexion simulée |

Les résultats restent dans la page de recherche, et les sources et leur journal sont regroupés sur une même page. Les 12 interfaces demandées correspondent ainsi à **11 routes de démonstration**.

## Parcours RH

1. Accueil → Connexion → session RH de démonstration.
2. Dashboard → saisie d’une requête → Recherche.
3. Vérification des critères reconnus et des points neutres, ajustement des filtres.
4. Sélection d’un résultat → panneau → fiche complète → retour aux résultats avec requête et filtres.
5. Sauvegarde → Recherches sauvegardées → relance avec filtres restaurés. Les profils sont recalculés à partir de l’état actuel ; le nombre enregistré est explicitement historique.
6. Consultation de la base et des provenances, puis simulation de collecte depuis « Sources et collectes ».
7. Paramètres ou menu de session → déconnexion → Connexion/Accueil.

Une entrée directe dans `/app` sans session RH passe par `/connexion`. La garde est entièrement locale et ne remplace pas une authentification backend.

## Parcours candidat externe

1. Accueil → Déposer mon CV, sans session.
2. Sélection PDF : extension `.pdf`, type PDF si renseigné, signature `%PDF-` et limite 5 Mo. Aperçu via URL Blob locale.
3. Mention explicite : exemples modifiables et absence d’extraction automatique du document. Nom et e-mail ne reprennent aucun candidat historique.
4. Saisie/correction du nom, titre, e-mail, ville, expérience, compétences, formation, langues et expérience principale. Vérification cochée avant validation.
5. PDF dans IndexedDB et profil normalisé dans le store commun. Origine affichée **CV candidat**. Référence stable dérivée de l’identifiant.
6. Confirmation, résumé et retour accueil. Aucune candidature ni promesse de réponse.

L’e-mail déjà présent sur un autre profil provoque un message de doublon et bloque l’ajout. Ce prototype public ne permet pas de modifier un profil arbitraire en connaissant simplement son e-mail. Une nouvelle validation du même brouillon conserve son identifiant. Chaque nouvelle visite prépare un dépôt indépendant.

## Parcours de collecte

Source de démonstration → attente simulée → un profil normalisé ajouté à la base + un brut et une erreur dans le journal. La seconde collecte reconnaît l’e-mail déjà présent et produit un doublon potentiel sans réimporter le profil. Le journal conserve la source, date, statut, détail et lien d’identité vers le profil associé.

« Réessayer » transforme une erreur simulée en brut. « Normaliser » ajoute le profil fictif correspondant et marque le traitement normalisé. Une nouvelle normalisation du même traitement est protégée contre la réinsertion. Aucune requête de scraping réel n’est effectuée.

## Matching et contexte

Formule existante `demo-rules-1.0` : compétences 60, expérience 20, ville 10, disponibilité 10. Chaque facteur absent apporte des points neutres, distincts des points évalués. La formule n’a pas changé ; seul le dictionnaire de requêtes a été étendu aux spécialités complémentaires.

Une fiche issue d’une recherche conserve la phrase et les filtres dans l’URL. La fiche directe de la base affiche « Aucune recherche active » et masque le score. Le résultat affiche des correspondances et écarts de compétences sans présenter le score comme une décision automatisée.

## Couverture BF-01 à BF-15

| Besoin | Couverture dans le prototype | Limite |
|---|---|---|
| BF-01 Collecte | Sources et simulation locale de collecte | Pas de crawler réel ni source web réellement lue |
| BF-02 Traçabilité | Source/URL, dates, statuts et journal, provenance en fiche | Dates historiques conservées pour les anciens profils |
| BF-03 Dépôt PDF | Public, sans compte, validations, aperçu et stockage local | Aperçu dépend du lecteur PDF du navigateur |
| BF-04 Extraction | Formulaire structuré, exemples corrigibles et validation | Extraction **simulée** ; aucune lecture du texte PDF |
| BF-05 Normalisation | Modèle `Candidate` commun, listes de compétences, champs structurés | Pas de normalisation NLP ou service métier |
| BF-06 Doublons | Détection simple par e-mail, blocage public, signalement collecte | Pas de similarité de profils ou revue de fusion |
| BF-07 Requête naturelle | Phrase libre, exemples, état de traitement | Vocabulaire limité |
| BF-08 Critères | Métier, compétences, années, villes connues, disponibilité | Détection par dictionnaire/règles déterministes |
| BF-09 Base de talents | 17 profils initiaux + dépôts + collectes ; filtres stricts | Pas de campagne de charge sur centaines/milliers de profils |
| BF-10 Sémantique | Parcours et alias de démonstration | Recherche vectorielle/embeddings **non implémentés** |
| BF-11 Classement | Score déterministe et tri pertinence/expérience/nom | Score simulé |
| BF-12 Explications | Correspondances/écarts dans chaque résultat, détail des facteurs, points neutres | Aide au tri uniquement |
| BF-13 Fiche et source | Détails, provenance lisible, date/statut, PDF associé | Contacts fictifs ; fichiers préchargés absents |
| BF-14 Sauvegarde | Enregistrement, relance et suppression locale | Stockage dans le navigateur |
| BF-15 Indicateurs | Compteurs dynamiques, répartition par source/spécialité, activité | Recherches = exécutions présentes au journal local limité à 80 activités |

## Redirections et hors périmètre

| Anciennes routes | Destination |
|---|---|
| `/inscription`, `/candidat/cv`, `/candidat/profil` | `/deposer-cv` |
| `/candidat` et autres sous-pages candidat | `/` |
| `/recruteur`, `/conseiller`, `/administrateur` | `/app` |
| Recherche, talents, recherches et paramètres des anciens espaces métier | Équivalent `/app/…`, paramètres de requête conservés |
| `/administrateur/sources`, `/administrateur/collectes` | `/app/collectes` |
| Anciennes offres, candidatures, rapprochements, utilisateurs, rôles et statistiques | `/app` |
| `/app/offres`, `/app/candidatures`, `/app/roles`, routes inconnues | État 404 |

BF-16 et les parcours de Proposition A sont exclus : espaces candidat/conseiller/administrateur distincts, comptes candidats, catalogue d’offres, candidatures, rapprochements, messagerie, administration de rôles. Les anciens modules et données restent conservés hors routage pour compatibilité. Paie, congés, LMS, recrutement complet et intégrations backend ne sont pas développés.

## Accessibilité et responsive

Conservation des labels de formulaire, focus visibles, lien d’évitement, navigation clavier des onglets, modales et menu mobile avec retour de focus. La sidebar devient un menu mobile ; la recherche, les formulaires et tableaux utilisent les règles responsive existantes, complétées pour le dépôt public et les nouveaux filtres.

Vérifiés automatiquement : composants et clavier dans JSDOM, règles de contraste des composants partagés, compilation et routes. **Non certifiés dans un vrai navigateur :** rendu aux différentes largeurs, contraste de chaque nouvelle combinaison, aperçu natif PDF, drag-and-drop natif et scénario E2E. La revue Computer Use a été interrompue par la vérification d’URL Chrome sous Windows. La grille de revue manuelle proposée est 1440 px, 1280 px, 768 px et 390 px.
