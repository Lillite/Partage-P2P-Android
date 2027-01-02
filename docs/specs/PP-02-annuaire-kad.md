# PP-02 : annuaire des utilisateurs sur Kad

*English version: [PP-02-annuaire-kad.en.md](PP-02-annuaire-kad.en.md).*

- **Statut** : en service (version 1).
- **Code** : `net-ed2k/…/ed2k/Directory.kt` (`entryOf`, `parse`, `reported`).
- **Tests** : `DirectoryTest`, `AmuleKadTest.directoryProfileThroughAmule` (fiche stockée par un
  vrai nœud aMule et relue), `SpecExamplesTest`.

## Motivation

Permettre aux utilisateurs de Partage P2P qui le souhaitent de se trouver, de s'écrire et de
parcourir les fichiers que chacun ouvre, **sans serveur** : la fiche est stockée par les nœuds
Kad ordinaires (eMule et aMule gardent les tags qu'ils ne connaissent pas).

## Publication

1. L'inscription est volontaire et coupée par défaut.
2. La fiche est publiée comme une entrée de **mot-clé Kad** (`KADEMLIA2_PUBLISH_KEY_REQ`) sous le
   mot-clé `partagep2pannuaire` (un seul mot, car Kad indexe des mots).
3. L'identifiant de l'entrée (à la place de l'empreinte d'un fichier) est l'**empreinte
   d'utilisateur eD2k** (16 octets) du membre.
4. Les nœuds Kad gardent une entrée de mot-clé 24 h : la fiche DOIT être republiée ; l'appli la
   republie toutes les 4 h, et après 30 min si aucun nœud ne l'a gardée. Un changement de
   réglage ou d'adresse la republie aussitôt.
5. Un membre qui quitte l'annuaire cesse de publier ; sa fiche disparaît en un jour au plus.
6. La publication n'est tentée qu'avec une table de routage Kad suffisamment remplie et une
   adresse publique connue.

## Tags de la fiche

Tags d'entrée Kad (forme Kad : type, longueur du nom `u16` LE, nom, valeur ; chaînes en UTF-8).

| Tag | Type | Contenu | Présence |
|---|---|---|---|
| `TAG_FILENAME` (`0x01`) | chaîne | pseudo, sans caractère de contrôle, 40 caractères au plus ; « Partage P2P » s'il est vide | toujours |
| `TAG_FILESIZE` (`0x02`) | entier | `1` (les nœuds exigent une taille ; une fiche n'est pas un fichier) | toujours |
| `PPdv` | entier | version de la fiche, `1` | toujours |
| `PPda` | chaîne | `a.b.c.d:port` : adresse IPv4 publique et port TCP eD2k | toujours |
| `PPdn` | entier | nombre de fichiers partagés | si le membre l'affiche (oui par défaut) |
| `PPdc` | chaîne | pays, deux lettres majuscules (ISO 3166-1 alpha-2) | si le membre l'affiche (non par défaut) |
| `PPdl` | entier | `1` : liste de fichiers consultable par tous les membres | si le membre l'ouvre |
| `PPdf` | entier | `1` : derrière un pare-feu (ID basse) | si c'est le cas |
| `PPdi` | entier | nombre d'entrées de l'index DHT partagé ([PP-04](PP-04-echange-index.md)) | si l'index est partagé |
| `PPdb` | chaîne | présentation, 200 caractères au plus | si renseignée |
| `PPdt` | chaîne | centres d'intérêt, mots séparés par des virgules (10 au plus) | si renseignés |
| `PPdr` | chaîne | salons rejoints, mots séparés par des virgules (10 au plus) | si le membre en a rejoint |
| `PPds` | chaîne | empreintes d'utilisateur (32 caractères hexadécimaux minuscules) signalées comme spammeurs, séparées par des virgules (16 au plus) | si le membre partage ses signalements (non par défaut) |
| `PPdk` | chaîne | clé publique ed25519 de la liste de torrents publics du membre, exactement 64 caractères hexadécimaux minuscules ([PP-09](PP-09-avis-et-listes.md)) | si le membre publie sa liste de torrents (non par défaut) ; retirée de la fiche à la publication suivante dès qu'il coupe ce réglage |
| `PPde` | entier | nombre de fichiers de la partie publique de l'index eMule que le membre donne, arrondi à l'ordre de grandeur ([PP-04](PP-04-echange-index.md), RS-143) | si le membre partage son index eMule (non par défaut) |

Un « mot » (intérêt, salon) est en minuscules, sans accent, fait de lettres, chiffres et tirets,
de 2 à 24 caractères.

## Lecture

Un lecteur cherche le mot-clé et DOIT :

1. ignorer toute entrée sans `PPdv` ≥ 1 (un fichier dont le nom contiendrait le mot) ;
2. ignorer une entrée dont `PPda` n'est pas une adresse IPv4 valide, non « any », avec un port
   de 1 à 65535 ;
3. borner chaque champ aux longueurs ci-dessus et retirer les caractères de contrôle (sauf les
   sauts de ligne de la présentation `PPdb`) ;
4. réparer les chaînes passées par aMule 2.3.3, qui lit les chaînes Kad en Latin-1 et les renvoie
   en UTF-8 (texte encodé deux fois) ;
5. dédoublonner par empreinte d'utilisateur ;
6. ignorer un `PPdk` qui n'est pas fait d'exactement 64 caractères hexadécimaux minuscules.

Un lecteur ignore tout tag qu'il ne connaît pas : une version plus ancienne de l'appli lit donc une
fiche qui porte `PPdk` sans erreur, sans le bouton « Voir ses torrents ».

Un utilisateur n'est filtré comme spammeur que s'il est signalé par **au moins trois membres
différents** (`reported`) ; un membre ne compte qu'une fois et ne peut pas se signaler lui-même.

## Exemple

Fiche du membre d'empreinte `00112233445566778899AABBCCDDEEFF`, pseudo « Alice », adresse
`192.0.2.10:4662`, 42 fichiers, autres champs non affichés. L'identifiant Kad est écrit comme
quatre `u32` LE (ordre des octets propre à Kad).

<!-- exemple: annuaire-fiche -->
```text
33 22 11 00 77 66 55 44 bb aa 99 88 ff ee dd cc 05 02 01 00 01 05 00 41 6c 69 63 65 09 01 00 02 01 03 04 00 50 50 64 76 01 00 00 00 02 04 00 50 50 64 61 0f 00 31 39 32 2e 30 2e 32 2e 31 30 3a 34 36 36 32 03 04 00 50 50 64 6e 2a 00 00 00
```

`05` : cinq tags ; `02 01 00 01 05 00 41 6c 69 63 65` : nom « Alice » ; `09 01 00 02 01` : taille 1
(entier sur un octet) ; puis `PPdv` = 1, `PPda` = « 192.0.2.10:4662 », `PPdn` = 42.

## Sécurité et vie privée

- Ce qui est publié est public : tout client Kad peut lire la fiche. Chaque champ facultatif est
  au choix du membre ; le défaut est discret (pseudo et nombre de fichiers).
- L'appli n'écrit jamais à un client eMule qui ne s'est pas inscrit : seules les entrées avec
  `PPdv` sont des membres.
- Une fiche peut mentir (adresse d'un tiers). Un client DEVRAIT vérifier la reconnaissance
  (PP-01) après le Hello avant d'envoyer un paquet d'extension ; l'implémentation le fait pour
  toutes les trames de PP-03 et PP-04. La demande de liste de fichiers est un paquet eD2k
  ordinaire, permis vers tout client comme dans eMule.
