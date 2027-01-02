# Building, testing and the repository robots

*Version française : [ROBOTS.md](ROBOTS.md).*

## Building locally

Requirements: Linux x86-64 (native and interoperability tests only run there), JDK 25 (the one used by the CI; 21, the one of the frozen environment that builds the published APK, also works), Android
SDK (platform given by `compileSdk` in the `build.gradle.kts` files), `git`, `curl`, `perl`,
`make`, a C++ compiler and Python 3. The NDK, Boost, OpenSSL and the libtorrent and i2pd sources
are downloaded and checked by the native script.

```sh
# 1. Native engine for the JVM tests (long the first time; native/work keeps the sources)
native/build-native.sh linux-x86_64
# 2. For the APK: the three Android architectures
for c in android-arm64 android-arm android-x86_64; do native/build-native.sh "$c"; done
# 3. Module tests (model, search, real BitTorrent locally, eD2k)
./gradlew test
# 4. Debug APK (and the RAR extension)
./gradlew :app:assembleDebug :extension-rar:assembleDebug
```

Without `native/out/linux-x86_64/libtorrent4j.so`, the `net-bittorrent` tests stop with the
message "Moteur natif absent" (native engine missing). CI only rebuilds the engine when the native
script, `native/versions.properties`, the patches, `native/i2pd/` or libtorrent4j's SWIG files
change (cache key).

### Quick check without the Android SDK

Where Google Maven cannot be reached (containers, proxy), the full build does not configure.
`scripts/verifier-local.py` builds, on the side, a JVM mirror of the modules that only need the JVM
(core, search, net-i2p, net-ed2k, net-bittorrent, jed2k, libtorrent4j), with the dependencies read
from their `build.gradle.kts` and `gradle/libs.versions.toml`, and runs the Python checks, the
compilation, the JVM tests and Detekt (ktlint rules, the repository baseline: only new findings
count). It needs a `gradle` command (8.14 or later) and Python 3.11.
Limit: AndroidX libraries, even in their JVM build (`androidx.sqlite:sqlite-bundled` in core, since
PR 80), are only published on Google Maven. Without access to `dl.google.com`, core and every
module that depends on it do not compile locally; the summary then names the missing dependency,
and those modules are checked in CI.

```sh
python3 scripts/verifier-local.py                  # modules touched compared with origin/main
python3 scripts/verifier-local.py --tout           # all JVM modules
python3 scripts/verifier-local.py core --tests '*CatalogFetchTest*'
```

CI remains the reference (emulators, Lint, APK, Android native, aMule): this script only saves a
round trip for an error that was visible before pushing.

### Interoperability tests locally

Tests against real clients skip themselves (`assumeTrue`) when their counterpart is missing:

| Counterpart | Setup | Tests |
|---|---|---|
| aMule 2.3.3 | `sudo apt-get install amule-daemon amule-utils` then `for i in 1 2 3 4; do sudo ip addr add 10.77.0.$i/32 dev lo; done` (aMule refuses 127/8 as a source or server) | `net-ed2k/…/Amule*Test.kt` |
| i2psnark | `net-bittorrent/interop/i2psnark.sh` (clones `i2p.i2p` at the version in `libs.versions.toml`) | `I2psnarkInteropTest` |
| BiglyBT (Vuze DHT) | `net-bittorrent/interop/biglybt-dht.sh` (clones BiglyBT at the version in `libs.versions.toml`, builds its core and the `BbtNode` driver) | `VuzeBiglyBtInteropTest` |
| i2pd | real i2pd router built in the repository | `I2pRouterTest` (only test that starts i2pd); `I2pDhtSamTest` uses a simulated SAM bridge and `I2pUdpTrackerTest` a simulated tracker |
| eMuleAI 1.6 | Docker and Wine (`.github/workflows/interop-emuleai.yml`) | `EmuleAiInteropTest` (~30 min) |

The uTP measurement of `PerformanceTest` depends on the system's socket buffer ceiling:
`sudo sysctl -w net.core.rmem_max=4194304 net.core.wmem_max=4194304`, as in CI.

### Known pitfalls

- **aMule 2.3.3 stops reading a connection under heavy CPU load** (receive queue frozen, visible
  in `/proc/net/tcp`). The tests detect it (`AmuleStallWatch`, 10 s) and restart aMule. The aMule
  tests of `net-ed2k` avoid running at the same time as the Kotlin compilation of `app`.
- **aMule can stay stuck at "Completing"** at 100 % (race in its `ThreadScheduler`): the file never
  reaches `Incoming`. A test fix is in progress in the eMule work stream.
- **Low ID callback**: aMule and eMule ignore a callback arriving while they believe the previous
  connection is still open (`CLOSE_WAIT`). The engine waits 10 s after a close before any
  callback, then retries at 20 s.
- **libtorrent and signals**: its `SIGSEGV`/`SIGBUS` handler does not chain; JVM tests preload
  `libjsig.so` (configured in `net-bittorrent/build.gradle.kts`). A native crash leaves an
  `hs_err` report in `build/hs_err/`. In CI ("Compilation et tests" and "Couverture des tests"),
  `.github/scripts/plantage-natif.sh` writes its beginning to the log and translates each
  `libtorrent4j.so+0x…` address into a libtorrent function with the engine's symbols (issues #110
  and #114).
- **Detekt `--auto-correct`**: never run it on the whole repository. Old formatting findings are
  kept in the baseline, and auto-correction rewrites them anyway: about 250 files reformatted
  (imports reordered, `Engines.kt`, `EmuleSettingsScreen.kt`…), an unreadable diff and conflicts with
  every work stream. Fix the new finding by hand, or apply the patch of the "Corrections de forme"
  (formatting fixes) robot, limited to the lines of the PR.
- **New Detekt version**: it can report thousands of old findings at once (alpha.8: the
  `NoSemicolons` rule also targets a `;` separating two statements on one line, 3,067 cases).
  Rebuild the baseline with `./gradlew detektBaseline`, then keep the UNION with the old one (no
  line removed), so new code stays checked without reformatting the repository.
- **`gradlew.bat`** is stored with Windows line endings (CRLF) and marked `-text` in
  `.gitattributes`: otherwise Git saw it as modified in every working copy.
- **Monkey stopped by another process**: the monkey stops at the first freeze or crash, even
  one from a system process (16 Dec, Android 17: the `systemui` screenshot).
  `.github/scripts/singe-verdict.sh` reads which process is at fault. If it is the app, or if it
  is unreadable, the job fails as before. Otherwise a warning is shown and the same seed is
  replayed once. If that second run stops on another process again, the job passes with a
  « partial run » warning. A single incident line naming the app is enough for the job to fail.
- **Out of memory during the monkey** (#192, #326): the app is dead and its heap with it. So,
  during every monkey run, from the first one on, the job samples the Java heap every 3 s
  (`dumpsys meminfo`, "Dalvik Heap" row). It dumps it (`am dumpheap`) as soon as it exceeds 75%
  of the limit, which is reported even if the app holds. The dump freezes the app for a few
  seconds: a freeze right after probably comes from it, and the log says so, but the failure
  still counts, the full heap being the defect. After an out of memory with no dump retrieved,
  the same seed is replayed once, for diagnosis only. The job then prints the
  classes and the largest objects of the app heap in the log (`.github/scripts/releve-tas.py`),
  then what keeps them alive, field by field up to a static field or a GC root
  (`.github/scripts/resume-tas-gardiens.py`).
  The compressed dump stays in the artifact. A second run is for diagnosis only: the failure
  of the first one still counts.
  A heap that fills up between two samples escapes this sampling, so the debug app dumps its own
  heap at the moment it runs out of memory, before writing its report (`diag/OomDump.kt`). It does so only when the
  robot asks, through a marker file the robot puts in the app's folder before each run. The job
  retrieves this dump and analyses it the same way, without replaying the seed. The heap peak is
  printed for every seed. To provoke an intermittent defect, `tests-android.yml` started by hand
  takes a seed and a number of runs (20 at most): the seed is replayed that many times, without
  the tests.
- **SWIG bindings**: after a libtorrent upgrade or a patch adding a function, regenerate
  `third-party/libtorrent4j` (`third-party/libtorrent4j/swig/run-swig.sh`); the "Liaisons SWIG à
  jour" (SWIG bindings up to date) job fails otherwise.
- **No IPv6 on GitHub machines**: a node with only an IPv6 address (`router.silotis.us`) cannot be
  pinged there. The "Veille nœuds DHT" (DHT nodes watch) shows it as "NON TESTABLE" instead of "SILENCE".
  A node silent for several Mondays in a row is added to `MUETS_CONNUS` (`.github/scripts/dht_amorcage.py`)
  and to `DhtBootstrap.CATALOGUE_MUTE` (the self-test checks they match) with its finding: it stays
  in the app, skipped at start (RS-38), shows every Monday as "MUET CONNU" (known silent), and only a
  newly silent node opens a ticket (#104). It also leaves `DhtBootstrap.CATALOGUE_ALIVE` if it was there:
  the table marks a node of that catalogue that no longer answers, and the self-test checks each one is
  in `DHT_ROUTERS` (so pinged every Monday) and is not a known silent node.
- **Artifact with several paths**: `upload-artifact` stores files under the common ancestor of its
  paths (`resultats/junit/…` with `eai-logs/…` for eMuleAI, or with `journaux/…` for BitTorrent), not
  at the root. A script reading the
  artifact therefore looks for its files at any depth (`interop-sans-resultat.sh`, #165: a false failed
  "Exécution du test" case was added every night although the test passed).

## The robots (GitHub Actions)

All robots are in `.github/workflows/`. Project rules: a robot must really serve; a check is never
weakened nor a test turned off to get green; a transient infrastructure failure may be re-run,
never a real failure. The 12 heavy robots run only on ready PRs, not on drafts (see "Heavy robots
only on ready PRs"); the "Trigger" column applies to a ready PR.

The table is sorted by file name, in the same order as the French one (checked by `verifier-communaute.py`): a new bot goes in its place, never at the end of the table.

| Robot | File | Trigger | What it checks or produces |
|---|---|---|---|
| AddressSanitizer | `asan.yml` | every night, manual (chosen tests), ready PRs that change native code (libtorrent, i2pd, their patches, the JNI bindings, `native/build-native.sh`) | builds `libtorrent4j.so` and `libi2pd4j.so` (I2P router) with GCC's memory-error detector (`SANITIZER=address native/build-native.sh linux-x86_64`, in `native/out-address`, never in the APK), then runs every net-bittorrent and net-i2p test on them, and at night the real-network bench (6 min, the only one that reproduces the i2pd crash of 31 Dec); a fault (use after free, overflow, double free) fails the robot and its full report is shown (`asan-rapports.sh`, `tests/test_asan.py`); the tunnel engine (Rust) is not instrumented |
| APK audit | `audit-apk.yml` | push to `main`, every Monday, PRs touching this robot | MobSF: final manifest, exported components, permissions |
| Build and tests | `build.yml` | every push and PR | native engine (4 targets, cached), all JVM tests including aMule and i2psnark interoperability (the eD2k and BitTorrent tests in parts on separate machines, see "Tests in parts"), UnRAR native tests, APKs signed with the fixed key in a separate job, component list (SBOM) in another; pre-release on every push to `main`; no tag publishes one (see "Publish the final version") |
| Release candidate trials | `candidate.yml` | by hand | VE-1, VE-19 to VE-23, VE-26, VE-32 and VE-33: the published APK of the release candidate, nothing rebuilt, on an emulator: first installation, refused permissions, network cut 20 times, app killed 20 times, full storage, monkey, stops and restarts, backup and restore, every page, built-in update, SD card removed, WebTorrent, quick settings tiles and a 25-minute film; then a 5-hour run with every network and the I2P router on, memory read every 5 minutes |
| Public tracker catalogue | `catalogue-trackers.yml` | every day | reads public lists, tests the trackers, publishes the bundled catalogue |
| Signing key | `cle-signature.yml` | manual, once | creates the app's fixed key in the repository secrets |
| CodeQL | `codeql.yml` | push to `main`, PR to `main`, every Monday | security analysis (Java/Kotlin, actions) |
| PR conflicts | `conflits-pr.yml` | push to `main`, end of each “Verdict des robots”, every 30 min (catch-up), by hand | every PR to `main`, drafts included, that `main` has put in conflict gets a comment (one per conflict, marked with the PR head) listing the files changed on both sides, so the thread following it knows at once; then `veille-blocages.py` also reports, once per case and per head, everything that stops: an identifier of `docs/origines/` added by two open PRs (to the newest one only, which changes its number: `python3 .github/scripts/prochain-identifiant.py XX`), a ready PR that is all green and mergeable but still not merged 45 min after its verdict (3 h if its auto-merge is on), a ready PR without conflict where no check has been running for 30 min and no final verdict, a check queued or running for more than 3 h, a red verdict (except “à retester”); after a verdict, only the PR of that commit is read again, to spare the API rate limit; when the latest `main` build fails, is cancelled or runs for more than 3 h, it opens or adds to the issue “Compilation de main arrêtée” and closes it when `main` is green again; fork PRs are left to the maintainer's review; the robot only reads, comments and keeps its own issue, it never merges, reruns nor resolves anything |
| Dependabot auto-merge | `dependabot-auto.yml` | Dependabot PRs | merge once CI is green: patch versions always (except libtorrent4j), minor except the Android plugin, Kotlin and libtorrent4j, major never (reviewed) |
| Dependencies | `dependances.yml` | push to `main`, PR to `main` | full graph for Dependabot; refusal of an added library carrying a high or critical vulnerability; "a modified library is refused" trial (`essai-empreintes.sh`) |
| Discord | `discord.yml` | end of "Compilation et tests" on `main` (release published), release published by hand, push to `main`, issue opened, every day at 08:15 UTC | release announcements (FR and EN, checksums) and, in the robots channel, merged PRs, new issues, dashboard regressions; no mentions; nothing without the secrets (see [DISCORD.en.md](DISCORD.en.md)) |
| Personal data (PR texts) | `donnees-personnelles-textes.yml` | PR opened, edited or updated | same check on the title, description, branch, commit messages and authors, read through the API (no file of the PR is run) |
| Personal data | `donnees-personnelles.yml` | push to `main`, PR, merge queue, every day | no private name or word (secret `PARTAGE_NOMS_PRIVES`), no personal e-mail address and no "Requested by" line in the files; every day, also re-reads everything already published |
| PR labels | `etiquettes.yml` | PR opened or updated | labels (`bittorrent`, `emule`, `recherche`…) by the files touched (`.github/labeler.yml`), to sort the release changelog |
| Formatting fixes | `forme.yml` | every PR of the repository (never a fork nor Dependabot) | formatting-only patch, posted in a single comment kept up to date: `docs/REGLAGES.md` regenerated, ktlint style (Detekt `--auto-correct`, robot-specific settings in `.github/forme-detekt.yml`) of only the Kotlin lines the PR changes, within the scope of "Qualité du code" (module sources listed in `kotlinSources`, never the Gradle scripts nor third-party), never old findings, and only the hunks that change nothing but the formatting (same code in the same order, hunk by hunk then over the whole file: a moved brace is rejected, and so is a modifier reordering: only imports may change order); the work stream applies it (`git apply forme.patch`), no robot pushes code; outside the verdict, never blocks |
| Fuzzing | `fuzzing.yml` | every Monday, PRs touching `fuzz/` or this robot | Jazzer on eD2k and Kad packets, magnet and ed2k links, search expressions, messaging frames (`PartageFuzzTest.chatFrames`), shared index (`PartageFuzzTest.sharedIndex`), messages read by eMule, Kad, Vuze and I2P (`EmuleFuzzTest`, `BitTorrentFuzzTest`), search answers (`SearchFuzzTest`), .torrent files and imported lists (`ListsFuzzTest`) |
| eMuleAI interoperability | `interop-emuleai.yml` | every Tuesday, PRs touching NAT-T, uTP, the buddy, jed2k's Kad or this test | real eMuleAI 1.6 under Wine: Kad buddy, relayed rendezvous, uTP, full download |
| Interoperability | `interop.yml` | every night, by hand, ready PR touching these tests | real exchanges, on the CI machine, with qBittorrent, Transmission, rTorrent, aria2, WebTorrent, BiglyBT, aMule, eMuleAI, i2psnark and Tribler (its Content Discovery community, and its anonymous tunnels against three real py-ipv8 nodes: circuits, exit, anonymous download); public dashboard, badge, issue when a cell that passed the day before fails |
| Android Lint | `lint.yml` | push to `main`, PR to `main` | permissions, too-recent APIs, leaks, accessibility; an error blocks the merge, a warning does not (PN-33) |
| Public lists | `listes-publiques.yml` | every Monday, by hand, PRs touching the catalogue, its script or this robot (form only) | checks that each list of the catalogue of public lists (RS-100, RS-108) still answers, opens an issue otherwise |
| Source measurements (RS bench) | `mesures-sources.yml` | every Thursday, by hand, ready PR touching the bench tests | variant A against variant B on the real networks (DHT, Kad, eD2k servers), in alternating order; an addition is kept only if it gains at least 10 %; load of a normal client; by hand, bench « tableau »: the torrents, eMule files and searches of `config/mesures-fixes.txt`, always the same, to compare people found and reached, memory and processor before and after a step |
| Update over the top | `mise-a-jour.yml` | end of "Compilation et tests" on `main` when a version is published, by hand, ready PR touching it | OUT-8: on Android 9 and 17 emulators in airplane mode, the published APKs (optimised, signed) of the previous version and of an older one are installed and used (test torrent, eMule identity), then the new version is put over the top: same signature, higher number, list, settings and identity kept, no crash, then a second cold start; calls to GitHub wait for the API rate limit to reset (20 min at most, `gh-patient.sh`); an issue is opened on failure, a separate one when only the choice of versions failed (no run started), and `publier-version.yml` refuses a candidate without this successful run |
| Native engine | `moteur-natif.yml` | called by `build.yml` | building libtorrent and i2pd for 4 targets; SWIG bindings up to date; « Décodeurs » job: FFmpeg, dav1d and their JNI wrappers for the 3 Android targets, in the frozen environment, with the library sizes in the summary |
| Origins and privacy | `origines.yml` | push to `main`, PR, merge queue, by hand; links every Monday | identifiers and dependencies documented (ORIGINES families in `docs/origines/`, in alphabetical order), enforced minimum versions in `PROJETS.md` equal to the build's, no Java function missing from Android 9 in the engines (`verifier-api-android.py`, Android Lint does not read the JVM-only modules), patches, ADRs and protocol extensions documented, English version of every document, internal links valid, settings up to date, nothing private in the documentation, no recursive delete that follows a link or can become "/" (`verifier-suppressions.py`); community files (`verifier-communaute.py`: README, PR template, forms, every robot described here, docs/ index, translation, OpenSSF) |
| Optimised build parity | `parite-optimisee.yml` | push to `main`, ready PR, by hand | optimised build (R8, not debuggable) walked through like a user on Android 9 and 17, then the monkey; also fails on any class, method, field, serialization or JNI error that the app caught without crashing (`erreurs-r8.py`, explained exceptions in `.github/parite-erreurs-connues.txt`); counts for switching the published APK (PF-A15) |
| Performance | `performances.yml` | push to `main`, merge queue, ready PR, every Monday | optimised build (R8) on an Android 16 emulator: start-up profile, cold start with and without profile, smoothness, memory; comparison with `main`, warning beyond 25 %, never blocking; the reference (main) is measured right after on the same emulator (PF-H9): every measure on `main`, only the suspicious ones on a PR and in the merge queue; on Mondays, the reference is the previous Monday's commit, every measure (#368); BitTorrent and eMule speed benches against fake sources, blocking: a drop below `config/vitesse.txt`, confirmed by a second measurement, is refused (VT-M4) |
| Public dashboards and website | `publier-tableaux.yml` | called by interoperability, performance and reproducible build; push to `main` (docs, site); every hour when something changed; by hand | only robot publishing to GitHub Pages: dashboards then project website, publishing blocked if a check fails |
| Publish the final version | `publier-version.yml` | by hand, by the repository owner only | compiles nothing: takes a pre-release already tried (`vX.Y.Z-build.NNNNN`, without "-alpha"), checks its files, digests, signature, attestations, version number, the presence of the optimised build and every robot started by its arrival on `main`, then marks it "Latest"; without the version typed in "confirmer" it is a dry run and nothing is published. A merge while the robots run cancels most of them: leave `main` alone until they end (about 2 hours), or use "Re-run" on the cancelled run; a manual start does not count |
| Code quality | `qualite.yml` | push to `main`, merge queue, ready PR, by hand | Detekt with the ktlint rules (only new issues fail, baseline `config/detekt/baseline.xml`), test coverage by Kover module by module (same parts as the tests, reports merged), 16 KB memory pages of the APK's native libraries |
| Report relay | `relais.yml` | PRs touching `relais/` | Worker tests; deployment on `main` when the secrets exist |
| Bot re-runs | `relance.yml` | end of a bot in its list (build, Android tests, parity, performance, quality, lint, CodeQL, APK audit, fuzzing, CI security, dependencies, Scorecard, origins, personal data, eMuleAI, relay, DHT watch, releases, RS bench) | re-runs only jobs that fell over for an infrastructure failure (lost GitHub machine, network cut, Maven Central saturated, emulator that never boots), twice at most; a real failure (test, build, a tool's finding) is never re-run and stays red; a native stop (glibc messages such as "malloc(): " or "double free", SIGSEGV, SIGABRT, exit codes 132 to 134, 136 and 139, sanitizers, ctest, Rust, JVM crash) is always a real failure, even if the log also shows a network cut; the script copied into the log is not read, and in the emulator's system logs (logcat) only a crash that names the app counts and no failure sign is read (`test_relance_plantages.py`); logs are read by `journal_job` (`.github/scripts/journal-job.sh`), which works with every gh version, including those that refuse a log containing terminal escape sequences |
| Release notes and order | `releases.yml` | PR, merge queue, push to `main` (notes, script), every day, by hand | tests of `releases.py`, dry run; on `main`, puts releases back in order and writes their full FR and EN notes; warns when a new item has no English translation |
| Site pages capture | `releve-sites.yml` | by hand, PRs touching its list or its script | captures once real pages of the public sites to read (one request at a time, three seconds apart, no challenge got round) to write and test the app's readers (RS-151 to RS-156, RS-160); pages in the run's artefact, nothing published |
| Reproducible builds | `reproductibilite.yml` | every Sunday, by hand, end of "Compilation et tests", ready PR touching the build | double build under different conditions compared file by file; each release rebuilt by `scripts/verifier-reproductible.sh` and compared bit for bit; public dashboard; when a dex differs, `diagnostic-dex.py` names the classes that change (dexdump, offsets removed) and compares R8's `mapping.txt` from both passes (#332) |
| Scorecard | `scorecard.yml` | push to `main`, every Monday | repository security practices (OpenSSF) |
| Script tests | `scripts-python.yml` | push and PR touching `.github/scripts/`, the reproducible build, the Python extensions, the workflows or the site | Python tests of the scripts of the dashboards, the site, the showcase, the same JDK in every workflow, the Python extensions |
| CI security | `securite-ci.yml` | push to `main`, PR, merge queue, every Monday, by hand | actionlint (errors in the workflows and their shell scripts), zizmor (workflow vulnerabilities), Gitleaks (secrets written by mistake, history included) |
| Project website | `site.yml` | PRs touching `docs/`, `site/`, the generator or its checks | site built as online, checks (links, CSP, languages, weight, privacy, personal data), light, dark and mobile screenshots; nothing is published (see [SITE.en.md](SITE.en.md)) |
| Public sites | `sites-publics.yml` | every Monday, by hand, PRs touching its script or this robot (tests only) | tries each public search site of Prowlarr's list (three requests at most), publishes sites-publics.json on the donnees-sites branch (advised sites, fake copies, RS-159, RS-162, RS-164), opens an issue if an advised site dies; gives the share of site texts in French and those of public sites still missing one (RS-206, RS-207) |
| Tests on Android | `tests-android.yml` | push to `main`, merge queue, ready PR (draft: skipped), by hand | app installed and driven on Android 9 (API 28) and 17 (API 37) emulators in airplane mode, phone set to French (`attendre-android.sh`): tabs, rotation, links from another app, main screen leak, monkey (thousands of random gestures), light and dark screenshots (TestStorage); stalled run: `etape-bloquee.py` says whether installation, launch or the tests were waiting, Gradle stacks in the artifact; installation lost by adb (the machine waits on "adb install", the emulator installs nothing): adb restarted and a second run, a warning if it passes (#401) |
| Flaky tests reported | `tests-instables.yml` | end of every robot that runs the net-bittorrent or net-ed2k tests (build, quality, performance, interoperability, eMuleAI, RS bench), on main, at night and in the merge queue; on a PR, the final verdict (`verdict.yml`) does this reporting | comment on the ticket of each known flaky test that relapsed (see "Known flaky tests"), ticket reopened if it was closed |
| Media database watch | `veille-bases-medias.yml` | every night, by hand, PR touching work search | each keyless database (TVmaze, AniList, Kitsu, Jikan, MusicBrainz, Open Library, Wikidata…) really queried and its answer read by the app's code; one issue at a time, closed when everything answers |
| DHT bootstrap node watch | `veille-dht-amorcage.yml` | every Monday, merge queue, by hand, PR touching the list or the script | each DHT bootstrap node (`BtSettings.DHT_ROUTERS`) resolved and pinged (BEP 5); issue when a node no longer answers; on a PR, offline self-test only |
| I2P reseed watch | `veille-i2p-reamorcage.yml` | every Tuesday, merge queue, by hand, PR touching the robot, its script or the i2pd version | i2pd's reseed list (pinned version) compared with the official I2P client's, each server tried as a router would (IP-9); issue when a server of the official client missing from i2pd answers; on a PR, offline self-test only |
| Tracker lists watch | `veille-listes-trackers.yml` | every Wednesday; self-test on PRs touching this robot | searches GitHub for public tracker lists the catalogue does not read (BD-20), counts per list the trackers the catalogue lacks and those that answer (UDP connect, HTTP announce withdrawn at once, never to a private address; at most 200 probes and 12 min), drops outright a list that holds private trackers without copying its addresses; "ci" issue only when a list brings live trackers, adding it stays reviewed |
| Native engine watch | `veille-natif.yml` | every day | issue when libtorrent, Boost, OpenSSL, SWIG, the NDK, i2pd or UnRAR has a new version, when libtorrent4j has new commits, when a Docker image of the robots and tests (MobSF, eMuleAI, actionlint, Gitleaks) has a new version, when the player decoders (FFmpeg, dav1d, cpu_features), the tunnel engine (ipv8-rust-tunnels), Rust, rustup, or the Tribler or BiglyBT of the interop tests has a new version, when the Media3 decoders drift from the app, when the JDK of the frozen environment is older than the CI's, or when the RustSec database flags a package of `native/tunnels/Cargo.lock` (vulnerability or unmaintained package; `audit_rustsec.py`), when a Rust crate we choose (`native/tunnels/Cargo.toml`, `native/bencode/Cargo.toml`) has a new version (`veille_caisses.py`), or when Rust differs between `rust-toolchain.toml` and the frozen environment |
| Networks watch | `veille-reseaux.yml` | every Monday; self-test on PRs touching this robot | report in a single open "ci" issue (RS-39), read-only at a client's pace: estimated DHT size and share of announced IPv6 nodes (BEP 32), WebSocket handshake of each WebTorrent tracker of the app and those of the community list it lacks, Tribler's latest release, published BEPs missing from `.github/veille/beps-connus.txt`, answer of the app's STUN server and its fallbacks (BD-7); on the first Monday of the month, MagnetDB's published files compared with `.github/veille/magnetdb-connu.txt` (RS-106) |
| Android SDK watch | `veille-sdk.yml` | every day | issue when a newer Android platform is published, when the RAR extension's NDK or CMake has a newer version, or when an LTS JDK newer than the CI's comes out |
| eMule sources watch | `veille-sources-emule.yml` | every Monday | issue when a server list, a nodes.dat or the IP filter stops answering |
| Private trackers watch | `veille-trackers-prives.yml` | every Monday | issue (counts only) when Prowlarr's list of private trackers changed |
| Robots verdict | `verdict.yml` | end of every robot of a PR or of the merge queue | single status "Tous les robots": green only when every robot of the commit is green, heavy tests included; re-reads the run list until the API shows the robot that triggered it as finished (five reads at most, otherwise a visible failure and no status set); on the repository's API rate limit (1,000 calls an hour for all robots), waits for it to reset instead of failing (15 min at most); waits for `relance.yml` to decide before declaring a failure (only for a "failure", the only conclusion `relance.yml` re-runs: a cancelled run is a failure at once, without holding a machine for 10 min; unless it was cancelled before running any step and a run of the same robot on the same commit, started no earlier, succeeded: two events in the same second, the first one in being cancelled by the concurrency group, PR 310; never for a heavy robot, never by an older success, never for a run stopped midway); the end of a robot skipped entirely (draft) does not start a verdict. A PR whose "Qualité du code" ran before a change of the Detekt rules on main (`config/detekt/`, version in `libs.versions.toml`) becomes "à retester" (to test again) and gets a comment saying to bring main in; a push to main changing these rules reviews every open PR. On a PR it also keeps a single "Robots en échec" (failing robots) comment up to date (`resume-echecs.py`): every red robot and job, its first error lines and annotations, then "Tous les robots sont verts" (all robots green) once fixed (the last summary stays folded below); "à retester" leaves this summary as it is. Every robot that runs on a PR must be listed under `workflow_run.workflows` of `verdict.yml`, otherwise its end does not recompute the verdict (checked by `test_verdict.py`). If a verdict stays pending while everything is green: rerun the latest "Verdict des robots" run of the head, which reruns no test |
| Website showcase | `vitrine.yml` | the 1st of each month, by hand, PRs touching the showcase | light and dark app screenshots and tour video on an Android 17 emulator, scaled down, compressed, FR and EN subtitles, checked (weight, formats); kept in the `tableaux` branch, then site published again; nothing is published from a PR (see [SITE.en.md](SITE.en.md#showcase-screenshots-and-video)) |

### Before a merge

A PR merges when the "Tous les robots" status is green on its head and its review is addressed.
GitHub's merge queue is not active: GitHub keeps it for repositories owned by an organisation, and
this one is personal. The workflows keep their `merge_group` trigger, which has no effect today, for
the day it becomes possible; "merge queue" in the table above refers to that trigger.

As a result, a PR is tested against `main` as it was at its last push. Every robot of `main`
therefore runs again after each merge, and a final version is accepted only when they are green on
its own commit (`publier-version.yml`).

A PR from a fork has none of the repository's secrets. The maintainer reviews all of its code before
merging it, never through auto-merge.

### Known flaky tests

The test-retry plugin reruns a failing test (at most twice, for diagnosis). A test that only passes
on a rerun is an intermittent failure: the test task fails, as before. One exception, so that
every PR is no longer blocked on a defect that is already tracked:

- a test listed in `config/tests-instables.txt`, with the ticket that tracks its cause, that fails
  **once** and then passes on its single rerun does not fail the task;
- this relapse is always reported, whatever the robot: a message in the Gradle log, a
  "Test instable connu" annotation on the job and the PR (one per test task), then a comment on the
  ticket by `tests-instables.yml`, or, on a PR, by the verdict job, with no extra machine (the run
  that triggered it, then every run of the commit at the final verdict) (once per job; the ticket is reopened if it was closed; nothing
  runs after a robot that was skipped entirely, since it ran no test). For a PR
  from a fork, the annotation stays, without a comment or reopening the ticket. GitHub keeps only
  10 warnings per step: a job that reaches them fails the reporting, so that a lost relapse shows. So as not to reach
  it for no reason, the Performances comparison (`comparer-mesures.py`) gives one annotation per gap
  up to 5 gaps; beyond that, 4 single annotations and a fifth one that quotes all the others (all of
  them also stay in the summary table). Likewise, `r8-retrait.py` (job « Version optimisée (R8) »)
  gives a single annotation: that of the class, or one that quotes all the classes.
  The robots' Python tests run inside `sans-commandes.sh`: the « ::warning:: » and « ::error:: »
  lines they print to check the scripts never become real annotations (checked by
  `test_sans_commandes.py`).
  A PR of the repository can print such an annotation itself: at worst one comment too many on a
  ticket of main's list, never a test acceptance;
- two failures before passing, a test that is not listed, a failure of a lifecycle method
  (`@BeforeClass`…) caught up by the rerun of the class, or an unreadable JUnit report: the task
  fails, as before.

The check runs at the end of each test task through `.github/scripts/tests-instables.py`
(called by the root `build.gradle.kts`) from the JUnit reports, which must stay enabled and split
by attempt (`mergeReruns` refused). Without `python3` on the machine (on Windows it is often called
`python`: strict mode too) or without the script, nothing changes: every test that only passes on
a rerun fails the task. A test name with a space (Kotlin function in backticks) cannot be listed:
it stays strict. A line is removed from the
list as soon as the cause is fixed: the test becomes strict again. Listing a test requires an open
ticket that looks for the cause, never a reason such as "flaky".

### Tests in parts

Measured on 2 Jan. 2027 over 7 ready PRs: the full check took about 1 h 30, 76 min of which was a
single step of "Build and tests". The eD2k tests against aMule (42 min) and then the BitTorrent
tests (31 min) ran one after the other there, on purpose: aMule stalls when the machine is loaded.
"Test coverage" ran the same tests again in the same order (73 to 78 min).

Since then these two modules run in parts, each alone on its own machine: 3 parts for `net-ed2k`,
2 for `net-bittorrent` (jobs `tests-parties` in `build.yml` and `couverture-parties` in
`qualite.yml`). Nothing is removed or lightened:

- `-Ppartie=:module:i/n` (`build.gradle.kts`) keeps, in that module, only the test classes whose
  outer class name falls in part `i` (CRC32 of the name, remainder of the division by `n`). Each
  class falls in exactly one part, always the same; its inner classes follow it. Each part writes
  `build/parties/<task>.txt`: classes seen (`=`) and kept (`+`).
- `.github/scripts/verifier-parties.py` (jobs "Tests en parties, complets" and "Couverture des
  tests") fails if a part is missing or failed, if the parts did not see the same classes, or if a
  class did not run exactly once.
- `.github/scripts/tests/test_parties_workflows.py` rejects a part forgotten in a matrix, a
  different `--attendus`, or a module in parts still run by the job for the other modules.
- Every part has the same environment as the build job (`.github/actions/env-tests`: NDK, aMule,
  socket buffers, i2psnark, BiglyBT, qbittorrent-api).
- Coverage: each part uploads its Kover binary reports; `fusion-couverture.py` merges them with
  `kover-cli` (same version as the plugin, checksum verified), then the report is built without
  running the tests again, with the project's Kover settings.
- The `main` release also waits for "Tests en parties, complets".

Adding a part: one line in both matrices and the number in both `--attendus`; the robots' test
checks that everything matches.

### Heavy robots only on ready PRs

Maintainer's choice (22 Dec 2026): on a **draft** PR only the light robots run (origins,
confidentiality, Android Lint, Python scripts, CI security, site…). The heavy robots skip all their
jobs: Compilation et tests, Tests sur Android, Qualité du code, Performances, CodeQL, Parité de la
version optimisée, Interopérabilité, Interopérabilité eMuleAI, Compilations reproductibles, Mesures
des sources (banc RS), Audit de l'APK, Fuzzing. They start when the PR becomes **ready** (`ready_for_review`), then on
every new commit, as before. The exact list is read from the workflows: a robot is heavy when its
jobs carry the guard `github.event_name != 'pull_request' || !github.event.pull_request.draft` (a
test checks that every job has one and that the robot listens to `ready_for_review`).

Nothing is lost before a merge: "Tous les robots" stays **pending** ("PR en brouillon : robots
lourds lancés au passage en prête") while the PR is a draft, even when everything else is green.
Once the PR is ready, a "skipped" run of a heavy robot from the draft era does not count as green:
the verdict waits for its new full run. An unreadable draft state also leaves the verdict pending,
never green. The merge queue, pushes to main and scheduled runs are not affected. For a thread:
check locally while drafting (`python3 scripts/verifier-local.py`), then mark the PR ready for the
full suite.

Two cases stay pending without clearing on their own. (1) A branch opened before this change keeps
its old workflows, which do not listen to `ready_for_review`: marking it ready restarts nothing;
bring main into the branch (or push a commit) before or after. (2) Re-running a "skipped" run by
hand does nothing: the re-run replays the original event, where the PR was a draft, and skips
again; mark the PR draft then ready again, or push a commit.

A commit pushed while drafting just before marking the PR ready (PR 216: 4 s apart) creates, for
the same commit and sometimes in the same second, a skipped run and a real one. The heavy robots
therefore put a draft PR in a separate concurrency group (suffix `brouillon` / `pret`): a skipped
run never cancels the run of a ready PR, and a ready PR still cancels its own stale run (once
back to draft, its running run finishes or is cancelled at the next ready: machine time only,
never a false green). The
verdict ranks a skipped run after any real run of the same robot, then by date and, for the same
date, by run number. On a PR opened before this fix the workaround still holds: mark it draft, then
ready again.

Every robot that runs on PRs cancels its previous run of the same PR when a new commit arrives, so
that it does not hold a machine of the queue for a stale head. A nightly (scheduled) run is never
cancelled by a push to main: it has its own group. The test
`.github/scripts/tests/test_concurrence_pr.py` fails if a PR robot lacks this cancellation, or if a
push to main can cancel a nightly run.

The main build (`build.yml`) is never cancelled by a later merge: it runs until its release is
published. Merges that arrive meanwhile wait, and GitHub keeps only the most recent one pending,
which builds everything at once. Build numbers and the order of releases stay increasing (except when an old main run is re-run by hand: it keeps its old number).
The same test checks this setting.

### Verdict "pending" after the last robot has finished

"Tous les robots" is recomputed at the end of each robot, but that computation is itself a job that
waits for a free machine. The account has 40 machines in total for the repository (38 jobs at once measured on 24 Dec 2026): when the
queue is full (64 runs waiting on 22 Dec 2026), the last computation waits its turn like the others,
from a few minutes to over half an hour (17 min for PR 161). The status then still shows the
previous state ("1 robot(s) en cours : …") although that robot has finished. Nothing is lost: the
waiting computation reads the state when it starts and sets the right verdict. Rerunning a robot to
"unblock" it only adds jobs to the queue; just wait.

### Stuck test: stacks and the known libtorrent hang

The unit tests of `build.yml` and `qualite.yml` run through `.github/scripts/veille-tests.sh`.
After 85 min, then every 10 min, it writes the Java (`jstack`) and native (`gdb`) stacks of every
test process to the log. This freezes the tests for about ten seconds, so the delay must stay
above the normal duration (62 to 68 min) and be raised if that grows. Native stacks are readable (libtorrent functions
and lines) thanks to the symbols of the native engine's `symboles-linux-x86_64` artifact, found
by their build ID.

Only one case is stopped earlier: a test thread stuck for 10 min while closing a libtorrent
session (`delete_session`), a known hang whose cause is tracked in
[issue #112](https://github.com/Lillite/Partage-P2P-Android/issues/112). Its stacks are written,
the error is reported (log, annotation, job summary), then the test process is stopped: the job
fails right away instead of hanging until its 90 min timeout. Nothing is hidden or silently
retried; a normal close takes under a second. Before the process is stopped, gdb also reads,
without running anything in the process, the internal state of each session
(`.github/scripts/etat-libtorrent.py`): remaining uTP sockets (state, write-stalled, still
attached), "undead" peers, tracker requests and UDP sockets waiting to become writable, that is
everything libtorrent waits for before its shutdown completes. It finally lists the Asio work
still pending on each session's context: every socket operation (with its descriptor's target
in `/proc`), every timer and every ready handler, named by the exact operation type, then the
work without an operation (guards of disk threads and of peer connections still alive). The
network thread only stops once this list is empty.
This state is read on gdb's first attach, before the stacks: attaching a debugger interrupts the
system calls in progress and once was enough to unblock the close (the network thread was only
waiting for a wake-up). If the close completes within the next 20 s, the test process is not
stopped and the tests go on, but the step still fails, with that finding. Likewise, a close seen
on two checks in a row (a minute or more) that then completes is reported as an error: a
periodic check may have unblocked it.

### Documentation checks (run before a PR)

```sh
python3 -m unittest discover -s .github/scripts -p "test_*.py"
python3 .github/scripts/verifier-origines.py
python3 .github/scripts/verifier-confidentialite.py
python3 .github/scripts/reglages.py            # --ecrire to regenerate docs/REGLAGES.md
python3 .github/scripts/verifier-api-android.py
python3 .github/scripts/textes-en-dur.py       # --detail for the list, --ecrire to lower the ratchet
```

The "no hard-coded text" robot (LG-10) counts, file by file, the screen texts still hard-coded
in `app/src/main/kotlin` and compares them with `config/textes-en-dur.txt`. A text added in the
code makes it fail: it goes in `res/values*/strings_<zone>.xml` and is shown through `appText` or
`stringResource`. The ratchet only goes down.

The privacy check also refuses the person names listed in the `PARTAGE_NOMS_PRIVES` variable
(optional repository secret in CI); these names are never written in the repository, not even as
hashes, since a hashed name is recovered by dictionary.

### Reading a full diagnostic from the app

`lire-journal.py` reads a diagnostic created by the app (`.txt` or `.txt.gz`, even one gigabyte) and
sorts what it finds: crashes and stops, memory, slowness, disconnections, operations that never end,
battery and storage, errors, repetitions. It runs on the computer and sends nothing.

```bash
python3 -I .github/scripts/lire-journal.py diagnostic.txt.gz --resume summary.json > report.md
python3 -I .github/scripts/lire-journal.py new.txt.gz --avant summary.json        # new, rising, gone
python3 -I .github/scripts/lire-journal.py diagnostic.txt.gz --depuis-build 2699  # before and after a build
```

Names, sites and addresses are masked as well as possible. The report and the summary still describe
one person's usage: they never go into the repository, a PR or an issue. The tests only use made-up
logs. The script cannot see what the app does not write: a cause, a wrong display.

### Library checksums

`gradle/verification-metadata.xml` holds the SHA-256 checksum of each library and plugin Gradle
downloads; a file missing from the list, or different, stops the build ("Dependency verification
failed"). After a version change, run `scripts/empreintes.sh` (`rapide` is enough except
for the Android plugin, Detekt and Kover, which download their tools on the way), read the added lines and put them in the same PR. On a Dependabot PR that touches Gradle,
`dependances.yml` prepares the file and attaches it as an artifact (`empreintes-gradle`): it then only
has to be pushed to the PR's branch, which merges as before.

### Dependabot

`.github/dependabot.yml`: Gradle dependencies and GitHub actions every day (3-day cooldown, security updates at once). Native
components (libtorrent, Boost, OpenSSL, i2pd, NDK, SWIG, UnRAR, decoders, Rust and its packages) are invisible to Dependabot: the
native engine watch follows them. Dependabot also follows Playwright for the site captures and the web interface tests, and
the JDK fixes of the frozen environment (`reproductible/Dockerfile`, never merged on their own); moving to another JDK goes through an issue from the
watch, since it changes the published APK. The Python packages of the Tribler tests stay pinned to the tested Tribler.
