# Famille BD de docs/ORIGINES.md

Tableau de bord des réseaux, lignes codées (accepté le 31 déc. 2026).

| ID | Fonction | Source citée | eMule | BitTorrent | Outils | Protocoles | Code | Mélange | Licence | Statut |
|---|---|---|---|---|---|---|---|---|---|---|
| BD-8 | Chaque réseau joignable ou non, avec la cause probable (CGNAT, double NAT, VPN, refus de la box, pare-feu, données mobiles, pare-feu IPv6), comment ouvrir les ports et ce que leur fermeture coûte (VT-R1) | Nouveau (conçu pour Partage P2P) | — | — | — | UPnP, NAT-PMP, PCP | core (NetworkReach), app (AdvancedNetwork, PortSignals) | — | Réimplémentation | Fait, PR 426 (NetworkReachTest) |
| BD-13 | Origine de chaque personne trouvée : par réseau, combien trouvées, combien jointes, combien par lui seul ; détail d'un torrent, d'un fichier eMule et diagnostic | Nouveau (conçu pour Partage P2P) | — | libtorrent | — | BEP 5, BEP 11, BEP 14, eD2k, Kad | net-bittorrent (PeerFinds), net-ed2k (SourceTally), app (DiagnosticOrigins) | — | Réimplémentation | Fait, PR 439 (PeerFindsTest, SourceSurvivalTest, DiagnosticPageTest) |
| BD-4 | Torrents connus par Tribler gardés sur le téléphone entre deux lancements (fichier compressé, même borne, les plus anciens partent d'abord), donc trouvés par la recherche dès le démarrage | Tribler (Content Discovery, base locale de métadonnées) | — | — | — | IPv8 | net-tribler (TriblerStore, TriblerNode), app (TriblerHost) | — | Réimplémentation | En cours, PR à venir (TriblerStoreFileTest) |
| BD-5 | Nombre de pairs Tribler réglable pour une mesure du banc « reseaux » (30, 60, 100), avant de choisir la valeur par défaut | Tribler (30 pairs par communauté) | — | — | — | IPv8 | net-bittorrent (MesuresReseauxTest), mesures-sources.yml (pairs_tribler) | — | Réimplémentation | En cours, PR à venir (banc à lancer après la version candidate) |
