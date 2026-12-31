# Reproducible builds

*Version française : [REPRODUCTIBLE.md](REPRODUCTIBLE.md).*

Anyone can rebuild a published Partage P2P APK and get **the same bytes**, signature aside. It proves that the APK really comes from the public code, with nothing added.

## Check it yourself (one command)

You need Linux (or WSL2, or macOS with Docker), Docker, git, curl, python3 and unzip, about 25 GB of disk and 1 to 3 hours (the native engine is rebuilt for the three processor families).

```sh
git clone https://github.com/Lillite/Partage-P2P-Android
cd Partage-P2P-Android
scripts/verifier-reproductible.sh v1.0.0-alpha1-build.00500   # the tag of a release
```

The script downloads the release and its **reproduction kit** (`PartageP2P-<tag>-reproduction.zip`), checks out the exact code of the commit, rebuilds everything in that commit's pinned environment, then compares each APK in two ways:

1. `.github/scripts/comparer-apk.py`: entry by entry (order, names, compression, dates, alignment, content), signature excluded, every difference named;
2. [`apksigcopier compare`](https://github.com/obfusk/apksigcopier): the published signature is copied onto the rebuilt APK, then `apksigner` verifies the result. If it passes, both APKs are identical bit for bit apart from the signature.

It prints `REPRODUCTIBLE` (exit code 0) or the differences (exit code 1). If they differ, `diffoscope` gives the details.

## What is pinned

| Item | How |
|---|---|
| JDK | Temurin version 25.0.5.1+2, Docker image pinned by digest (`reproductible/Dockerfile`) |
| Ubuntu packages | frozen at a date through snapshot.ubuntu.com (each file retried up to 10 times) |
| Android command-line tools | fixed version, checked by sha256 |
| Gradle | wrapper version, distribution checked by its sha256 |
| Java/Kotlin libraries | exact versions from `gradle/libs.versions.toml` |
| Android tools | NDK, CMake: the project's exact versions, installed in the environment; platform and build-tools fixed by AGP |
| Native engine (libtorrent, Boost, OpenSSL, i2pd) | sources checked by sha256 or commit (`native/versions.properties`), NDK r30 checked by sha256, paths erased (`-ffile-prefix-map`), fixed date (`source_date_epoch`), UTC time zone, C locale |
| Player decoders (FFmpeg, dav1d, cpu_features, Media3 JNI wrappers) | `native/build-decodeurs.sh` in the same environment: checked commits (`native/decodeurs/versions.properties`), same NDK, same erased paths, same fixed date; Meson and NASM come from the frozen Ubuntu packages |
| Repository path | always mounted on `/src` in the environment: the machine's folder does not matter |
| Order of the files in a folder | always sorted by name in the environment (`reproductible/tri-dossiers.c`, loaded through `LD_PRELOAD`: the JDK, so Gradle, AGP and R8, as well as Python, Rust, CMake, make and ls): the order returned by the file system changes from one machine to another, and the R8 rules of a single library then arrived in another order (#332) |

The CI publishes its APKs from this same environment (`reproductible/compiler.sh`, called by `build.yml` and `moteur-natif.yml`).

## What comes from the kit

A few inputs change from one build to the next and are therefore published with every release, in the kit: the build number (versionCode), the bug-report relay address, the day's public tracker catalogue, the day's `server.met` and `nodes.dat`, and the optimized build's startup profile (`baseline-prof.txt`, `startup-prof.txt`, produced by the main measurements). The kit manifest also gives the sha256 of the APKs before they are signed with the app's key (those of the published APKs are on the release page), of the native libraries and of every input. The verification script only accepts those five input files from the kit, each with the sha256 recorded in the manifest, and never runs anything that comes from the release: it compares with its own scripts. It exits with 0 if everything is identical, 1 if an APK differs (by either comparison), 2 on a technical error (network, build, no recognised APK).

Since the PF switch (PF-A15), the APK published under the usual names is the optimized (R8) build, and the debug APK is published next to it as “-debug.apk”. Both are built in the frozen environment and rebuilt bit for bit by `scripts/verifier-reproductible.sh`; the startup profile that goes into the optimized build is part of the kit. A release from before the switch (no “-release” APK in its kit) is checked as before, with the debug APK under the usual names.

## Automatic checks

`.github/workflows/reproductibilite.yml`:

- after every release, it rebuilds it with `scripts/verifier-reproductible.sh` and compares it (result in the [public dashboard](https://lillite.github.io/Partage-P2P-Android/reproductible/) and the README badge, issue if it is not reproducible). When the optimized build differs, the log names the dex classes that change and compares the short names chosen by R8 with the published build's `mapping.txt` when available (artifact kept 90 days; the script's `--mapping-publie` option; issue #366). This diagnostic does not change the verdict;
- every week and on PRs that touch the build, it builds everything twice (Ubuntu 24.04 then 26.04, another folder, another user, another permission mask, 2 cores instead of all) and compares every file;
- it checks the Gradle distribution's sha256.

## Known limits

- Releases published before this was set up (without a reproduction kit) cannot be verified.
- The Android platform and build-tools are chosen by AGP at their exact version; Google does not republish a revision already published, but this is not checked by a sum.

## F-Droid

This work is the basis for publishing on F-Droid with **our** signature (F-Droid's « reproducible builds »): F-Droid rebuilds, compares with our signed APK and publishes ours if it is identical. Metadata to provide:

- `Binaries: https://github.com/Lillite/Partage-P2P-Android/releases/download/v%v/PartageP2P-v%v-universal.apk`
- `AllowedAPKSigningKeys: 5012b4b564f33967b6c95bf48a1a2330c26532cdedd60b42667714d6d2eb2cc1` (SHA-256 fingerprint of our certificate)
- the kit's inputs (build number, catalogue, eMule lists) to pin in the F-Droid recipe; the built-in updater is switched off with `-PsansMiseAJour`.
