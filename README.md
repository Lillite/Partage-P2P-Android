# Partage P2P

*English version: [README.en.md](README.en.md).*

[![Compilation et tests](https://github.com/Lillite/Partage-P2P-Android/actions/workflows/build.yml/badge.svg?branch=main)](https://github.com/Lillite/Partage-P2P-Android/actions/workflows/build.yml)
[![Dernière version](https://img.shields.io/github/v/release/Lillite/Partage-P2P-Android?include_prereleases&label=version)](https://github.com/Lillite/Partage-P2P-Android/releases)
[![Licence GPL-3.0-or-later](https://img.shields.io/github/license/Lillite/Partage-P2P-Android?label=licence)](LICENSE)
[![OpenSSF Scorecard](https://api.scorecard.dev/projects/github.com/Lillite/Partage-P2P-Android/badge)](https://scorecard.dev/viewer/?uri=github.com/Lillite/Partage-P2P-Android)
[![Interopérabilité](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/Lillite/Partage-P2P-Android/tableaux/interop/badge.json)](https://lillite.github.io/Partage-P2P-Android/interop/)
[![Démarrage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/Lillite/Partage-P2P-Android/tableaux/performances/badge-demarrage.json)](https://lillite.github.io/Partage-P2P-Android/performances/)
[![Taille de l'APK](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/Lillite/Partage-P2P-Android/tableaux/performances/badge-taille.json)](https://lillite.github.io/Partage-P2P-Android/performances/)
[![Reproductible](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/Lillite/Partage-P2P-Android/tableaux/reproductible/badge.json)](https://lillite.github.io/Partage-P2P-Android/reproductible/)

Client Android de partage de fichiers multi-réseaux, libre (GPL-3.0-or-later). Une seule recherche
interroge tous les réseaux et catalogues actifs, et chaque téléchargement part sur le réseau qui
convient. Les moteurs tournent dans l'application elle-même : aucun binaire tiers déjà compilé
n'est copié dans le dépôt, et chaque APK publié se recompile au bit près.

**Site du projet** : [lillite.github.io/Partage-P2P-Android](https://lillite.github.io/Partage-P2P-Android/) ·
**Télécharger** : [dernière release](https://github.com/Lillite/Partage-P2P-Android/releases) (Android 9 ou plus récent) ·
**Démarrer** : [guide pas à pas](docs/DEMARRER.md) ·
**Documentation** : [index](docs/README.md) ·
**Questions** : [Discussions](https://github.com/Lillite/Partage-P2P-Android/discussions)

> **Projet en développement actif (pré-versions 1.0.0-alpha).** Les fonctions arrivent par lots,
> chacun testé en CI (tests JVM, émulateurs Android 9 et 17, interopérabilité réelle avec d'autres
> clients). La version 1.0.0 stable sera publiée une fois tous les chantiers terminés. L'ancienne
> version d'avant la refonte reste dans l'historique de la branche `main`.

## Réseaux et sources

| Réseau / source | Moteur | Ce qui est pris en charge (résumé) |
|---|---|---|
| BitTorrent | libtorrent-rasterbar 2.1 via libtorrent4j, avec correctifs maison ([CORRECTIFS.md](docs/CORRECTIFS.md)) | Magnets, `.torrent` v1, v2 et hybrides, DHT, PEX, LSD, UPnP / NAT-PMP, uTP, chiffrement, WebRTC (WebTorrent), web seeds, création de torrents, choix des fichiers, mode séquentiel, files, débits, planificateur, filtre IP, seedbox, DHT Vuze (BiglyBT), index DHT local |
| eD2k (serveurs) et Kad | jed2k, intégré au code source et très étendu | Recherche serveurs TCP et UDP, Kad, sources, file d'attente et crédits, échange de sources, AICH, obfuscation, partage de ses fichiers, fonctions des mods (anti-leecher, notes, messagerie, amis, annuaire des utilisateurs de Partage P2P…), NAT-T |
| I2P | i2pd compilé dans l'appli | Routeur intégré, BitTorrent sur I2P (DHT I2P, trackers I2P), recherche sur des sites I2P |
| Sites de recherche | moteur Cardigann (définitions publiques de Prowlarr et Jackett), Torznab, extensions Python de qBittorrent (extension séparée) | Sites publics, indexeurs, trackers privés en **recherche seulement** (aucun téléchargement automatique), Internet Archive, PeerTube |
| Œuvres | bases de médias (TVmaze, AniList, Kitsu, MusicBrainz, Open Library, Wikidata…) | Fiche d'œuvre, recherche sous tous les titres et toutes les langues |
| Flux | RSS et Torznab, nouveautés DHT, Kad et sites | Liste unifiée, alertes, règles de téléchargement automatique (coupées pour les flux privés) |

Chaque fonction, avec son origine (client, mod, protocole, bibliothèque) et la PR qui l'a livrée,
est dans [docs/ORIGINES.md](docs/ORIGINES.md) ; la carte par écran est dans
[docs/FONCTIONS.md](docs/FONCTIONS.md) ; les réglages et leurs valeurs par défaut dans
[docs/REGLAGES.md](docs/REGLAGES.md). Dans l'appli, Réglages › Origines, projets et licences
montre la même liste, consultable hors ligne.

## Pas encore là

- **Autres réseaux**, chacun comme un module de la même appli, une fois eMule et BitTorrent jugés
  complets : Direct Connect, Gnutella, Soulseek, IPFS, Hyphanet, puis IRC, Usenet et le
  téléchargement direct.
- **Version pour ordinateur** (Windows, macOS, Linux) : les moteurs ne dépendent pas d'Android pour
  cela.
- **Version 1.0.0 stable**, après une passe finale sur tout le code et tous les composants.

Les fonctions prévues ou en cours ont le statut « À faire » ou « En cours » dans
[docs/ORIGINES.md](docs/ORIGINES.md) ; la [feuille de route](https://lillite.github.io/Partage-P2P-Android/feuille-de-route.html)
du site en donne la vue d'ensemble.

## Dans l'appli

- **Accueil** : état réel de chaque réseau, transferts, débits, messages, espace libre.
- **Barre du bas** de 1 à 5 pages au choix, plus un bouton **Plus** pour les autres (Recherche,
  Mes fichiers et Tous les transferts restent aussi ouverts par les cartes de l'Accueil) ;
  chaque réseau a ses **Outils** et ses **Réglages** rangés par familles ; une recherche
  universelle trouve n'importe quelle page ou n'importe quel réglage.
- **Réglages au maximum utile par défaut** : rien à toucher pour commencer, garde-fous réels
  seulement (mémoire, sockets, anti-bannissement).
- **Fichiers** : renommage, rangement, extraction d'archives (et RAR par une extension séparée),
  empreintes, corbeille, place occupée.
- **Télécommande** : interface web en HTTPS et API compatible qBittorrent (pour Sonarr, Radarr,
  nzb360…), coupée par défaut.
- **Protection** : verrou de l'appli, coupure si le VPN tombe, journal nettoyé de toute donnée
  sensible, sauvegarde chiffrée.
- **Langues** : français et anglais, au choix ou selon la langue du téléphone (voir [docs/TRADUIRE.md](docs/TRADUIRE.md)).

## Sécurité et vie privée

- Rien ne démarre seul : un lien ou un fichier `.torrent` ouvert depuis une autre application
  demande toujours une confirmation.
- Les noms de fichiers reçus sont assainis : impossible d'écrire hors du dossier de téléchargement.
- Trafic web en HTTPS, sauf vers un indexeur local et vers les sites de listes eMule (server.met,
  nodes.dat, filtre IP) qui ne servent que du HTTP : HTTPS y est toujours essayé d'abord. Les
  `.torrent` sont téléchargés avec une limite de taille et sans redirection vers un autre protocole.
- Torrents privés respectés (aucun tracker ajouté, ni DHT ni PEX) ; trackers privés en recherche
  seulement, à un rythme qui ne les surcharge jamais.
- Passkeys des flux privés, comptes des sites et accès à l'interface web scellés par le Keystore
  Android (la clé API d'un indexeur Torznab et les mots de passe de proxy ne le sont pas encore :
  [problème ouvert](docs/PROBLEMES-OUVERTS.md)) ; aucune sauvegarde cloud des données de l'appli ;
  rapports de bug nettoyés et envoyés seulement avec votre accord.
- Chaque APK publié porte une attestation de provenance signée et une signature fixe dont
  l'empreinte figure dans chaque release.

Sur BitTorrent et eD2k, l'adresse IP reste visible des autres pairs : c'est le fonctionnement de
ces réseaux. Pour la masquer, utilisez un VPN ou le réseau I2P. Détails :
[docs/SECURITE.md](docs/SECURITE.md). Signaler une faille : [SECURITY.md](SECURITY.md), jamais
dans un ticket public.

## Organisation du dépôt

```
app/                      Interface Compose, services Android, réglages
core/                     Modèle commun, liens, recherche unifiée, journal, sécurité (Kotlin pur)
search/                   Sources web : Cardigann, Torznab, Internet Archive, bases de médias…
net-bittorrent/           Moteur BitTorrent (libtorrent)
net-ed2k/                 Moteur eD2k + Kad (jed2k)
net-i2p/                  Routeur I2P intégré (i2pd)
third-party/              jed2k (Apache-2.0) et libtorrent4j (MIT), intégrés au code source
native/                   Compilation de libtorrent, Boost, OpenSSL et i2pd ; correctifs maison
extension-rar/            Extension RAR, APK séparé (UnRAR, licence RARLAB)
extension-python/         Extension Python, APK séparé (extensions de recherche de qBittorrent)
fuzz/                     Fuzzing des décodeurs (Jazzer)
baselineprofile/          Profil de démarrage et mesures de performances
reproductible/, scripts/  Compilation reproductible et vérifications locales
relais/                   Relais des rapports de bug (Cloudflare Worker)
site/                     Site du projet (GitHub Pages)
docs/                     Documentation (français et anglais)
```

La carte détaillée du code est dans [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Compiler

Prérequis : JDK 25 (celui de la CI ; 21 convient aussi), le SDK Android (plateforme 37.2, indiquée
par `compileSdk`), Linux x86-64 pour les tests natifs et d'interopérabilité.

```sh
native/build-native.sh linux-x86_64   # moteur natif pour les tests (une fois)
./gradlew test                        # tests JVM, dont de vrais transferts entre moteurs locaux
./gradlew :app:assembleDebug          # APK dans app/build/outputs/apk/debug/
python3 scripts/verifier-local.py     # vérification rapide des modules touchés, sans le SDK
```

Un APK par architecture (arm64-v8a, armeabi-v7a, x86_64), plus un APK universel. Tout le détail
(cibles Android du moteur natif, adversaires d'interopérabilité, chaque robot de la CI) :
[docs/ROBOTS.md](docs/ROBOTS.md).

### Compilations reproductibles / Reproducible builds

Chaque APK publié peut être recompilé par n'importe qui, au bit près (signature mise à part) : `scripts/verifier-reproductible.sh <étiquette>` (Docker suffit). Détails : [docs/REPRODUCTIBLE.md](docs/REPRODUCTIBLE.md).
Every published APK can be rebuilt bit for bit by anyone (signature aside): `scripts/verifier-reproductible.sh <tag>` (Docker is enough).

## Tableaux publics / Public dashboards

Mis à jour automatiquement par la CI, avec tout leur historique ([docs/TABLEAUX.md](docs/TABLEAUX.md)) :
[interopérabilité](https://lillite.github.io/Partage-P2P-Android/interop/) (chaque nuit, échanges réels avec qBittorrent, Transmission, rTorrent, aria2, WebTorrent, BiglyBT, aMule, eMuleAI et i2psnark),
[performances](https://lillite.github.io/Partage-P2P-Android/performances/) (démarrage, fluidité, mémoire, débits, taille de l'APK, version par version),
[compilations reproductibles](https://lillite.github.io/Partage-P2P-Android/reproductible/).
Les données brutes sont aussi dans la branche [`tableaux`](https://github.com/Lillite/Partage-P2P-Android/tree/tableaux).

## Participer

- **Une question, une idée, de l'aide** : [Discussions](https://github.com/Lillite/Partage-P2P-Android/discussions).
- **Un bug, un plantage, un manque** : [ouvrir un ticket](https://github.com/Lillite/Partage-P2P-Android/issues/new/choose)
  (le fichier de diagnostic de l'appli aide beaucoup).
- **Du code** : [docs/CONTRIBUER.md](docs/CONTRIBUER.md) (règles, recettes, premières contributions) ;
  chaque pull request suit le modèle du dépôt.
- **Traduire** : [docs/TRADUIRE.md](docs/TRADUIRE.md).
- **Règles** : [docs/COMMUNAUTE.md](docs/COMMUNAUTE.md). Toute fonction de triche, d'usurpation ou
  qui nuit à un réseau ou à une communauté est strictement interdite et conduit à un blocage
  définitif ([docs/INTERDITS.md](docs/INTERDITS.md)).

## Licences

Partage P2P est sous GPL v3 ou ultérieure (voir `LICENSE`). jed2k : Apache-2.0 (`third-party/jed2k/LICENSE.txt`). libtorrent : BSD. libtorrent4j : MIT.
i2pd : BSD-3-Clause. Les extensions RAR et Python sont des APK séparés dont le code est sous
Apache-2.0 (UnRAR garde sa propre licence, Python la licence PSF). La liste complète des projets
utilisés, avec leur version et leur licence, est dans [docs/PROJETS.md](docs/PROJETS.md).
