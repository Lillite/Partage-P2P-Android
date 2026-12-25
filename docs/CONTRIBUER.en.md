# Contributor guide

*Version française : [CONTRIBUER.md](CONTRIBUER.md).*

This guide is for developers who want to understand and change Partage P2P. It complements
[ARCHITECTURE.en.md](ARCHITECTURE.en.md) (the map of the code) and [ROBOTS.en.md](ROBOTS.en.md)
(build, test, CI). Forbidden contributions and their sanction are in [INTERDITS.md](INTERDITS.md)
(French and English): read it first.

## Quick start

```sh
git clone https://github.com/Lillite/Partage-P2P-Android.git && cd Partage-P2P-Android
native/build-native.sh linux-x86_64     # native engine for the tests (once)
./gradlew test                          # all JVM tests
./gradlew :app:assembleDebug            # APK (after the Android targets of the native engine)
```

Details, requirements and interoperability counterparts (aMule, i2psnark, i2pd, eMuleAI):
[ROBOTS.en.md](ROBOTS.en.md).

## Project rules

1. **Additions and improvements only.** An existing function is never removed nor replaced by a
   poorer version. A rename is justified in the PR.
2. **A requirements document before the code** for any notable function: each line has an identifier
   (families of [ORIGINES.md](ORIGINES.md) ([reader's guide](ORIGINES.en.md))) and its origin (client, mod, protocol).
3. **One automated test per requirements-document line**, and in the PR description a table "ligne du
   cahier / test / résultat" (requirements line / test / result).
4. **Documentation updated in the same PR**: [ORIGINES.md](ORIGINES.md) for each function (its row in `docs/origines/XX.md`, the file of its family),
   [PROJETS.md](PROJETS.md) ([reader's guide](PROJETS.en.md)) for each dependency, [CORRECTIFS.en.md](CORRECTIFS.en.md) for each
   native patch, [REGLAGES.md](REGLAGES.md) ([reader's guide](REGLAGES.en.md)) regenerated for each setting, an
   [ADR](adr/README.en.md) for each major technical choice, a [specification](specs/README.en.md)
   for each protocol extension (`PP…` tag, private opcode, custom UDP packet) with its hex example
   checked by `SpecExamplesTest`. The `origines.yml` checks block otherwise. French documents
   have an English version (`.en.md`) kept in step, apart from the cases listed in
   [docs/README.en.md](README.en.md).
5. **Nothing private in the documentation**: no name, domain, address or screenshot of a private
   tracker or discreet community; no passkey; examples use documentation addresses (192.0.2.x,
   198.51.100.x, 203.0.113.x, 2001:db8::), invented nicknames and hashes. No personal information
   about anyone (name, first name, e-mail address): in code, commits, PRs and documentation, write
   "the maintainer".
6. **Respect for networks**: defaults at their useful maximum, but never to the point of
   overloading a server, tracker, site or node; delays requested by servers and trackers are
   honoured; private trackers are search only (ADR 0008).
7. **User privacy**: a function that writes to others or sends data to an outside service is off
   by default; no secret in the logs.
8. **Key entry screens** (API key, passkey, identifier) explain in simple steps how to get the key,
   with a verified direct link to the right page of the site.
9. **Never a folder path to type**: visual picker (SAF or built-in file explorer), manual entry only as a
   secondary option.
10. **Engines without Android**: `core`, `search` and `net-*` import no Android API (ADR 0004).

## Review and merge

- Pull requests from outside contributors **are never merged automatically**. They are reviewed,
  including for security (added dependencies, network, permissions, data sent), then the
  maintainer decides.
- A PR must pass every robot (see [ROBOTS.en.md](ROBOTS.en.md)). A test is never turned off or
  weakened to get green.
- Any cheating, impersonation or harmful contribution leads to the PR being closed and its author
  being blocked for good ([INTERDITS.md](INTERDITS.md)).

## Code conventions

- **Kotlin** for all new code; Java only in `third-party/` (jed2k, libtorrent4j).
- **Code names and comments in English**; **app texts in French**, using the informal "tu"
  ("Ton fichier est prêt"). Translation of the app texts is planned (string extraction, then
  collaborative translation).
- KDoc comments on each setting: they feed [REGLAGES.md](REGLAGES.md).
- Cite the requirements-document identifier in code when it helps (`// CF-34: …`): the check verifies it
  exists in ORIGINES.md.
- Coroutines: never a network or disk call on the main thread; one scope per engine.
- Commit messages and PR descriptions in French.

## Recipes

### Add a search source

1. Implement `SearchSource` (or `PagedSearchSource` if the source pages) in `search/`.
2. Follow `SitePolicy` (one request at a time for a site with an account, pauses on 429 and 503)
   and the pacing of `LiveSearch`.
3. Register the source in `app/…/Engines.kt`; add a test with `mockwebserver3`.
4. An RE line in ORIGINES.md; if the site needs a key, a key guide (`KeyGuides`).

### Add a setting

1. Add the field, with its default value and a KDoc comment, to the settings class concerned
   (`UserSettings`, `EmuleSettings`, `BtSettings`, `FilesSettings`…).
2. For BitTorrent, add the catalogue entry (`BtSettingsCatalog`: section, label, help).
3. Wire the screen, then `python3 .github/scripts/reglages.py --ecrire`.
4. A test that checks the setting really acts (see `EverySettingActsTest` for BitTorrent).

### Add an eMule or BitTorrent function

- eMule: `net-ed2k/`; a test against aMule if the function touches the protocol (`Amule*Test`).
- BitTorrent: `net-bittorrent/`; tests against the real native libtorrent (`linux-x86_64`).
- If the native engine must change: a patch in `native/patches/`, justified by a test or a
  measurement, described in [CORRECTIFS.en.md](CORRECTIFS.en.md).

### Add a network

A `net-<network>` module that depends on `core` only, wired into `Engines.kt`; its search results
go through `SearchSource`, its transfers through the common transfer interface. Open a discussion
with a requirements document first: the project only adds a network once eMule and BitTorrent are judged
complete.

### Add a dependency

One line in `gradle/libs.versions.toml`, one line in [PROJETS.md](PROJETS.md) (link, version,
licence, role), a GPL-3.0-compatible licence. The "Dependencies" robot refuses a library carrying
a vulnerability of high or critical severity; a lower severity is raised in review.

## Good first contributions

- Fill in an origin marked "non retrouvée" (not found) in [ORIGINES.md](ORIGINES.md), with a public
  source.
- Add a KDoc comment to a setting that has none ("—" column of [REGLAGES.md](REGLAGES.md)).
- Confirm a licence marked "à confirmer" (to be confirmed) in [PROJETS.md](PROJETS.md).
- Add a test on a protocol parser or a fuzzing target (`fuzz/`).
- Report a missing mod, client or function with the dedicated issue form.

## Going further

- [ARCHITECTURE.en.md](ARCHITECTURE.en.md): modules, threads, data flows, persistence.
- [adr/](adr/README.en.md): why the project is built this way.
- [CORRECTIFS.en.md](CORRECTIFS.en.md): what we change in libtorrent and i2pd, and why.
- [REGLAGES.md](REGLAGES.md): each setting and its default value.
- [ORIGINES.md](ORIGINES.md) and [PROJETS.md](PROJETS.md): where each function comes from, which
  projects we build on.
