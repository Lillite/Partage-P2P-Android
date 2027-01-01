# Famille AE de docs/ORIGINES.md

Cahier « Améliorer encore eMule », lignes codées (accepté le 31 déc. 2026).

| ID | Fonction | Source citée | eMule | BitTorrent | Outils | Protocoles | Code | Mélange | Licence | Statut |
|---|---|---|---|---|---|---|---|---|---|---|
| AE-1 | Rappel direct par UDP sans relais : annoncé dans Kad quand le port TCP est fermé et le port UDP prouvé ouvert, réponse aux demandes OP_DIRECTCALLBACKREQ, limitée par adresse et par minute | Source de type 6 d'eMule | eMule | — | — | Kad, eD2k | net-ed2k (DirectCallbacks, Ed2kEngine), jed2k (FirewallCheck) | — | Réimplémentation | Fait, PR 426 (RelaisKadTest) |
| AE-6 | Mesure : combien de sources eMule répondent encore après 1, 3, 7, 14 et 30 jours de silence, dans le diagnostic ; un minimum, annoncé comme tel | Nouveau (conçu pour Partage P2P) | — | — | — | eD2k | net-ed2k (SourceSurvival), app (DiagnosticOrigins) | — | Réimplémentation | Fait, PR 439 (SourceSurvivalTest, DebitEmuleTest) |
| AE-9 | Serveurs de secours : quand plus aucun serveur n'est à joindre, les serveurs de l'appli sont remis et les annuaires relus aussitôt (au plus toutes les 30 min, jamais en « favoris seulement ») ; option, éteinte par défaut, pour ajouter les serveurs annoncés par les autres clients, mis à l'écart jusqu'à vérification, IPv4 publiques seulement, 20 par heure au plus | Option « serveurs des clients » d'eMule | eMule | — | — | eD2k | net-ed2k (ClientServers, Ed2kServers, ServerList, Ed2kUploads), app (Engines, réglage addClientServers) | — | Réimplémentation | Fait, PR 499 (ServeursSecoursTest) |
