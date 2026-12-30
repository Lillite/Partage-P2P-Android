# Famille PN de docs/ORIGINES.md

Cahier « Résistance aux pannes », défauts PN-1 à PN-17 (stabilisation, accepté le 30 déc. 2026).

| ID | Fonction | Source citée | eMule | BitTorrent | Outils | Protocoles | Code | Mélange | Licence | Statut |
|---|---|---|---|---|---|---|---|---|---|---|
| PN-1 |Changement de téléphone : le code dure tant que le nouveau téléphone reçoit, échanges du passage renforcés | Nouveau (conçu pour Partage P2P) | — | — | — | HTTP local chiffré | core (Handover) | — | Réimplémentation | Fait, PR 411 (PannesPassageTest) |
| PN-2 |Changement de téléphone : un fichier reçu ne remplace jamais un fichier du même nom, le téléchargement est rattaché au sien | Nouveau (conçu pour Partage P2P) | — | libtorrent | — | — | core (Arrivals), net-bittorrent (MovedTorrents), net-ed2k (MovedDownloads), app | — | Réimplémentation | Fait, PR 411 (PannesPassageTest, PannesBitTorrentTest, PannesEmuleTest, PassageTelephoneTest) |
| PN-5 |Changement de téléphone : fin annoncée une fois tout remis en place, réseaux de l’ancien téléphone relancés si le passage n’aboutit pas, téléchargements eMule en cours envoyés | Nouveau (conçu pour Partage P2P) | — | — | — | — | app (Handovers), net-ed2k, net-bittorrent | — | Réimplémentation | Fait, PR 411 (PassageTelephoneTest, PannesEmuleTest) |
| PN-12 |Changement de téléphone : place vérifiée avant de commencer, rien ne reste d’un passage interrompu | Nouveau (conçu pour Partage P2P) | — | — | — | — | core (Arrivals), app | — | Réimplémentation | Fait, PR 411 (PannesPassageTest) |
| PN-17 |Un torrent terminé dont les fichiers sont absents attend l’utilisateur au lieu de tout retélécharger | Nouveau (conçu pour Partage P2P) | — | libtorrent | — | — | net-bittorrent | — | Réimplémentation | Fait, PR 411 (PannesBitTorrentTest) |
