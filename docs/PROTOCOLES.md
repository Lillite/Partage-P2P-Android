# Protocoles pris en charge

*English version: [PROTOCOLES.en.md](PROTOCOLES.en.md).*

Ce document dit quels protocoles l'appli parle, avec quel moteur, et où se trouve la preuve
(test, correctif). L'état de chaque fonction fait foi dans [ORIGINES.md](ORIGINES.md) (colonne
« Statut ») : ce document y renvoie par identifiant au lieu de le recopier. Les extensions propres
à Partage P2P sont spécifiées octet par octet dans [specs/](specs/README.md).

## eD2k (eDonkey 2000)

Moteur : jed2k modifié (`third-party/jed2k`, Apache-2.0) et `net-ed2k`.

| Partie | Ce qui est géré | Preuve |
|---|---|---|
| Client à client (TCP) | Hello et Hello étendu eMule, file d'attente et crédits, demandes de parties, compression zlib des parties, échange de sources (SX), identification sécurisée (RSA), fichiers de plus de 4 Gio, notes et commentaires (`OP_FILEDESC`), parcours des fichiers partagés, messages et captcha de chat | `AmuleInteropTest`, `AmuleSxTest`, `AmuleQueueTest`, `SecureIdentTest`, `CaptchaTest` |
| Serveurs (TCP et UDP) | connexion, ID haute et basse, rappel, recherche, sources, recherche globale UDP, description de serveur, `server.met` | `MultiServerTest`, `ServerUdpTest`, `ServerSourcesTest`, `ServerMetTest` |
| Obfuscation | chiffrement du protocole eMule (RC4 et échange de clés) avec serveurs et clients | `AmuleInteropTest` (variantes obfusquées) |
| AICH | arbre de hachage SHA-1 et réparation des parties corrompues | `AichTest`, `AmuleInteropTest` |
| ICS | Intelligent Chunk Selection : `OP_FILEINCSTATUS` (`0x8E`), `ET_INCOMPLETEPARTS` (`0x3D`) | P-8, `IcsTest` |
| NAT-T d'eMuleAI | rendez-vous par buddy Kad ou serveur, perçage UDP, uTP, compatible eMuleAI 1.6 | P-7, `EmuleAiInteropTest` (vrai eMuleAI sous Wine) |
| IPv6 entre clients | liaison IPv6 directe entre Partage P2P (eD2k ne connaît que IPv4) | [PP-05](specs/PP-05-traversee-nat-udp.md), `EmuleQtIpv6Test` |

## Kad (Kademlia 2 d'eMule)

| Partie | Ce qui est géré | Preuve |
|---|---|---|
| Routage | amorçage par `nodes.dat`, table de routage, pare-feu UDP et TCP, buddy | `AmuleKadTest`, `KadRulesTest` |
| Recherche | mots-clés, sources, notes ; publication de sources, de mots-clés et de notes | `AmuleKadTest` |
| Extensions | annuaire des utilisateurs (`partagep2pannuaire`), tags `PPv6`/`PPnt` des sources | [PP-02](specs/PP-02-annuaire-kad.md), [PP-01](specs/PP-01-reconnaissance.md) |

Pièges connus : aMule 2.3.3 renvoie les chaînes Kad encodées deux fois (Latin-1 puis UTF-8),
réparées à la lecture ; voir [ROBOTS.md](ROBOTS.md#pièges-connus) pour les pièges des tests aMule.

## Extensions Partage P2P

Voir le [registre](specs/README.md#registre) : reconnaissance (PP-01), annuaire Kad (PP-02),
messagerie `0xE8` (PP-03), échange d'index `0xE7` (PP-04), traversée de NAT UDP (PP-05), annonce
sur le réseau local (PP-06).

## BitTorrent

Moteur : libtorrent 2.1.3 compilé dans le dépôt avec sept correctifs ([CORRECTIFS.md](CORRECTIFS.md)),
liaisons Java libtorrent4j régénérées par SWIG.

| Groupe | BEP et extensions | État |
|---|---|---|
| Base | BEP 3, 5 (DHT), 6 (Fast), 9 et 10 (métadonnées, extensions), 11 (PEX), 12 (multi-trackers), 14 (LSD), 15 (trackers UDP), 19 (web seeds HTTP et FTP), 23, 27 (torrents privés), 29 (uTP), 32 (DHT IPv6), 40 (priorité canonique des pairs), 42 (sécurité DHT), 47 (attributs de fichiers), 52 (v2 et hybride), 53 (`so=`), 54 (`lt_donthave`) | moteur ; BEP 52 : BEP-8 ; FTP complet : P-2 |
| Trackers | BEP 7 (IPv6), 24 (IP externe), 31 (« retry in », correctif 0003), 41 (extensions UDP), 48 (scrape) | P-1, BEP-2, BEP-7, BEP-14 |
| DHT avancée | BEP 33 (scrape DHT), 43 (lecture seule), 44 et 46 (put/get, torrents mutables), 45 (multi-adresses), 51 (échantillons d'infohash) | BEP-3, BEP-5, BEP-6, BEP-14 ; BEP 51 sert l'index DHT local |
| Connexion | BEP 55 (holepunch, coupé pour les torrents privés par le correctif 0005), chiffrement MSE/PE, PCP, NAT-PMP, UPnP IGD, pare-feu IPv6 de la box | BEP-9, P-3, `PrivateTorrentTest`, `Ipv6FirewallTest` |
| Échange | BEP 28 (échange de trackers, correctif 0007), BEP 16 (super-seeding), smart ban | BEP-1, BEP-17, BEP-19 |
| Réseaux | WebTorrent (WebRTC, libdatachannel), I2P (SAM 3.3, DHT I2P compatible i2psnark, trackers UDP sur I2P) | BEP-10, BEP-11, P-4, P-5 |
| Liens | magnet `xt` v1 et v2, `dn`, `tr`, `ws`, `x.pe`, `so` ; `xs` et `as` prévus | BEP-16 |
| Écartés | BEP 8, 18, 22, 25, 30 (brouillons abandonnés ou remplacés) | BEP-19 |

L'état précis de chaque ligne (fait, partiel, à afficher, à faire) est dans ORIGINES.md, sections
« BEP », « P » et « BU ».

## Torrents privés

Un torrent est traité comme privé s'il porte le drapeau `private` (BEP 27) **ou** si l'un de ses
trackers est connu comme privé. DHT, PEX, LSD, holepunch et ajout de trackers sont alors coupés
(correctif 0005). Voir [SECURITE.md](SECURITE.md).

## I2P

Routeur i2pd 3.0.0.1 embarqué (`net-i2p`, processus `:i2p`), piloté par SAM 3.3. Correctif i2pd
0001 pour les trackers UDP sur I2P (Datagram 2 et 3). Tests : `I2pRouterTest` (vrai routeur),
`I2pDhtSamTest` (pont SAM simulé), `I2psnarkInteropTest` (code d'i2psnark).

## Autres protocoles

| Protocole | Usage | Référence |
|---|---|---|
| STUN (RFC 5389) | adresse UDP publique pour la traversée de NAT | [PP-05](specs/PP-05-traversee-nat-udp.md) |
| Torznab et Cardigann | recherche sur les sites et indexeurs (définitions de Prowlarr et Jackett) | ORIGINES.md, familles RE |
| RSS et Atom | flux, nouveautés de sites | ORIGINES.md, familles FX |
| IRC (avec TLS) | salon de discussion façon eMule, coupé par défaut | `IrcTest` |
| Multicast local | annonce LanCast, coupée par défaut | [PP-06](specs/PP-06-reseau-local.md) |
| SOCKS5 | proxy pour eD2k (sans repli direct) | `ProxyTest` |
