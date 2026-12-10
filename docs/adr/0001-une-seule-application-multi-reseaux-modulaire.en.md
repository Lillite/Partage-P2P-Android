# ADR 0001: A single modular multi-network application

*Version française : [0001-une-seule-application-multi-reseaux-modulaire.md](0001-une-seule-application-multi-reseaux-modulaire.md).*

- Date: 8 Dec. 2026
- Status: accepted

## Context

The project targets several peer-to-peer networks (eD2k and Kad, BitTorrent, I2P, then others). One application per network would multiply background services, notifications, battery settings and searches that have to be started separately.

## Decision

A single application, split into Gradle modules: one module per network (`net-ed2k`, `net-bittorrent`, `net-i2p`), a search module (`search`), a shared base (`core`) and the Android application (`app`). Search, the transfer queue, notifications and settings are shared; each network can be switched off.

## Consequences

- One foreground service, one persistent notification, one wake lock.
- Unified search: a result carries the badge of the network that returned it.
- Adding a network = adding a `net-*` module and wiring it into `app` (`Engines.kt`).
- The APK contains every native engine (libtorrent, i2pd) even when a network is switched off.

## Rejected options

- One application per network: duplicated services and settings, no shared search.
- A single generic engine for every network: the protocols are too different (identity, credits, queues).

## References

`settings.gradle.kts`, `app/src/main/kotlin/fr/lillite/partage/Engines.kt`, [ARCHITECTURE.en.md](../ARCHITECTURE.en.md).
