# Famille IP de docs/ORIGINES.md

Cahier « Améliorations I2P : trouver plus de fichiers », IP-1 à IP-9 (écrit le 30 déc. 2026, code lancé le 31 déc. 2026 après la stabilisation).

| ID | Fonction | Source citée | eMule | BitTorrent | Outils | Protocoles | Code | Mélange | Licence | Statut |
|---|---|---|---|---|---|---|---|---|---|---|
| IP-1 |Catalogue I2P : liste complète des torrents des trackers I2P ouverts (scrape complet, une fois par jour, par le proxy HTTP du routeur), fichiers lus dans leurs essaims I2P, source de recherche « Catalogue I2P » | i2psnark (trackers ouverts), opentracker (scrape complet) | — | libtorrent | — | HTTP scrape, BEP 9 | net-bittorrent (I2pCatalogue, I2pCatalogueSource, TorrentEngine), app (Engines) | — | Réimplémentation | En cours, PR 428 (I2pCatalogueTest) |
| IP-2 |Index de torrents I2P (Postman) : page d'accueil et recherche mesurées au banc avant d'en faire une source | Postman (index I2P) | — | — | — | HTTP | net-bittorrent (MesuresReseauxTest) | — | Réimplémentation | En cours, PR 428 (banc « reseaux ») |
| IP-3 |Empreintes entendues sur la DHT I2P (demandées ou annoncées par d'autres nœuds) ajoutées au catalogue | i2psnark (DHT I2P) | — | — | — | DHT I2P (KRPC) | net-bittorrent (I2pDht, I2pDhtService, I2pCatalogue) | — | Réimplémentation | En cours, PR 428 (I2pDhtTest, I2pCatalogueTest) |
| IP-4 |Premiers nœuds de la DHT I2P donnés par les lectures du catalogue, dont les liens portent le tracker de secours d'i2psnark | i2psnark (DEFAULT_BACKUP_TRACKER) | — | libtorrent | — | DHT I2P | net-bittorrent (I2pCatalogue) | — | Réimplémentation | En cours, PR 428 (I2pCatalogueTest, banc « reseaux ») |
| IP-5 |Échange de pairs I2P (ut_pex sur I2P) | libtorrent (create_i2p_pex_plugin) | — | libtorrent | — | ut_pex | libtorrent (greffon par défaut) | — | Code repris | Fait avant l'inventaire |
| IP-6 |Nombre de tunnels I2P mesuré au banc (longueur inchangée, choix du mainteneur) | i2psnark (3 tunnels par défaut) | — | libtorrent | — | I2CP | net-bittorrent (MesuresReseauxTest), mesures-sources.yml (tunnels_i2p) | — | Réimplémentation | En cours, PR 428 (banc « reseaux ») |
| IP-7 |Trackers publics I2P ajoutés aux torrents publics quand I2P marche | i2psnark | — | libtorrent | — | — | net-bittorrent (PublicTrackers, i2pMixed) | — | Réimplémentation | Fait avant l'inventaire |
| IP-8 |Trackers I2P testés chaque jour par le robot (i2pd en conteneur) | Nouveau (conçu pour Partage P2P) | — | — | i2pd | — | catalogue-trackers.yml | — | Réimplémentation | Fait avant l'inventaire |
| IP-9 |Serveurs de réamorçage : liste d'i2pd comparée chaque semaine à celle du client I2P officiel, chaque serveur essayé, ticket si un serveur absent d'i2pd répond | Client I2P officiel (Reseeder.java), i2pd (Config.cpp) | — | — | i2pd | su3 | veille-i2p-reamorcage.yml, i2p_reamorcage.py | — | Réimplémentation | En cours, PR 428 (auto-test du robot) |
