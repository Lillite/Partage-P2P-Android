# ADR 0001 : Une seule application multi-réseaux modulaire

*English version: [0001-une-seule-application-multi-reseaux-modulaire.en.md](0001-une-seule-application-multi-reseaux-modulaire.en.md).*

- Date : 8 déc. 2026
- Statut : acceptée

## Contexte

Le projet vise plusieurs réseaux pair-à-pair (eD2k et Kad, BitTorrent, I2P, puis d'autres). Une application par réseau multiplierait les services de fond, les notifications, les réglages de batterie et les recherches à lancer séparément.

## Décision

Une seule application, découpée en modules Gradle : un module par réseau (`net-ed2k`, `net-bittorrent`, `net-i2p`), un module de recherche (`search`), un socle commun (`core`) et l'application Android (`app`). La recherche, la file des transferts, les notifications et les réglages sont communs ; chaque réseau peut être coupé.

## Conséquences

- Un seul service de premier plan, une seule notification persistante, un seul verrou de veille.
- Recherche unifiée : un résultat porte le badge du réseau qui l'a donné.
- Ajouter un réseau = ajouter un module `net-*` et le brancher dans `app` (`Engines.kt`).
- L'APK contient tous les moteurs natifs (libtorrent, i2pd) même si un réseau est coupé.

## Options écartées

- Une application par réseau : services et réglages dupliqués, aucune recherche commune.
- Un moteur générique unique pour tous les réseaux : les protocoles sont trop différents (identité, crédits, files d'attente).

## Références

`settings.gradle.kts`, `app/src/main/kotlin/fr/lillite/partage/Engines.kt`, [ARCHITECTURE.md](../ARCHITECTURE.md).
