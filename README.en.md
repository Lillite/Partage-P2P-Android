# Partage P2P

*Version française : [README.md](README.md).*

[![Build and tests](https://github.com/Lillite/Partage-P2P-Android/actions/workflows/build.yml/badge.svg?branch=main)](https://github.com/Lillite/Partage-P2P-Android/actions/workflows/build.yml)
[![Latest version](https://img.shields.io/github/v/release/Lillite/Partage-P2P-Android?include_prereleases&label=version)](https://github.com/Lillite/Partage-P2P-Android/releases)
[![Licence GPL-3.0-or-later](https://img.shields.io/github/license/Lillite/Partage-P2P-Android?label=licence)](LICENSE)
[![OpenSSF Scorecard](https://api.scorecard.dev/projects/github.com/Lillite/Partage-P2P-Android/badge)](https://scorecard.dev/viewer/?uri=github.com/Lillite/Partage-P2P-Android)
[![Interoperability](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/Lillite/Partage-P2P-Android/tableaux/interop/badge.json)](https://lillite.github.io/Partage-P2P-Android/interop/)
[![Start-up](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/Lillite/Partage-P2P-Android/tableaux/performances/badge-demarrage.json)](https://lillite.github.io/Partage-P2P-Android/performances/)
[![APK size](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/Lillite/Partage-P2P-Android/tableaux/performances/badge-taille.json)](https://lillite.github.io/Partage-P2P-Android/performances/)
[![Reproducible](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/Lillite/Partage-P2P-Android/tableaux/reproductible/badge.json)](https://lillite.github.io/Partage-P2P-Android/reproductible/)

Free and open-source (GPL-3.0-or-later) multi-network file-sharing client for Android. A single
search queries every active network and catalogue, and each download goes to the network that
fits. The engines run inside the app itself: no prebuilt third-party binary is copied into the
repository, and every published APK can be rebuilt bit for bit.

**Project site**: [lillite.github.io/Partage-P2P-Android](https://lillite.github.io/Partage-P2P-Android/) ·
**Download**: [latest release](https://github.com/Lillite/Partage-P2P-Android/releases) (Android 9 or newer) ·
**Getting started**: [step-by-step guide](docs/DEMARRER.en.md) ·
**Documentation**: [index](docs/README.en.md) ·
**Questions**: [Discussions](https://github.com/Lillite/Partage-P2P-Android/discussions)

> **Project under active development (1.0.0-alpha pre-releases).** Features arrive in batches,
> each one tested in CI (JVM tests, Android 9 and 17 emulators, real interoperability with other
> clients). The stable 1.0.0 version will be published once every work stream is finished. The
> version from before the rewrite stays in the history of the `main` branch.

The app itself is in French and English; the original texts of the app and of these documents
are French, and the names of screens are quoted in French with their English meaning.

## Networks and sources

| Network / source | Engine | What is supported (summary) |
|---|---|---|
| BitTorrent | libtorrent-rasterbar 2.1 through libtorrent4j, with in-house patches ([CORRECTIFS.en.md](docs/CORRECTIFS.en.md)) | Magnets, v1, v2 and hybrid `.torrent` files, DHT, PEX, LSD, UPnP / NAT-PMP, uTP, encryption, WebRTC (WebTorrent), web seeds, torrent creation, file selection, sequential mode, queues, speed limits, scheduler, IP filter, seedbox, Vuze DHT (BiglyBT), local DHT index |
| eD2k (servers) and Kad | jed2k, integrated as source code and heavily extended | TCP and UDP server search, Kad, sources, upload queue and credits, source exchange, AICH, obfuscation, sharing one's own files, mod features (anti-leecher, notes, messaging, friends, directory of Partage P2P users…), NAT-T |
| I2P | i2pd built into the app | Built-in router, BitTorrent over I2P (I2P DHT, I2P trackers), search on I2P sites |
| Search sites | Cardigann engine (public Prowlarr and Jackett definitions), Torznab, qBittorrent Python search plugins (separate extension) | Public sites, indexers, private trackers for **search only** (never any automatic download), Internet Archive, PeerTube |
| Works | media databases (TVmaze, AniList, Kitsu, MusicBrainz, Open Library, Wikidata…) | Work page, search under every title and every language |
| Feeds | RSS and Torznab, new items from DHT, Kad and sites | Unified list, alerts, automatic download rules (off for private feeds) |

Every feature, with its origin (client, mod, protocol, library) and the PR that delivered it, is
in [docs/ORIGINES.md](docs/ORIGINES.md) ([reader's guide](docs/ORIGINES.en.md)); the map by
screen is in [docs/FONCTIONS.en.md](docs/FONCTIONS.en.md); the settings and their default
values in [docs/REGLAGES.md](docs/REGLAGES.md) ([reader's guide](docs/REGLAGES.en.md)). In the
app, Réglages › Origines, projets et licences (Settings › Origins, projects and licences) shows
the same list, readable offline.

## Not there yet

- **Other networks**, each as a module of the same app, once eMule and BitTorrent are judged
  complete: Direct Connect, Gnutella, Soulseek, IPFS, Hyphanet, then IRC, Usenet and direct
  download.
- **Desktop version** (Windows, macOS, Linux): the engines do not depend on Android for that
  reason.
- **Stable 1.0.0 version**, after a final pass over all the code and all the components.

Planned or ongoing features have the "À faire" (to do) or "En cours" (in progress) status in
[docs/ORIGINES.md](docs/ORIGINES.md); the site's [roadmap](https://lillite.github.io/Partage-P2P-Android/en/feuille-de-route.html)
gives the overview.

## In the app

- **Accueil** (Home): real state of each network, transfers, rates, messages, free space.
- **Bottom bar** of 1 to 5 pages of your choice, plus a **Plus** (More) button for the others
  (Search, My files and All transfers are also opened by the Home cards); each network has its **Outils** (Tools) and its **Réglages** (Settings) grouped by
  family; a universal search finds any page or any setting.
- **Settings at their most useful by default**: nothing to change to get started, real
  safeguards only (memory, sockets, anti-ban).
- **Files**: renaming, sorting, archive extraction (and RAR through a separate extension),
  hashes, trash, used space.
- **Remote control**: HTTPS web interface and qBittorrent-compatible API (for Sonarr, Radarr,
  nzb360…), off by default.
- **Protection**: app lock, cut-off if the VPN drops, log cleaned of all sensitive data,
  encrypted backup.
- **Languages**: French and English, chosen or following the phone's language (see
  [docs/TRADUIRE.en.md](docs/TRADUIRE.en.md)).

## Security and privacy

- Nothing starts on its own: a link or a `.torrent` file opened from another app always asks for
  confirmation.
- Received file names are sanitised: writing outside the download folder is impossible.
- Web traffic over HTTPS, except towards a local indexer and towards the eMule list sites
  (server.met, nodes.dat, IP filter) that only serve HTTP: HTTPS is always tried first there.
  `.torrent` files are downloaded with a size limit and without redirection to another protocol.
- Private torrents respected (no tracker added, neither DHT nor PEX); private trackers for search
  only, at a pace that never overloads them.
- Passkeys of private feeds, site accounts and web interface credentials sealed by the Android
  Keystore (the API key of a Torznab indexer and proxy passwords are not yet:
  [open problem](docs/PROBLEMES-OUVERTS.en.md)); no cloud backup of the app data; bug reports
  cleaned and sent only with your consent.
- Every published APK carries a signed provenance attestation and a fixed signature whose
  fingerprint is given in every release.

On BitTorrent and eD2k, the IP address stays visible to other peers: that is how these networks
work. To hide it, use a VPN or the I2P network. Details: [docs/SECURITE.en.md](docs/SECURITE.en.md).
Report a vulnerability: [SECURITY.md](SECURITY.md), never in a public issue.

## Repository layout

```
app/                      Compose interface, Android services, settings
core/                     Shared model, links, unified search, log, security (pure Kotlin)
search/                   Web sources: Cardigann, Torznab, Internet Archive, media databases…
net-bittorrent/           BitTorrent engine (libtorrent)
net-ed2k/                 eD2k + Kad engine (jed2k)
net-i2p/                  Built-in I2P router (i2pd)
third-party/              jed2k (Apache-2.0) and libtorrent4j (MIT), integrated as source code
native/                   Build of libtorrent, Boost, OpenSSL and i2pd; in-house patches
extension-rar/            RAR extension, separate APK (UnRAR, RARLAB licence)
extension-python/         Python extension, separate APK (qBittorrent search plugins)
fuzz/                     Decoder fuzzing (Jazzer)
baselineprofile/          Start-up profile and performance measurements
reproductible/, scripts/  Reproducible build and local checks
relais/                   Bug report relay (Cloudflare Worker)
site/                     Project site (GitHub Pages)
docs/                     Documentation (French and English)
```

The detailed map of the code is in [docs/ARCHITECTURE.en.md](docs/ARCHITECTURE.en.md).

## Building

Requirements: JDK 25 (the CI one; 21 also works), the Android SDK (platform 37.2, given by
`compileSdk`), Linux x86-64 for the native and interoperability tests.

```sh
native/build-native.sh linux-x86_64   # native engine for the tests (once)
./gradlew test                        # JVM tests, including real transfers between local engines
./gradlew :app:assembleDebug          # APK in app/build/outputs/apk/debug/
python3 scripts/verifier-local.py     # quick check of the changed modules, without the SDK
```

One APK per architecture (arm64-v8a, armeabi-v7a, x86_64), plus a universal APK. All the details
(Android targets of the native engine, counterpart clients for interoperability, every CI robot):
[docs/ROBOTS.en.md](docs/ROBOTS.en.md).

### Reproducible builds

Every published APK can be rebuilt bit for bit by anyone (signature aside):
`scripts/verifier-reproductible.sh <tag>` (Docker is enough). Details:
[docs/REPRODUCTIBLE.en.md](docs/REPRODUCTIBLE.en.md).

## Public dashboards

Updated automatically by the CI, with their full history ([docs/TABLEAUX.en.md](docs/TABLEAUX.en.md)):
[interoperability](https://lillite.github.io/Partage-P2P-Android/interop/) (every night, real exchanges with qBittorrent, Transmission, rTorrent, aria2, WebTorrent, BiglyBT, aMule, eMuleAI and i2psnark),
[performance](https://lillite.github.io/Partage-P2P-Android/performances/) (start-up, smoothness, memory, rates, APK size, version by version),
[reproducible builds](https://lillite.github.io/Partage-P2P-Android/reproductible/).
The raw data is also in the [`tableaux`](https://github.com/Lillite/Partage-P2P-Android/tree/tableaux) branch.

## Taking part

- **A question, an idea, help**: [Discussions](https://github.com/Lillite/Partage-P2P-Android/discussions).
- **A bug, a crash, something missing**: [open an issue](https://github.com/Lillite/Partage-P2P-Android/issues/new/choose)
  (the app's diagnostic file helps a lot).
- **Code**: [docs/CONTRIBUER.en.md](docs/CONTRIBUER.en.md) (rules, recipes, first contributions);
  every pull request follows the repository template.
- **Translating**: [docs/TRADUIRE.en.md](docs/TRADUIRE.en.md).
- **Rules**: [docs/COMMUNAUTE.en.md](docs/COMMUNAUTE.en.md). Any cheating or impersonation
  feature, or anything meant to harm a network or a community, is strictly forbidden and leads
  to a permanent block ([docs/INTERDITS.md](docs/INTERDITS.md)).

## Licences

Partage P2P is under GPL v3 or later (see `LICENSE`). jed2k: Apache-2.0
(`third-party/jed2k/LICENSE.txt`). libtorrent: BSD. libtorrent4j: MIT. i2pd: BSD-3-Clause. The
RAR and Python extensions are separate APKs whose code is under Apache-2.0 (UnRAR keeps its own
licence, Python the PSF licence). The full list of projects used, with their version and licence,
is in [docs/PROJETS.md](docs/PROJETS.md) ([reader's guide](docs/PROJETS.en.md)).
