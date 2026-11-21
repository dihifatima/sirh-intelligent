# Préparation de l’intégration Spring Boot et service IA

Ce document décrit une cible d’intégration ; aucun des endpoints suivants n’est implémenté par ce prototype.

## Frontières actuelles

- `src/lib/types.ts` définit les objets frontend : candidat, expérience, offre, candidature, requête, résultat, source et collecte.
- `src/services/matching.ts` contient le parseur limité et les règles de score déterministes. `SearchCriteria` et `Match` forment les contrats de résultat.
- `src/services/mock.ts` simule les délais et la collecte, sans réseau. La fonction historique `simulateExtraction` clone uniquement le profil actuel pour le formulaire éditable : elle ne lit aucun PDF et ne remplace aucune information métier.
- `src/services/storage.ts` restaure et valide le stockage JSON local.
- `src/services/cv-storage.ts` valide la taille, le type et la signature PDF, puis conserve le fichier dans IndexedDB.
- `src/components/demo-provider.tsx` expose l’état et les mutations locales aux écrans.
- `src/services/profiles.ts` identifie le profil principal par ID et synchronise l’identité du compte explicitement lié. `src/services/statistics.ts` borne les périodes de calcul à la dernière lecture ou modification du store, sans inclure les dates futures.
- `src/services/contracts.ts` décrit une première interface `TalentGateway` pour lister, rechercher et modifier les profils et offres. Elle est préparatoire et ne constitue pas encore une couche API utilisée par tous les écrans.

## Endpoints métier envisagés

| Besoin | API Spring Boot proposée |
|---|---|
| Identité et rôles | `POST /api/auth/login`, `GET /api/me` |
| Talents | `GET /api/candidates`, `GET /api/candidates/{id}`, `PATCH /api/candidates/{id}` |
| Dépôt CV | `POST /api/candidates/{id}/cv` en multipart |
| Extraction et validation | `GET /api/extractions/{id}`, `POST /api/extractions/{id}/validate` |
| Recherche | `POST /api/searches/run` |
| Sauvegardes | `GET /api/searches`, `POST /api/searches`, `DELETE /api/searches/{id}` |
| Offres | `GET /api/jobs`, `POST /api/jobs`, `PATCH /api/jobs/{id}` |
| Candidatures | `GET /api/applications`, `POST /api/applications`, `PATCH /api/applications/{id}` |
| Rapprochements | `GET /api/introductions`, `POST /api/introductions`, `PATCH /api/introductions/{id}` |
| Utilisateurs et rôles | `GET /api/users`, `POST /api/users`, `PATCH /api/users/{id}` |
| Sources et collecte | `GET /api/sources`, `POST /api/sources`, `POST /api/sources/{id}/runs`, `GET /api/collection-records` |

## Réponse de recherche attendue

```json
{
  "criteria": {
    "skills": ["React", "TypeScript"],
    "minYears": 3,
    "city": "Marrakech",
    "availability": "",
    "profession": "frontend",
    "terms": []
  },
  "matches": [
    {
      "candidate": { "id": "talent-1", "...": "champs du contrat Candidate" },
      "score": 100,
      "matched": ["React", "TypeScript"],
      "missing": [],
      "breakdown": [
        { "label": "Compétences", "evaluated": true, "points": 60, "max": 60, "explanation": "2 compétences sur 2" },
        { "label": "Expérience", "evaluated": true, "points": 20, "max": 20, "explanation": "4 ans pour 3 ans demandés" },
        { "label": "Localisation", "evaluated": true, "points": 10, "max": 10, "explanation": "Marrakech" },
        { "label": "Disponibilité", "evaluated": false, "points": 10, "max": 10, "explanation": "Non précisée : critère neutre" }
      ]
    }
  ],
  "engineVersion": "demo-rules-1.0",
  "simulated": true
}
```

`evaluated` décrit l’applicabilité du facteur, sans modifier `score` ni la version `demo-rules-1.0`. Dans cet exemple, la présentation sépare 90/90 points évalués et 10 points neutres. La somme des facteurs reste le score historique. L’enveloppe `criteria/matches/engineVersion/simulated` ci-dessus est une proposition REST ; le service local renvoie des objets `Match`.

## Ajouts compatibles V2

- `User.candidateId?: string | null` : lien explicite au profil. Le compte historique `user-2` reçoit le lien `talent-1` lors de la lecture d’une sauvegarde V1 sans ce champ ; `null` signifie explicitement aucun lien. Une inscription candidat détache le compte précédent et rattache le nouveau compte au même profil principal. Cela reste un scénario partagé, sans isolation ni authentification serveur.
- `Introduction.history?: { status, date }[]` : changements de statut horodatés en ISO UTC, affichés en heure du Maroc. Pour un ancien rapprochement, seul son état connu est présenté ; les étapes antérieures ne sont pas inventées. L’édition d’une note conserve cet historique.
- Le schéma persistant reste `version: 1`, les ajouts étant optionnels. Les données JSON incompatibles sont sauvegardées avant remplacement ; si la sauvegarde est impossible, aucune écriture ne remplace la valeur d’origine. `asOf` est une horloge de lecture du store en mémoire, pas un champ métier persisté.
- `update` renvoie un booléen indiquant si l’écriture JSON a réussi. Le dépôt CV vérifie ce résultat après IndexedDB et explique une réussite partielle ; les deux stockages ne constituent pas une transaction atomique.

Un futur service d’extraction devra fournir une provenance par champ et distinguer suggestion machine, correction humaine et validation. Le prototype ne possède pas cette analyse : il affiche explicitement le profil prérempli et détecte les modifications du formulaire. Aucun résultat d’extraction n’est présenté comme réel.

## Étapes d’intégration

1. Faire valider les DTO et les règles de transition des statuts avec l’équipe backend. Convertir les libellés français actuels en codes d’énumération stables au niveau du transport.
2. Implémenter un adaptateur HTTP de `TalentGateway`, avec annulation, validation des réponses et gestion des erreurs. Ajouter les autres contrats métier avant de remplacer progressivement les mutations du store.
3. Introduire une identité serveur et un profil candidat par utilisateur. Vérifier chaque autorisation côté Spring Security. La sélection de rôle et le statut actif local actuels ne sécurisent rien.
4. Remplacer IndexedDB par le stockage serveur des CV. Contrôler réellement le contenu, les formats, les droits de lecture, la conservation et les erreurs d’extraction. Le contrôle `%PDF-` actuel n’est pas une analyse complète d’un PDF.
5. Faire orchestrer la recherche par Spring Boot vers le service IA. Conserver la version, les critères, les poids, la provenance et les explications des résultats.
6. Prévoir pagination, filtres côté serveur, unicité des candidatures et écritures concurrentes. Le prototype travaille sur une petite base entièrement en mémoire.
7. Relier la collecte à un service dédié et à des sources autorisées ; conserver les erreurs et les doublons pour revue humaine.
8. Ajouter les tests E2E navigateur, la CI, les images Docker et la revue croisée de l’équipe.

Les données fictives et l’adaptateur local doivent rester disponibles comme mode de démonstration explicite, distinct du futur environnement connecté.
