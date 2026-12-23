# PP-07 : DHT Vuze et BiglyBT

*English version: [PP-07-dht-vuze.en.md](PP-07-dht-vuze.en.md).*

- **Statut** : en service, réglable dans Réglages › BitTorrent › Connexion avancée (LD-40).
- **Code** : `net-bittorrent/…/bittorrent/vuze/` (`VuzeWire`, `VuzePackets`, `VuzeIds`, `VuzeNode`,
  `VuzeTable`, `VuzeLookup`, `VuzeStore`, `VuzeDht`, `VuzeService`).
- **Tests** : `VuzeCodecTest`, `VuzeIdsTest`, `VuzeLocalTest`, `VuzeServiceTest`, `VuzeHardeningTest`,
  `VuzeTorrentsTest`, `VuzeBiglyBtInteropTest` (contre un vrai nœud BiglyBT 4.2.0.0, `interop/biglybt-dht.sh`).

Ce document n'invente pas de protocole : il décrit le protocole de la DHT de Vuze et de BiglyBT tel que
Partage P2P le parle, lu dans les sources de BiglyBT (`core/src/com/biglybt/core/dht/transport/udp/impl`),
pour qu'un autre client puisse le relire. La DHT « mainline » (BEP 5) reste celle de libtorrent ; celle-ci
s'y ajoute et ne sert qu'à trouver plus de pairs pour les torrents publics.

## Motivation

Les utilisateurs de Vuze et de BiglyBT annoncent leurs torrents dans leur propre DHT, distincte de la DHT
mainline. Parler aussi cette DHT donne des pairs que les autres clients ne voient pas.

## Transport

- UDP, un port tiré une fois et gardé (`vuze-dht-port.txt`), différent du port I2P ; IPv6 sur le port + 1.
- Graines : `dht.biglybt.com:6881` (IPv4) et `dht6.biglybt.com:6881` (IPv6).
- Tous les entiers sont **big-endian**. Un paquet fait au plus 1 400 octets.
- Réseaux (`network`) : `0` = principal IPv4 (Vuze et BiglyBT), `3` = principal IPv6.
- Version parlée : `54` ; version minimale acceptée : `51`. La réponse prend le minimum des deux versions.

## Trame

| Sens | Contenu |
|---|---|
| Requête | `connection_id` (`i64`, bit de poids fort à 1), `action` (`i32`), `transaction_id` (`i32`), en-tête de requête |
| Réponse | `action` (`i32`), `transaction_id` (`i32`), `connection_id` (`i64`, celui de la requête), en-tête de réponse |

Le premier octet d'une requête a son bit de poids fort à 1 ; celui d'une réponse non (action 1025 et plus).

| Action | Requête | Réponse |
|---|---|---|
| PING | 1024 | 1025 |
| STORE | 1026 | 1027 |
| FIND_NODE | 1028 | 1029 |
| FIND_VALUE | 1030 | 1031 |
| ERROR | — | 1032 |

En-tête de requête : version (`u8`), vendeur (`u8`, `0xff` = aucun), réseau (`i32`), version de l'émetteur
(`u8`), adresse de l'émetteur, identifiant d'instance (`i32`), heure (`i64`, ms), drapeaux (`u8`),
drapeaux 2 (`u8`).

En-tête de réponse : version (`u8`), vendeur (`u8`), réseau (`i32`), instance du répondant (`i32`),
drapeaux (`u8`), drapeaux 2 (`u8`), temps de traitement (`i16`, ms).

## Types

- Longueur : `u8` si le maximum est sous 256, `u16` sous 65 536, sinon `i32`.
- Adresse : longueur (`u8`, 4 ou 16), octets, port (`u16`).
- Contact : type (`u8`, `1` = UDP), version (`u8`), adresse.
- Valeur : version (`i32`), création (`i64`, ms), données (longueur `u16`, 512 octets au plus), contact de
  l'auteur, drapeaux (`u8` : `1` télécharge, `2` partage), durée de vie en heures (`u8`), réplication
  (`u8`, `0xff` = défaut).

## Identifiants

- Clé = SHA-1 de la clé utilisateur ; pour un torrent, la clé utilisateur est l'infohash v1 (20 octets).
- Nœud IPv4 : `r = port % 5`, `r = ((o4 << 8) | r) % 50`, `r = ((o3 << 16) | r) % 2500`,
  `r |= o2 << 24`, `r |= o1 << 32` ; identifiant = SHA-1 du nombre `r` écrit en décimal.
- Nœud IPv6 : SHA-1 de « adresse:port%8 ».
- Un nœud dont l'identifiant ne correspond pas à son adresse vue est écarté.

SHA-1 est imposé par le protocole ; il n'y sert pas à la sécurité. Le jeton que Partage P2P donne à
ses propres réponses FIND_NODE est tiré d'un SHA-256.

## Annonce d'un torrent

- Valeur : texte ASCII « `portTCP[;C][;portUDP]` » (`C` = chiffrement exigé ; port UDP omis s'il est celui de la DHT).
- Écriture : FIND_NODE vers les 20 nœuds les plus proches, puis STORE avec le jeton (`random_id`) que chacun a donné.
- Lecture : FIND_VALUE ; chaque valeur devient un pair (adresse de l'auteur, port TCP).
- Clés très demandées (diversification) : clé dérivée `i` (0 à 9) = SHA-1(clé + octet `i`).

## Règles propres à Partage P2P

1. Un torrent privé n'est **jamais** annoncé ni cherché dans cette DHT (LD-42).
2. Coupée avec le réseau quand la coupure VPN s'applique ; coupée si BitTorrent l'est.
3. Stockage borné : 2 Mio, 32 valeurs par clé, 64 par expéditeur ; adresses locales refusées.
4. Un nœud qui dit que notre adresse a changé n'est cru qu'à deux nœuds d'accord et pas plus d'une fois
   par 5 minutes.

## Paramètres

K = 20, α = 5, 10 nœuds consultés, délai d'une requête 10 s, republication toutes les 8 h.
