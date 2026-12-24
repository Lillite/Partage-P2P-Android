# PP-10 : réseau Tribler (IPv8, Content Discovery)

*English version: [PP-10-tribler.en.md](PP-10-tribler.en.md).*

- **Statut** : en service, réglable dans Réglages › BitTorrent › Découverte de pairs (LH-1 à LH-12, lot 7a).
- **Code** : `net-tribler/…/tribler/` (`Wire`, `Ipv8Key`, `Packets`, `Discovery`, `Ipv8Node`, `Community`,
  `Lz4Frame`, `TorrentMetadata`, `ContentDiscovery`, `TriblerStore`, `TriblerNode`) ; appli : `tribler/TriblerHost.kt`.
- **Tests** : `TriblerWireTest` (vecteurs produits par py-ipv8 3.2.1 et Tribler, `interop/vecteurs.py`),
  `TriblerRobustTest`, `TriblerGateTest`, `TriblerInteropTest` (contre la vraie communauté Content Discovery de
  Tribler, `interop/tribler-pair.py`), cibles Jazzer `TriblerFuzzTest`, test émulateur `TriblerEcranTest`.

Ce document n'invente pas de protocole : il décrit IPv8 et la communauté Content Discovery de Tribler tels que
Partage P2P les parle, lus dans py-ipv8 3.2.1 (`ipv8/messaging`, `ipv8/community.py`) et dans Tribler
(`src/tribler/core/content_discovery`, `src/tribler/core/database/serialization.py`, commit 2e24bdf6 du
15 déc. 2026). Les tunnels anonymes (communauté 81ded073…) viendront avec le lot 7b.

## Motivation

Tribler cherche des torrents sans aucun site : chaque utilisateur garde les torrents qu'il a vus et répond aux
recherches des autres. Parler ce réseau ajoute une source de recherche qui ne dépend d'aucun serveur.

## Transport

- UDP, un port tiré une fois et gardé (`tribler-port.txt`), ou celui du réglage « Port UDP de Tribler ».
- Amorçage : les six adresses fixes des serveurs d'amorçage de py-ipv8 (`ipv8/configuration.py`, reprises
  telles quelles dans `Community.kt` `Bootstrap`) et ses noms DNS (`dispersy1.tribler.org` à
  `dispersy4.tribler.org`, `dispersy1.st.tudelft.nl` à `dispersy3.st.tudelft.nl`, port 6421), résolus au plus
  une fois par heure.
- Tous les entiers sont **big-endian**. Un paquet fait au plus 1 500 octets (au-delà : ignoré).
- Rien ne sort tant que la coupure générale (VPN) bloque : la porte du nœud refuse chaque envoi, et le nœud est
  arrêté dans les 15 s.

## Trame

| Octets | Champ |
|---|---|
| 2 | version `00 02` |
| 20 | identifiant de la communauté |
| 1 | numéro du message |
| … | corps |

Message signé (tous sauf `puncture-request`) : après le numéro, `u16` longueur + clé publique, puis le corps,
puis 64 octets de signature Ed25519 sur tout ce qui précède. La clé publique DOIT être la forme LibNaCL :
`LibNaCLPK:` + X25519 (32 octets) + Ed25519 (32 octets), 74 octets ; toute autre forme est refusée.
L'identifiant d'un pair (`mid`) est le SHA-1 de ces 74 octets. Notre clé privée, `LibNaCLSK:` + secret X25519 +
graine Ed25519, est scellée par le coffre Android (`tribler-cle.bin`) et sauvegardée scellée.

## Découverte (toutes les communautés)

Les messages de découverte commencent par le temps global (`u64`). Nous parlons les deux formats :

| N° | Message | Corps après le temps global |
|---|---|---|
| 246 | introduction-request | destination, LAN, WAN (IPv4 : 4 + 2 octets chacune), octet de drapeaux, `u16` identifiant |
| 245 | introduction-response | destination, LAN, WAN, LAN présenté, WAN présenté, drapeaux, `u16` identifiant |
| 234 / 233 | mêmes, « new style » | adresses typées (`01` IPv4, `03` IPv6, `02` nom), `u16` identifiant avant les drapeaux |
| 250 / 232 | puncture-request (non signé) | LAN et WAN du marcheur, `u16` identifiant |
| 249 / 231 | puncture | LAN et WAN, `u16` identifiant |

Drapeaux de la requête (bit de poids fort en premier) : type de connexion (2 bits), `supports_new_style`,
4 bits libres, `advice`. Un pair n'est gardé qu'après une réponse signée ; 30 pairs au plus (réglage « Pairs
Tribler »), marche toutes les 0,5 s, amorçage tant qu'il y a moins de 5 pairs ou toutes les 60 s.

## Content Discovery (communauté `9aca62f878969c437da9844cba29a134917e1648`)

| N° | Message | Corps |
|---|---|---|
| 201 | RemoteSelect | `u32` numéro, `u16` longueur + requête JSON |
| 202 | SelectResponse | `u32` numéro, trame LZ4 des entrées, puis santé facultative |
| 3 | HealthRequest | `u8` type (`1` populaires, `2` au hasard) |
| 4 | Health | `u8` type, `u8` nombre, par torrent : 20 octets d'empreinte, `u32` sources, `u32` clients, `u64` date, `u16` longueur + tracker |
| 101 / 102 | Version | question vide ; réponse : `u32` longueur + « Partage P2P <version> », `u32` longueur + « android » |

Requête envoyée, comme Tribler : `{"first": 1, "last": 50, "sort_by": null, "sort_desc": true,
"hide_xxx": false, "category": null, "txt_filter": "\"mot1\" \"mot2\""}` (chaque mot entre guillemets, mots au
sens `\w+` de Python), vers 20 pairs au hasard ; réponses attendues 15 s, 10 paquets au plus par pair.

Entrée de torrent (type 300) : `u16` type, `u16` drapeaux, 64 octets de clé (Ed25519 de l'éditeur, ou zéros),
`u64` id, `u64` origine, `u64` horodatage, 20 octets d'empreinte, `u64` taille, `u32` date du torrent,
`u32` longueur + titre, `u32` longueur + mots-clés, `u32` longueur + tracker, puis 64 octets de signature.
Une entrée signée DOIT avoir une signature juste ; une entrée « libre » a une clé et une signature nulles.
Les entrées supprimées (type 500) sont sautées. Santé jointe : `u32` longueur + `sources,clients,date;` par entrée.

Trame LZ4 : format « frame » de LZ4 1.6, blocs liés ou non, compressés ou stockés, sommes facultatives ;
une trame qui se déplierait au-delà de 4 Mio est refusée. Nous écrivons des blocs stockés (valides pour tout
lecteur LZ4), au plus 1 300 octets par réponse ; la réponse vide est `04224d184040c000000000`.

## Réponses aux autres

- DOIVENT venir du seul carnet des torrents appris sur Tribler (20 000 par défaut, réglage « Torrents Tribler
  gardés ») : jamais nos téléchargements, jamais un torrent privé (aucun n'y entre, rien n'y vient d'ailleurs).
- 100 résultats au plus, une recherche texte à la fois ; requête aux anciens paramètres (`subscribed`,
  `attribute_ranges`, `complete_channel`) : réponse vide, comme Tribler.
- Réglage « Répondre aux recherches Tribler » (oui par défaut) : coupé, nous ne répondons plus, nous cherchons
  toujours.

## Vie privée

Une recherche Tribler est lue en clair par les 20 pairs qui la reçoivent, avec notre adresse IP (comme toute
recherche sans site). La page Connexion avancée le dit. Avec un proxy ou le mode anonyme de BitTorrent, le nœud
s'arrête de lui-même (son UDP passerait à côté). Les tunnels du lot 7b feront passer la recherche par un circuit.
