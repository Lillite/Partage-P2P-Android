# Famille VT de docs/ORIGINES.md

Cahier « Vitesse de téléchargement au maximum », bancs de mesure VT-M1 à VT-M5 (accepté le 31 déc. 2026).

| ID | Fonction | Source citée | eMule | BitTorrent | Outils | Protocoles | Code | Mélange | Licence | Statut |
|---|---|---|---|---|---|---|---|---|---|---|
| VT-M1 |Banc de vitesse BitTorrent dans le dépôt : débit tenu, montée en vitesse, latence, pairs muets, sources mêlées | Nouveau (conçu pour Partage P2P) | — | libtorrent | — | BEP 3, BEP 10, BEP 23 | net-bittorrent (bancs/essaim.c, tests) | — | Réimplémentation | Fait, PR 433 (BancVitesseTest) |
| VT-M2 | Banc de vitesse eMule dans le dépôt : source lointaine, sources sans limite, petits tampons, sources égales ou mêlées, blocs reçus en double | Nouveau (conçu pour Partage P2P) | — | — | — | eD2k | net-ed2k (tests) | — | Réimplémentation | Fait, PR 439 (BancVitesseEmuleTest) |
| VT-M3 |Cas difficiles du banc : paquets perdus, uTP, chiffrement, sources sur téléphone, blocs compressés d'eMule | Nouveau (conçu pour Partage P2P) | — | libtorrent | — | uTP, MSE | net-bittorrent (bancs/essaim.c, tests) | — | Réimplémentation | Fait, PR 433 et NNN (BancVitesseTest, BancVitesseEmuleTest) |
| VT-M4 |Une baisse de vitesse est refusée par le robot : références et marges dans config/vitesse.txt | Nouveau (conçu pour Partage P2P) | — | — | — | — | core (SpeedFloors), performances.yml | — | Réimplémentation | Fait, PR 433 (SpeedFloorsTest, BancVitesseTest) |
| VT-M5 | Comparaison avec qBittorrent et aMule sur les mêmes bancs, tableau des écarts chaque lundi (eMule sous Windows reste à mesurer) | Nouveau (conçu pour Partage P2P) | — | libtorrent | — | BEP 3, eD2k | net-bittorrent et net-ed2k (tests), ecarts-vitesse.py | — | Réimplémentation | Partiel, PR 439 (ComparaisonQbittorrentTest, ComparaisonAmuleTest) |
