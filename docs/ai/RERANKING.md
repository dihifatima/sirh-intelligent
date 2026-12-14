# Reranking et décision

Les critères structurés utilisent les états calculés en SQL et les citations originales de leurs liens. Les critères qualitatifs utilisent la vérification documentaire existante, avec les extraits d’expérience ou de projet et leurs références. Un verdict `MET` requiert une preuve littérale localisée. La vérification conserve le contexte professionnel et le caractère déclaratif des langues.

| Verdict V2 | Statut de critère compatible |
| --- | --- |
| MET | satisfied |
| PARTIAL | not_established |
| MISSING | not_established |
| UNVERIFIED | uncertain |

Chaque exigence porte une explication, la valeur attendue, la valeur observée quand disponible et les citations avec page et bloc. Le score attribue 1 à `MET`, 0,5 à `PARTIAL` et 0 aux autres états. Les préférences ont un poids de 0,5 par défaut, réglable avec `AI_V2_PREFERENCE_WEIGHT`. Le score ne représente pas une probabilité.

`MATCH_FOUND` requiert tous les critères obligatoires `MET` et le seuil `AI_V2_MATCH_THRESHOLD`. Avec le seuil absent, un dossier dont les critères sont établis va en `NEEDS_REVIEW`. Une exigence obligatoire manquante exclut `matched`. Les autres états publics sont `partial_match`, `not_matched` et `needs_review`. Un recalcul du seuil se fait sur l’ajustement, suivi d’une mesure sur le jeu de test séparé.
