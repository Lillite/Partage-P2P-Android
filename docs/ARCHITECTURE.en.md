# Partage P2P architecture

*Version française : [ARCHITECTURE.md](ARCHITECTURE.md).*

Technical view of the app for anyone who wants to read, change or port the code. Structural
choices are justified in the [architecture decisions](adr/README.en.md); native engine patches in
[CORRECTIFS.en.md](CORRECTIFS.en.md); each setting in [REGLAGES.md](REGLAGES.md) ([reader's guide](REGLAGES.en.md)); the origin of
each function in [ORIGINES.md](ORIGINES.md) ([reader's guide](ORIGINES.en.md)).

## Modules

A single app, split into Gradle modules (ADR 0001). The engines import no Android API (ADR 0004):
only `app` depends on Android.

| Module | Type | Role | Lines of code (main) | JVM tests |
|---|---|---|---|---|
| `app` | Android application (Compose) | screens, background service, notifications, widgets, settings, wiring of the engines (`Engines.kt`), finished files, diagnostics, updates | ~21,200 Kotlin | 21 |
| `core` | pure JVM | common model (result, content identity, network), unified search, log, report scrubbing, public trackers, messaging (`chat/`), files (`files/`), port mapping (`net/`) | ~6,300 | 165 |
| `search` | pure JVM | search sources: public sites, Cardigann engine, Torznab, native indexers, media databases, seedbox, RSS, site access policy | ~7,100 | 108 |
| `net-ed2k` | Android library, code without Android | eD2k and Kad engine on top of jed2k: servers, Kad 2, sources, upload queues, credits, security, community, NAT-T, Partage P2P extensions | ~16,800 | 202 |
| `net-bittorrent` | Android library, code without Android | BitTorrent engine on top of libtorrent: session, settings, trackers, I2P DHT, DHT index, web interface, streaming | ~6,700 | 80 |
| `net-i2p` | pure JVM | embedded i2pd router (JNI) | ~130 | 2 |
| `third-party/jed2k` | Java | original eD2k/Kad engine, modified (Apache-2.0) | ~28,600 | — |
| `third-party/libtorrent4j` | Java + SWIG | Java bindings of libtorrent, regenerated (MIT) | ~51,200 (including generated code) | — |
| `fuzz` | JVM | fuzzing of protocol parsers (Jazzer) | — | Jazzer targets |
| `extension-rar`, `extension-rar-contrat` | separate APK, contract | opening encrypted RAR files with UnRAR (ADR 0006) | ~460 Kotlin + ~700 C++ (JNI bridge and tests, UnRAR excluded) | 3 |
| `native/` | C++ (scripts) | building libtorrent, Boost, OpenSSL, i2pd for 4 targets, patches | — | engine C++ tests |
| `relais/` | JavaScript (Cloudflare Worker) | bug report relay (ADR 0007) | — | `test.mjs` |

Figures taken on 10 Dec. 2026 (`find … | xargs cat | wc -l`, number of `@Test` annotations).

### Module dependencies

```mermaid
graph TD
  app --> core
  app --> search
  app --> net-ed2k
  app --> net-bittorrent
  app --> net-i2p
  app --> extension-rar-contrat
  search --> core
  net-ed2k --> core
  net-ed2k --> jed2k[third-party/jed2k]
  net-bittorrent --> core
  net-bittorrent --> lt4j[third-party/libtorrent4j]
  lt4j -. JNI .-> libtorrent[(libtorrent4j.so : libtorrent 2.1.3 + Boost + OpenSSL + libdatachannel)]
  net-i2p --> core
  net-i2p -. JNI .-> i2pd[(libi2pd4j.so : i2pd 3.0.0.1)]
  fuzz --> core
  fuzz --> jed2k
  extension-rar -. bound service, shared signature .-> app
```

`core` depends on no other project module. No network module depends on another: exchanges
between networks (cross-downloading, unified search) go through `core` and are orchestrated by
`app`.

## Processes and lifecycle

- **Two processes.** The main process carries the interface and the eD2k and BitTorrent engines;
  the I2P router runs apart, in the `:i2p` process (`I2pService`), so that a native i2pd crash
  does not take the app down. `PartageApp` (Application) creates the log and the preferences at
  start. `Engines` owns all engines, one instance per main process; its `CoroutineScope`
  (`SupervisorJob` + `Dispatchers.Default`) carries everything running in the background.
- **Network start.** By default as soon as the app opens (`startOnOpen`), otherwise at the first
  search or download; at phone boot when `startOnBoot` (`BootReceiver`).
- **Foreground service.** `TransferService` (`foregroundServiceType="specialUse"`) keeps the
  engines alive with the screen off. It holds the CPU wake lock and the Wi-Fi lock **only during an
  actual transfer**, so as not to drain the battery at rest.
- **Interface.** `MainActivity` + `MainViewModel` (Jetpack Compose, Material 3). The interface
  reads engine state through `StateFlow`s. Aim: no engine call on the main thread. Known
  exception: the `.torrent` preview when a file is opened (`MainViewModel.openAddFile` calls
  `preview` directly); listed among the open problems.

## Threads

| Where | Threads | Note |
|---|---|---|
| Interface | Android main thread | Compose; no network call, and no disk access except the exception above |
| Orchestration (`Engines`, ViewModel) | `Dispatchers.Default` and `Dispatchers.IO` coroutines | a swallowed error is logged (`CoroutineErrors`) |
| libtorrent | its own native threads: network, disk (`aio_threads`), hashing (`hashing_threads`) | adjustable (BitTorrent profiles, see REGLAGES.md); alerts read by `AlertJournal` |
| jed2k | NIO selector of `Session` and of the Kad DHT | plus short named threads (`ed2k-unmap`…) |
| i2pd | the router's native threads, in the `:i2p` process | started once by that process (`I2pRouter`) |
| Log | one background writer thread | a call never blocks the caller; recognised secrets masked before writing |

## Data flows

### Search

1. The screen sends a query to `UnifiedSearch` (`core`), which sends it **at the same time** to
   each `SearchSource`: eD2k servers, Kad, public sites, Cardigann engine, Torznab, local and
   shared DHT index, media databases.
2. A slow or failing source never blocks the others (`SourceState` per source). Paged sources
   (`PagedSearchSource`) only give the next page when the screen needs it.
3. `Merger` merges answers by content identity (`ContentId`: BitTorrent v1 infohash or ed2k hash;
   the v2 infohash and AICH are not merge keys yet); a result keeps the list of networks and sites
   that gave it.
4. `HitInspector` flags each result (already downloaded, shared, known fake, suspicious).
5. Sites asking for a human check raise `NeedsVerification`: the app opens the page, the user
   passes the check once, cookies are reused. Per-site access rules (`SitePolicy`: one request at
   a time for a site with an account, pauses on 429 and 503) protect sites and the user's account
   (ADR 0008).

### Download

A link (magnet, `.torrent`, `ed2k://`) goes through `Engines`, which picks the engine. Finished
files then go through the `app/files` chain: name cleaning, sorting, archive extraction, danger
check and, if the user turned it on, VirusTotal (by hash, with their key). The trash is a hidden
folder, never shared.

### Persistence

| Data | Where | Format |
|---|---|---|
| Settings | private preferences, key `v1` | JSON of `UserSettings`, unknown keys kept |
| BitTorrent resume data, DHT table | app's private folder | libtorrent resume data and session state: restart without re-checking |
| eMule: identity, credits, known files, sources | private folder | eMule-compatible formats (`clients.met`, `known.met`, `.part.met`) |
| Conversations, notes, lists (spam, trust, blocks) | private folder | TSV or text files |
| Site keys, media database keys, VirusTotal key, private RSS feed addresses, seedbox access | Android keystore (`KeystoreSealer`) | sealed |
| Torznab indexer API key (`Indexer.apiKey`), proxy and web interface passwords | settings (`UserSettings`) | **plain text** in the private preferences; sealing planned (open problem) |
| Log | private folder | rotating, compressed JSON Lines |

## Native engines

- **libtorrent 2.1.3** built in the repository with Boost 1.92, OpenSSL 4.1.1 and libdatachannel
  (WebTorrent), seven patches (ADR 0002, [CORRECTIFS.en.md](CORRECTIFS.en.md)). Java bindings are
  generated by SWIG 4.5.1; an API added by a patch is exposed as a free function
  (`remove_tracker_ex`, `pop_tex_trackers_ex`).
- **i2pd 3.0.0.1** built by the same script into `libi2pd4j.so`, driven through SAM 3.3; I2P DHT
  written in Kotlin (`net-bittorrent/…/i2p/`).
- Targets: `android-arm64`, `android-arm`, `android-x86_64` (APK) and `linux-x86_64` (JVM tests:
  engine tests run against the real native library, without an emulator).
- Every source is checked (SHA-256 of archives, commit of git tags).

## Security and privacy boundaries

- **Log**: recognised secrets (keys, passkeys, passwords) are masked when written. Values marked
  private (keys starting with `!`) stay in the local log and are removed from reports. The log
  only leaves the phone inside a report the user accepted.
- **Reports**: `ReportScrubber` removes keys, passkeys, passwords, IP addresses, file names,
  hashes, nicknames, friend identifiers and message contents; leak tests. Sent only with the
  user's consent, after a preview (ADR 0007).
- **Private torrents**: DHT, PEX, LSD, holepunch and adding trackers are off (BEP 27 and patch
  0005), including for a torrent recognised as private by its tracker.
- **Functions that write to others or send to an outside service** (away message, VirusTotal,
  shared spam list, IRC rooms, directory): off by default.
- **RAR extension**: separate process, the app creates each file; password never logged.

## Interoperability and verification

The engines are tested against **real clients** in CI: aMule 2.3.3 (eD2k and Kad, both ways),
eMuleAI 1.6 under Wine (NAT-T, uTP), i2psnark (I2P DHT), i2pd (SAM). Part of the parsers is
fuzzed (Jazzer, `fuzz` module: jed2k combinators, links, search expressions, ChatCodec and
SharedIndex; the directory, the local announcement, STUN and NAT-T frames, in `net-ed2k`, which
the JVM `fuzz` module cannot import, get random inputs in its `FuzzTest`).
The robots and what they check are described in [ROBOTS.en.md](ROBOTS.en.md). Public
interoperability, performance and reproducible build tables are published by a dedicated work
stream; this document will link to them once online.

## Where to add what

| I want… | Where |
|---|---|
| a search source | `search/` (implement `SearchSource` or `PagedSearchSource` from `core`), then register it in `app/…/Engines.kt` |
| an eMule function | `net-ed2k/` (Kotlin); `third-party/jed2k` only if the base protocol must change |
| a BitTorrent function | `net-bittorrent/`; a libtorrent patch only with a test or a measurement ([CORRECTIFS.en.md](CORRECTIFS.en.md)) |
| a setting | the settings class concerned (see [REGLAGES.md](REGLAGES.md)), the screen, then `reglages.py --ecrire` |
| a network | a `net-<network>` module depending on `core` only, wired into `Engines.kt` |
| a screen | `app/…/ui/` |
| a function or a dependency | its row in [ORIGINES.md](ORIGINES.md) and [PROJETS.md](PROJETS.md): the Gradle task `docsOrigines` copies them into the app, read by `core/…/origins/Origins.kt` (« Origines, projets et licences » page) |

The full contributor guide is [CONTRIBUER.en.md](CONTRIBUER.en.md).
