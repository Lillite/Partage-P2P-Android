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
| Réseaux | WebTorrent (WebRTC, libdatachannel), I2P (SAM 3.3, DHT I2P compatible i2psnark, trackers UDP sur I2P), DHT Vuze/BiglyBT (voir plus bas) | BEP-10, BEP-11, P-4, P-5, LD-40 |
| Liens | magnet `xt` v1 et v2, `dn`, `tr`, `ws`, `x.pe`, `so` ; `xs` et `as` prévus | BEP-16 |
| Écartés | BEP 8, 18, 22, 25, 30 (brouillons abandonnés ou remplacés) | BEP-19 |

L'état précis de chaque ligne (fait, partiel, à afficher, à faire) est dans ORIGINES.md, sections
« BEP », « P » et « BU ».

## DHT Vuze/BiglyBT

Seconde DHT, séparée de celle de libtorrent : celle d'Azureus, de Vuze puis de BiglyBT (LD-40, BU-169).
Ses utilisateurs y annoncent leurs torrents ; elle donne donc des pairs que la DHT principale ne connaît pas
toujours. Réimplémentée en Kotlin pur (`net-bittorrent/…/bittorrent/vuze/`) depuis le code source de
BiglyBT 4.2.0.0 (GPL), sans bibliothèque prête ni code copié.

| Élément | Ce que fait l'appli |
|---|---|
| Transport | UDP, son propre port tiré une fois (`vuze-dht-port.txt`), IPv6 sur le port suivant, déclarés au registre des ports ; réseaux 0 (IPv4) et 3 (IPv6) ; amorçage par `dht.biglybt.com` et `dht6.biglybt.com` (port 6881) |
| Paquets | requêtes ping, find node, find value, store (actions 1024 à 1030) et erreurs (1032), versions 51 à 55 ; notre nœud répond aux quatre comme un nœud complet |
| Identité | identifiant de nœud = SHA-1 de l'adresse repliée, calculé comme BiglyBT (identique à ses valeurs, `VuzeIdsTest`) ; adresse publique apprise par l'erreur « adresse fausse » |
| Sécurité | jeton anti-usurpation de find node exigé pour tout store ; stockage borné (2 Mio, 32 valeurs par clé, 64 par expéditeur), valeurs périmées oubliées ; réponse jamais plus grande qu'un paquet de 1 400 octets ; adresses locales jamais contactées ; notre adresse publique changée seulement sur l'avis de deux nœuds, 5 min au moins après la précédente ; aucune requête DNS pour une adresse écrite par un autre |
| Torrents | clé = SHA-1 de l'empreinte v1 ; valeur au format du DHTTrackerPlugin de BiglyBT (`port TCP[;C][;port UDP]`, drapeaux téléchargement ou partage) ; clés diversifiées des torrents très populaires suivies |
| Rythme (celui de BiglyBT) | 8 recherches et 5 écritures au plus à la fois ; torrent en téléchargement recherché de 2 à 60 min, en partage toutes les 60 min ; notre valeur republiée toutes les 8 h ou au passage en partage ; 30 pairs au plus donnés à libtorrent par recherche |
| Jamais | un torrent privé (LD-42), un torrent I2P, un torrent dont la DHT est coupée ; à côté d'un proxy, du mode anonyme ou de la coupure VPN ; hors de l'interface choisie pour BitTorrent |
| Réglages | `vuzeDht` et `vuzeDhtIpv6` (activés), voir [REGLAGES.md](REGLAGES.md) |
| Tests | `VuzeIdsTest`, `VuzeCodecTest`, `VuzeLocalTest`, `VuzeServiceTest`, `VuzeHardeningTest`, `VuzeSettingsTest`, `VuzeTorrentsTest`, et `VuzeBiglyBtInteropTest` contre un vrai nœud BiglyBT compilé depuis ses sources (`net-bittorrent/interop/biglybt-dht.sh`), dans les deux sens |

Ce que BiglyBT fait d'autre avec cette DHT (inventaire de ses sources, version 4.2.0.0) :

| Fonction de BiglyBT | Code BiglyBT | Dans l'appli |
|---|---|---|
| Pairs des torrents (tracker DHT) et nombre de sources et de téléchargeurs | `plugin/tracker/dht/DHTTrackerPlugin` | fait (LD-40) ; le nombre lu sur la DHT Vuze est gardé par torrent pour l'onglet Trackers |
| Pairs d'un lien magnet avant ses métadonnées | `plugin/magnet/MagnetPlugin` | fait : un magnet en cours de métadonnées est recherché comme un torrent |
| Chat de chaque torrent et messages entre utilisateurs | `plugin/net/buddy/BuddyPluginNetwork` | prévu, lot 5 (BU-150), sur cette même DHT |
| Découvertes d'essaims (contenus liés) et recherche répartie | `core/content/RelatedContentManager`, `RelatedContentSearcher` | à inventorier en détail avec le chat (même couche de transfert) |
| Abonnements (popularité, découverte) | `core/subs/impl/SubscriptionManagerImpl` | à inventorier avec les flux (onglet Flux) |
| Test de NAT et traversée par des nœuds de la DHT | `core/nat/NATTraverser`, `NetworkAdminDistributedNATTester`, `NetStatusProtocolTester` | non repris : l'appli a sa propre traversée (fil connexion) |
| AutoSpeed par les temps de réponse de la DHT | `core/speedmanager/impl/v2/SpeedManagerAlgorithmProviderDHTPing` | non repris pour l'instant |
| Instances sur le réseau local, appairage à distance, semis léger | `core/instancemanager`, `core/pairing`, `core/lws` | non repris (propres à BiglyBT) |

Les étiquettes et les notes de BiglyBT sont locales (elles n'utilisent pas la DHT) ; ses notes et commentaires
partagés viennent d'une extension à part (« Ratings & Comments ») qui passe par la base répartie de la DHT,
inventoriée avec le chat.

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
