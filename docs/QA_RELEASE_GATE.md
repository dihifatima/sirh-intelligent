# Qualification et livraison SIRH V2

- La CI sur develop compile, teste, publie les images au SHA du commit, puis exécute un smoke
  santé/Flyway V11/authentification/lecture protégée avec une base neuve, des secrets synthétiques
  et un réseau Docker interne. Aucun import CV ni appel de fournisseur externe dans ce smoke.
- La promotion du tag latest exige un lancement manuel du workflow sur develop avec promote=true.
  Kubernetes exige en plus deploy=true et KUBE_CONFIG. Ce mécanisme ne remplace pas
  l'autorisation de déploiement, la sauvegarde de la base et la validation du plan de restauration.
- Installer SESSION_SECRET (au moins 32 octets UTF-8, indépendant de JWT_SECRET) dans
  l'environnement frontend. Compose n'utilise plus JWT_SECRET comme valeur de secours.
  Kubernetes utilise les mêmes clés de sirh-secrets qu'avant, mais n'en injecte que les
  nécessaires à chaque workload. Le domaine autorisé peut être fourni par NEXT_ALLOWED_HOSTS
  dans le ConfigMap sirh-frontend-config. Un accès distant nécessite un ingress/TLS qualifié.
- Les tests Spring avec PostgreSQL requièrent une URL explicite loopback vers une base
  dont le nom contient test ou qa, CANDIDATE_TEST_DATABASE_PASSWORD et, si nécessaire,
  CANDIDATE_TEST_DATABASE_USER. Ils ne doivent jamais pointer vers une base historique.
  Les simulations ne dépendent pas des fournisseurs réels.
- MigrationUpgradeTest crée puis supprime deux bases aléatoires, exclusivement sur le
  serveur QA explicite (rôle de test autorisé à créer des bases). Il couvre la création
  V1 à V11 et la montée V8 à V11, avec données synthétiques; V9 retire volontairement
  les tables legacy, conserve les analyses/passages et ne fabrique pas de faits normalisés.
  V11 ne remplit pas rétroactivement les raisons d'une collecte historique.
- Avant toute montée d'une base V8 réelle, sauvegarder et tester la restauration sur
  une copie autorisée. Inventorier les profils sans cv_fact_sets et prévoir une reprise
  de projection adaptée. Une simple restauration d'image ne récupère pas les tables
  supprimées par V9. Aucun changement des anciennes migrations.
- Les deux tests frontend anciennement dépendants de fichiers absents utilisent maintenant
  des données synthétiques versionnées/générées dans les tests. Les originaux historiques
  restent non vérifiés. Ne pas présenter l'équivalence synthétique comme un test sur les
  documents historiques ou un résultat d'extraction IA réelle.
