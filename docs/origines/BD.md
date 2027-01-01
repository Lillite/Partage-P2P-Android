# Famille BD de docs/ORIGINES.md

Tableau de bord des réseaux, lignes codées (accepté le 31 déc. 2026).

| ID | Fonction | Source citée | eMule | BitTorrent | Outils | Protocoles | Code | Mélange | Licence | Statut |
|---|---|---|---|---|---|---|---|---|---|---|
| BD-8 | Chaque réseau joignable ou non, avec la cause probable (CGNAT, double NAT, VPN, refus de la box, pare-feu, données mobiles, pare-feu IPv6), comment ouvrir les ports et ce que leur fermeture coûte (VT-R1) | Nouveau (conçu pour Partage P2P) | — | — | — | UPnP, NAT-PMP, PCP | core (NetworkReach), app (AdvancedNetwork, PortSignals) | — | Réimplémentation | Fait, PR 426 (NetworkReachTest) |
| BD-13 | Origine de chaque personne trouvée : par réseau, combien trouvées, combien jointes, combien par lui seul ; détail d'un torrent, d'un fichier eMule et diagnostic | Nouveau (conçu pour Partage P2P) | — | libtorrent | — | BEP 5, BEP 11, BEP 14, eD2k, Kad | net-bittorrent (PeerFinds), net-ed2k (SourceTally), app (DiagnosticOrigins) | — | Réimplémentation | Fait, PR 439 (PeerFindsTest, SourceSurvivalTest, DiagnosticPageTest) |
| BD-7 | Serveurs STUN de repli pour WebRTC : le serveur STUN réglé est contrôlé toutes les 30 min et à chaque changement de réseau ; tant qu'il ne répond pas, le premier serveur de repli qui répond le remplace, puis le réglé revient dès qu'il répond ; jamais derrière un proxy, I2P, le mode anonyme ni le réseau tenu (VPN perdu) ; serveurs contrôlés chaque lundi par la veille des réseaux | Nouveau (conçu pour Partage P2P) | — | libtorrent (webtorrent_stun_server) | — | STUN (RFC 5389), WebRTC | core (StunFallback, StunChoice), net-bittorrent (TorrentEngine.stunDue), robot veille-reseaux.yml | — | Réimplémentation | En cours (StunFallbackTest, test_veille_reseaux.py) |
