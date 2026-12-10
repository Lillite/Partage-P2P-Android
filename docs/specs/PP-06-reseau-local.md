# PP-06 : annonce sur le réseau local (LanCast)

*English version: [PP-06-reseau-local.en.md](PP-06-reseau-local.en.md).*

- **Statut** : en service (version 1), coupé par défaut.
- **Code** : `net-ed2k/…/ed2k/LanCast.kt`.
- **Tests** : `LanCastTest`, `SpecExamplesTest`.

## Motivation

Comme le partage en réseau local de certains mods eMule : deux téléphones ou ordinateurs
Partage P2P sur le même Wi-Fi s'échangent à la vitesse du réseau local. Chaque client entendu
devient une source de chaque téléchargement ; il répond à la demande de fichier eD2k ordinaire
(une source qui n'a pas le fichier est écartée comme toute source eD2k).

## Transport

- UDP multicast, groupe `239.255.77.84` (portée organisationnelle, [RFC 2365](https://www.rfc-editor.org/rfc/rfc2365)),
  port `4673`.
- Une annonce par minute ; un client non entendu depuis 3 minutes est oublié.

## Paquet

| Champ | Taille | Contenu |
|---|---|---|
| signature | 5 octets | `PPLAN` (ASCII) |
| version | `u8` | `1` |
| empreinte d'utilisateur | 16 octets | empreinte eD2k de l'émetteur |
| port | `u16` **BE** | port TCP eD2k |

Un lecteur DOIT ignorer un paquet de moins de 24 octets, de signature ou de version différente,
ou de port nul ; il DOIT ignorer ses propres annonces et tout émetteur dont l'adresse n'est pas
privée, de lien local ou de bouclage (jamais une adresse d'Internet).

## Exemple

Empreinte `00 01 … 0f`, port 4662 :

<!-- exemple: lan -->
```text
50 50 4c 41 4e 01 00 01 02 03 04 05 06 07 08 09 0a 0b 0c 0d 0e 0f 12 36
```

## Vie privée

L'annonce dit au réseau local que l'appareil utilise Partage P2P (pas ce qu'il partage) : c'est
pourquoi elle est coupée par défaut.
