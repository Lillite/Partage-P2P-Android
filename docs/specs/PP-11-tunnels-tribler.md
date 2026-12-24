# PP-11 : tunnels anonymes de Tribler

*English version: [PP-11-tunnels-tribler.en.md](PP-11-tunnels-tribler.en.md).*

- **Statut** : en service, réglable dans Réglages › BitTorrent › Découverte de pairs (LH-13 à LH-18, lot 7b).
- **Code** : moteur `native/tunnels/` (façade JNI de ipv8-rust-tunnels, compilée par `native/build-tunnels.sh`,
  correctif `native/patches/ipv8-rust-tunnels/0001-pyo3-facultatif.patch`) ; `net-tribler/…/tribler/tunnels/`
  (`NativeTunnels`, `TunnelTransport`, `TunnelCommunity`, `RelayPolicy`, `Socks5Udp`, `TunnelSearch`) ;
  `net-bittorrent/…/AnonymousSessions.kt` ; appli : `tribler/TriblerHost.kt`, `tribler/AnonymousTunnelsLink.kt`.
- **Tests** : `TunnelWireTest`, `RelayPolicyTest`, `Socks5UdpTest`, `AnonymousSessionsTest` ; contre de vrais
  nœuds py-ipv8 (`interop/tunnels-pair.py`) : `TunnelInteropTest`, `AnonymousDownloadTest` (téléchargement
  BitTorrent réel par un circuit), `TunnelSearchTest` (recherche contre la vraie communauté de Tribler).

Ce document n'invente pas de protocole : les circuits, le chiffrement en couches, les services cachés et la DHT
anonyme sont ceux de Tribler, faits par son propre moteur Rust (ipv8-rust-tunnels, commit 58fb4f41 du
18 déc. 2026, GPL-3), compilé sans Python. Il décrit ce que Partage P2P y branche et ses règles.

## Motivation

Tribler cache l'adresse IP de qui télécharge : le trafic passe par 1 à 3 relais du réseau Tribler, chiffré
couche par couche ; seul le dernier (la sortie) parle à l'essaim, et ne sait pas pour qui. Partage P2P propose
la même chose, torrent par torrent, sans changer le téléchargement normal.

## Socket et communauté

- Une seule socket UDP pour IPv8 : celle du réseau Tribler (PP-10), reprise par le moteur (`openFd`, socket liée
  à l'interface choisie, celle du VPN s'il y en a un). Le moteur garde pour lui les paquets de la communauté des
  tunnels qu'il traite et remet à Kotlin **tout autre paquet IPv8** (préfixe `00 02`) : Content Discovery et la
  marche continuent de passer par la même socket.
- Communauté des tunnels de Tribler : identifiant `a3591a6bd89bbaca0974062a1287afcfbc6fd6bc` (TriblerTunnelCommunity).
  Kotlin fait la marche (introduction-request et -response) avec, après l'introduction, les drapeaux du nœud
  en un `u16` big-endian (ExtraIntroductionPayload de py-ipv8) : `1` relais, `2` sortie BitTorrent, `4` sortie
  IPv8, `8` test de débit, `16384` sortie de secours, `32768` sortie HTTP. Un champ absent vaut « aucun drapeau » ;
  un champ de 1 octet est refusé. Les pairs connus et leurs drapeaux sont passés au moteur toutes les 5 s.
- Choix des pairs comme Tribler (GoldenRatioStrategy) : à partir de 23 pairs, 9 sur 16 au plus sont des pairs
  ordinaires, le reste des sorties.

## Ce que nous annonçons (LH-16)

- Par défaut, **aucun drapeau** : nous ne relayons personne et ne sommes jamais une sortie. Sans le drapeau
  relais, le moteur ignore les demandes de circuit des autres.
- « Relayer pour les autres » : drapeaux `1 | 8`. « Nœud de sortie pour les autres » (réglage à part, avec le
  risque dit à l'écran : le trafic d'autrui sort de votre adresse) : `2 | 4 | 32768` en plus.
- Par défaut seulement en Wi-Fi (ou Ethernet) et en charge. Plafond (512 Kio/s par défaut) : débit moyen porté
  pour les autres sur 60 s ; au-delà, plus aucun drapeau pendant 5 min (`RelayPolicy`).
- Une sortie se lie à `0.0.0.0:0` (la valeur du moteur, `[::]:0`, échoue sans IPv6).

## Torrents anonymes (LH-14)

- Option « Anonyme » à l'ajout, de 1 à 3 relais (1 par défaut, comme Tribler) ; « Nouveaux torrents anonymes »
  (désactivé par défaut) la coche d'avance. **Jamais pour un torrent privé.**
- Une session libtorrent par nombre de relais, séparée de la session normale, derrière le serveur SOCKS5 du
  moteur pour ce nombre de relais (127.0.0.1) : proxy de type SOCKS5 pour les pairs, les trackers et les noms,
  `anonymous_mode`, **uTP seulement** (TCP coupé dans les deux sens), écoute sur `127.0.0.1:0`, ni LSD, ni UPnP,
  ni NAT-PMP, ni I2P mêlé, aucune adresse annoncée, aucune source web ; DHT par le proxy.
- Liste `anonymes.txt` (une ligne « empreinte relais ») : au redémarrage, chaque torrent revient dans sa session
  anonyme, jamais dans la session normale. Sans tunnels prêts, il attend (« En attente des tunnels anonymes »),
  il n'est ajouté nulle part ailleurs.
- Les fonctions annexes de la session normale (graines miroir, index, organisation) ne voient pas ces torrents.

## Partage anonyme et sources cachées (LH-15)

- Chaque torrent anonyme rejoint l'essaim caché de Tribler (`joinSwarm`, points d'introduction et de
  rendez-vous du moteur) : en téléchargement, et en partage une fois complet ; il le quitte en pause ou au retrait.
- Le moteur signale une source cachée par une adresse virtuelle tirée du numéro du circuit (`circuit_id_to_ip` du moteur, port 1024) : elle est
  ajoutée au torrent anonyme (`connect_peer`) et joignable seulement par le circuit de rendez-vous.

## Recherches par un circuit (LH-18)

- Réglage « Recherches Tribler par un circuit » (activé). Le nœud garde une association SOCKS5 UDP ouverte sur
  un serveur SOCKS5 du moteur (nombre de relais = celui d'un torrent anonyme), pour que ses circuits restent prêts.
- Chaque recherche crée un nœud IPv8 à part, avec une **clé tirée pour elle**, dont les paquets passent par une
  association SOCKS5 UDP (RFC 1928 section 7 : `00 00 00` puis type d'adresse `01` IPv4 ou `04` IPv6, adresse,
  port, données ; ni fragment ni nom accepté) ; sa socket est sur la boucle locale et n'écoute que le relais.
  Il marche vers les pairs Content Discovery déjà connus (20 au plus), puis leur envoie la recherche comme PP-10.
  Il ne répond jamais à personne. Les pairs voient l'adresse de la sortie et cette clé.
- Sans circuit prêt en 15 s, la recherche part en direct, comme sans tunnels (dit à l'écran). Une fois le
  circuit prêt, les mots ne partent jamais en direct, même si personne ne répond.

## État (LH-17)

Connexion avancée › Tribler : tunnels en marche ou raison de l'arrêt, circuits prêts, en construction et cachés,
circuits relayés et sorties pour les autres, pairs du moteur, notre débit par les tunnels, débit porté pour les autres et raison d'une pause du
relais (désactivé, pas de Wi-Fi, pas en charge, plafond), torrents en attente des tunnels. Badge « Anonyme »
dans la liste et ligne « Anonyme » (nombre de relais) dans le détail du torrent.

## Ce qui reste ouvert

- Le test de débit des circuits du moteur dépend de sa partie Python : non proposé pour l'instant.
- Le partage anonyme (LH-15) n'a pas encore de test d'interopérabilité automatique.
