# Famille VT de docs/ORIGINES.md

Cahier « Vitesse de téléchargement au maximum », bancs de mesure VT-M1 à VT-M4, et Wi-Fi et données mobiles ensemble VT-T15 (accepté le 31 déc. 2026).

| ID | Fonction | Source citée | eMule | BitTorrent | Outils | Protocoles | Code | Mélange | Licence | Statut |
|---|---|---|---|---|---|---|---|---|---|---|
| VT-M1 |Banc de vitesse BitTorrent dans le dépôt : débit tenu, montée en vitesse, latence, pairs muets, sources mêlées | Nouveau (conçu pour Partage P2P) | — | libtorrent | — | BEP 3, BEP 10, BEP 23 | net-bittorrent (bancs/essaim.c, tests) | — | Réimplémentation | Fait, PR 433 (BancVitesseTest) |
| VT-M3 |Cas difficiles du banc : paquets perdus, uTP, chiffrement, sources sur téléphone (blocs compressés d'eMule à venir) | Nouveau (conçu pour Partage P2P) | — | libtorrent | — | uTP, MSE | net-bittorrent (bancs/essaim.c, tests) | — | Réimplémentation | Partiel, PR 433 (BancVitesseTest) |
| VT-M4 |Une baisse de vitesse est refusée par le robot : références et marges dans config/vitesse.txt | Nouveau (conçu pour Partage P2P) | — | — | — | — | core (SpeedFloors), performances.yml | — | Réimplémentation | Fait, PR 433 (SpeedFloorsTest, BancVitesseTest) |
| VT-T15 |Wi-Fi et données mobiles ensemble : BitTorrent télécharge par les deux réseaux, avec limites de données par jour et par mois, coupure sous VPN et mesure du gain | Nouveau (conçu pour Partage P2P) | — | libtorrent (correctif 0025) | Android (requestNetwork, android_setsocknetwork) | BEP 3 | core (net/SecondPath*, MobileBudget, PathGain), net-bittorrent, app (networks/WifiAndMobile) | — | Réimplémentation | En cours : essai sur téléphone à faire (SecondPathTest, SecondPathPilotTest, SecondReseauTest, WifiAndMobileTextTest, WifiEtMobileEcranTest) |
