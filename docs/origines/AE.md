# Famille AE de docs/ORIGINES.md

Cahier « Améliorer encore eMule », lignes codées (accepté le 31 déc. 2026).

| ID | Fonction | Source citée | eMule | BitTorrent | Outils | Protocoles | Code | Mélange | Licence | Statut |
|---|---|---|---|---|---|---|---|---|---|---|
| AE-1 | Rappel direct par UDP sans relais : annoncé dans Kad quand le port TCP est fermé et le port UDP prouvé ouvert, réponse aux demandes OP_DIRECTCALLBACKREQ, limitée par adresse et par minute | Source de type 6 d'eMule | eMule | — | — | Kad, eD2k | net-ed2k (DirectCallbacks, Ed2kEngine), jed2k (FirewallCheck) | — | Réimplémentation | Fait, PR 0000 (RelaisKadTest) |
