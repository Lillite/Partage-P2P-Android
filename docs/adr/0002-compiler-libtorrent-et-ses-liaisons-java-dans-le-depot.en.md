# ADR 0002: Build libtorrent and its Java bindings in the repository

*Version française : [0002-compiler-libtorrent-et-ses-liaisons-java-dans-le-depot.md](0002-compiler-libtorrent-et-ses-liaisons-java-dans-le-depot.md).*

- Date: 8-9 Dec. 2026
- Status: accepted

## Context

The libtorrent4j packages published on Maven Central stayed on a libtorrent snapshot older than 2.1.0: no multi-threaded `pread` disk reads, none of the security fixes of releases 2.1.1 to 2.1.3, and no way to patch the engine.

## Decision

Build libtorrent 2.1.3 (with Boost, OpenSSL and libdatachannel) for the four targets (`native/build-native.sh`), regenerate the libtorrent4j Java bindings with SWIG in `third-party/libtorrent4j`, and apply our patches (`native/patches/libtorrent`). Versions and checksums are pinned in `native/versions.properties`.

## Consequences

- An up-to-date engine that we can patch: seven in-house patches (see [CORRECTIFS.en.md](../CORRECTIFS.en.md)).
- A long native build, cached by CI (`moteur-natif.yml`); a weekly robot reports new releases (`veille-natif.yml`).
- The SWIG bindings must be regenerated on every upgrade; a CI job checks that they match.

## Rejected options

- The libtorrent4j packages from Maven Central: old engine, cannot be patched.
- Another engine (anacrolix/torrent in Go, rqbit in Rust): less complete than libtorrent (v2, hybrid torrents, WebTorrent, I2P, smart ban); see "Moteurs BitTorrent étudiés" (BitTorrent engines studied) in [ORIGINES.md](../ORIGINES.md) ([reader's guide](../ORIGINES.en.md)).

## References

`native/README.md`, `native/versions.properties`, `.github/workflows/moteur-natif.yml`.
