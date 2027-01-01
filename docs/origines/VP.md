# Famille VP de docs/ORIGINES.md

Cahier « VPN et coupure générale », VP-1 à VP-8 (accepté d'avance le 30 déc. 2026).

| ID | Fonction | Source citée | eMule | BitTorrent | Outils | Protocoles | Code | Mélange | Licence | Statut |
|---|---|---|---|---|---|---|---|---|---|---|
| VP-1 |WebRTC, écoute et annonces BitTorrent suivent l'interface réglée ou le VPN en service | Nouveau (conçu pour Partage P2P) | — | libtorrent | — | WebTorrent | net-bittorrent + libtorrent 2.1.3 (correctif 0019) | — | Réimplémentation | Fait, PR 405 (AdressesAnnonceesTest) |
| VP-2 |Les adresses IPv6 d'eMule suivent le VPN en service | Nouveau (conçu pour Partage P2P) | — | — | — | IPv6 | net-ed2k | — | Réimplémentation | Fait, PR 405 (AdressesEtCoupureTest) |
| VP-3 |Trackers : adresses annoncées selon l'interface en service | Nouveau (conçu pour Partage P2P) | — | libtorrent | — | BEP 7 | net-bittorrent | — | Réimplémentation | Fait, PR 405 (AdressesAnnonceesTest) |
| VP-4 |Coupure générale : arrêt immédiat de BitTorrent et d’eMule (liens entre clients et Kad compris), reprise conservée | Nouveau (conçu pour Partage P2P) | — | libtorrent | — | — | net-bittorrent, net-ed2k + app | — | Réimplémentation | Fait, PR 405 (AdressesAnnonceesTest, AdressesEtCoupureTest, PartageLinksTest) |
| VP-5 |Coupure générale : la même règle pour toutes les requêtes de l'appli | Nouveau (conçu pour Partage P2P) | — | — | — | HTTP, DNS, UDP | core (NetGuard), search, net-bittorrent, net-ed2k, app | — | Réimplémentation | Fait, PR 405 (NetGuardTest, CoupureRequetesTest, AdressesEtCoupureTest) |
| VP-6 |Coupure générale : les requêtes en cours s'arrêtent aussi | Nouveau (conçu pour Partage P2P) | — | — | — | HTTP | core (NetGuard), search | — | Réimplémentation | Fait, PR 405 (NetGuardTest, CoupureRequetesTest, CoupureAndroidTest) |
| VP-7 |VPN reconnu quand il transporte le trafic de l'appli, réglages réseau suivis à chaque passage | Nouveau (conçu pour Partage P2P) | — | — | — | — | app (Engines) | — | Réimplémentation | Fait, PR 405 (VpnRoutesTest ; relecture) |
| VP-8 |Aucun réseau démarré pendant la coupure générale | Nouveau (conçu pour Partage P2P) | — | — | — | — | app (Engines) | — | Réimplémentation | Fait, PR 405 (AdressesAnnonceesTest, AdressesEtCoupureTest) |
