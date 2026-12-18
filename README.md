# Partage P2P

[![Interopérabilité](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/Lillite/Partage-P2P-Android/tableaux/interop/badge.json)](https://lillite.github.io/Partage-P2P-Android/interop/)
[![Démarrage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/Lillite/Partage-P2P-Android/tableaux/performances/badge-demarrage.json)](https://lillite.github.io/Partage-P2P-Android/performances/)
[![Taille de l'APK](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/Lillite/Partage-P2P-Android/tableaux/performances/badge-taille.json)](https://lillite.github.io/Partage-P2P-Android/performances/)
[![Reproductible](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/Lillite/Partage-P2P-Android/tableaux/reproductible/badge.json)](https://lillite.github.io/Partage-P2P-Android/reproductible/)

Client Android de partage de fichiers multi-réseaux. Une seule recherche interroge tous les réseaux et catalogues actifs, et chaque téléchargement part sur le réseau qui convient.

> **Version 1.0.0-alpha1 — refonte complète.** Le projet est désormais un vrai projet Android Studio. Les moteurs tournent dans l'application elle-même au lieu de programmes externes, et aucun binaire tiers déjà compilé n'est copié dans le dépôt. L'ancienne version reste dans l'historique de la branche `main`.

## Ce qui fonctionne

| Réseau / source | Moteur | État |
|---|---|---|
| BitTorrent | libtorrent-rasterbar 2.x via libtorrent4j | Magnets, fichiers et liens `.torrent`, DHT, PEX, LSD, UPnP/NAT-PMP, uTP, chiffrement, reprise après redémarrage, mode séquentiel, relance automatique des torrents qui manquent de pairs |
| eD2k (serveurs) | jed2k, intégré au code source | Connexion au meilleur serveur avec bascule automatique, recherche serveur paginée, téléchargements, reprise |
| Kad | jed2k | Démarrage sur un `nodes.dat` fourni, état sauvegardé, rafraîchissement HTTPS, recherche par mot-clé, sources Kad |
| Internet Archive | API officielle | Recherche ; téléchargement par torrent avec les serveurs d'archive.org comme sources web |
| Torznab | Jackett, Prowlarr… | Tout indexeur Torznab, donc des centaines de sites configurés côté indexeur |

La recherche lance toutes les sources en parallèle. Les résultats identiques (même empreinte) sont regroupés puis classés par pertinence, puis par nombre de sources. Une source lente ou en panne ne bloque pas les autres.

### Trouver des pairs quand il y en a peu (BitTorrent)

- Annonce simultanée à tous les trackers et à tous les niveaux, plus la DHT, PEX et la découverte locale.
- Toutes les 5 minutes, un torrent public qui a moins de 15 pairs est relancé : nouvelle annonce DHT, LSD et trackers, et ajout de trackers publics fiables (liste communautaire mise à jour chaque jour en HTTPS). Les torrents privés ne reçoivent jamais de tracker supplémentaire.
- Les pièces commencées sont terminées en priorité et le mode « fin de partie » est strict, pour qu'un fichier rare devienne utilisable plus vite.
- Un profil adapté au lien : Wi-Fi, données mobiles, ou « connexion instable » (un téléchargement à la fois, peu de connexions).

### Sécurité

- Rien ne démarre seul : un lien ou un fichier `.torrent` ouvert depuis une autre application demande toujours une confirmation.
- Les noms de fichiers reçus sont assainis : impossible d'écrire hors du dossier de téléchargement.
- Trafic web en HTTPS uniquement, sauf vers un indexeur local (`localhost`). Les `.torrent` sont téléchargés avec une limite de taille et sans redirection vers un autre protocole.
- Le chiffrement BitTorrent est préféré par défaut et peut être rendu obligatoire. La validation des certificats des trackers HTTPS et les protections SSRF de libtorrent sont actives.
- Pas de sauvegarde cloud des données de l'application. Les clés API Torznab restent dans le stockage privé.
- Le téléchargement de `nodes.dat` en HTTP non chiffré, présent dans jed2k à l'origine, a été supprimé.

Sur BitTorrent et eD2k, l'adresse IP reste visible des autres pairs : c'est le fonctionnement de ces réseaux. Pour la masquer, il faut un VPN.

## Ce qui manque encore

- **eMule** : recherche globale sur tous les serveurs (UDP), partage de ses propres fichiers, obfuscation du protocole, AICH, liste de serveurs modifiable dans l'appli.
- **BitTorrent** : choix des fichiers dans un torrent, création de torrents, limites de débit dans l'interface, filtre IP.
- **Recherche** : extensions Python de qBittorrent (prévues via Chaquopy, un vrai Python sur Android).
- **Autres réseaux** de l'ancienne version (Direct Connect, Gnutella, Soulseek, IPFS, I2P, Hyphanet) : à réintégrer un par un comme modules.
- Dossier de téléchargement au choix et copie vers « Téléchargements ». Pour l'instant, les fichiers vont dans `Android/data/fr.lillite.partage/files/Download/`.
- Tests sur un vrai téléphone et sur les réseaux publics. Ici, les essais réseau se font entre deux moteurs sur la même machine.

## Organisation

```
core/            Modèle commun, analyse des liens, recherche unifiée (Kotlin pur)
search/          Sources web : Torznab, Internet Archive
net-bittorrent/  Moteur BitTorrent (libtorrent)
net-ed2k/        Moteur eD2k + Kad
third-party/     jed2k (Apache-2.0), intégré au code source et allégé
app/             Interface Compose, service de transfert, réglages
docs/            Relevé des serveurs eMule
```

## Compiler

Prérequis : JDK 17 ou plus récent, et le SDK Android (plateforme 37.2).

```sh
./gradlew test               # tests, dont un vrai transfert BitTorrent entre deux sessions locales
./gradlew :app:assembleDebug # APK dans app/build/outputs/apk/debug/
```

Un APK par architecture (arm64-v8a, armeabi-v7a, x86_64), plus un APK universel. Android 9 ou plus récent.

### Compilations reproductibles / Reproducible builds

Chaque APK publié peut être recompilé par n'importe qui, au bit près (signature mise à part) : `scripts/verifier-reproductible.sh <étiquette>` (Docker suffit). Détails : [docs/REPRODUCTIBLE.md](docs/REPRODUCTIBLE.md).
Every published APK can be rebuilt bit for bit by anyone (signature aside): `scripts/verifier-reproductible.sh <tag>` (Docker is enough).

## Tableaux publics / Public dashboards

Mis à jour automatiquement par la CI, avec tout leur historique ([docs/TABLEAUX.md](docs/TABLEAUX.md)) :
[interopérabilité](https://lillite.github.io/Partage-P2P-Android/interop/) (chaque nuit, échanges réels avec qBittorrent, Transmission, rTorrent, aria2, WebTorrent, BiglyBT, aMule, eMuleAI et i2psnark),
[performances](https://lillite.github.io/Partage-P2P-Android/performances/) (démarrage, fluidité, mémoire, débits, taille de l'APK, version par version),
[compilations reproductibles](https://lillite.github.io/Partage-P2P-Android/reproductible/).
Les données brutes sont aussi dans la branche [`tableaux`](https://github.com/Lillite/Partage-P2P-Android/tree/tableaux).

## Licences

Partage P2P est sous GPL v3 ou ultérieure (voir `LICENSE`). jed2k : Apache-2.0 (`third-party/jed2k/LICENSE.txt`). libtorrent : BSD. libtorrent4j : MIT.
