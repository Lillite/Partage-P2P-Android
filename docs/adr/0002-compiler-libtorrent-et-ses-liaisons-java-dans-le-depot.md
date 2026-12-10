# ADR 0002 : Compiler libtorrent et ses liaisons Java dans le dépôt

*English version: [0002-compiler-libtorrent-et-ses-liaisons-java-dans-le-depot.en.md](0002-compiler-libtorrent-et-ses-liaisons-java-dans-le-depot.en.md).*

- Date : 8-9 déc. 2026
- Statut : acceptée

## Contexte

Les paquets libtorrent4j publiés sur Maven Central sont restés sur un instantané de libtorrent antérieur à la 2.1.0 : pas de lecture disque `pread` multi-fils, pas des correctifs de sécurité des versions 2.1.1 à 2.1.3, et aucune possibilité de corriger le moteur.

## Décision

Compiler libtorrent 2.1.3 (avec Boost, OpenSSL et libdatachannel) pour les quatre cibles (`native/build-native.sh`), régénérer les liaisons Java de libtorrent4j par SWIG dans `third-party/libtorrent4j`, et appliquer nos correctifs (`native/patches/libtorrent`). Versions et empreintes épinglées dans `native/versions.properties`.

## Conséquences

- Moteur à jour et corrigible : sept correctifs maison (voir [CORRECTIFS.md](../CORRECTIFS.md)).
- Compilation native longue, mise en cache par la CI (`moteur-natif.yml`) ; un robot hebdomadaire signale les nouvelles versions (`veille-natif.yml`).
- Les liaisons SWIG doivent être régénérées à chaque montée ; un job de la CI vérifie qu'elles correspondent.

## Options écartées

- Paquets libtorrent4j de Maven Central : moteur ancien, non corrigible.
- Autre moteur (anacrolix/torrent en Go, rqbit en Rust) : moins complets que libtorrent (v2, hybrides, WebTorrent, I2P, smart ban), voir « Moteurs BitTorrent étudiés » dans [ORIGINES.md](../ORIGINES.md).

## Références

`native/README.md`, `native/versions.properties`, `.github/workflows/moteur-natif.yml`.
