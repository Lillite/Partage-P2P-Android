# ADR 0003: Start from jed2k for the eD2k and Kad engine

*Version française : [0003-partir-de-jed2k-pour-le-moteur-ed2k-et-kad.md](0003-partir-de-jed2k-pour-le-moteur-ed2k-et-kad.md).*

- Date: 8 Dec. 2026
- Status: accepted

## Context

There is no maintained eD2k/Kad library in Java or Kotlin. aMule and eMule are written in C++ and tied to their user interface (wxWidgets, MFC). jed2k (Andrey Pavlov, Apache-2.0) is a pure-Java eD2k and Kad engine that runs on Android.

## Decision

Vendor jed2k into `third-party/jed2k` (commit `bc10ef8a7c966ccde1590a1077b32f01ac94122a`) and evolve it freely, with the logic specific to Partage P2P living in `net-ed2k` (Kotlin). Interoperability is checked in CI against real clients (aMule 2.3.3, eMuleAI 1.6).

## Consequences

- A fully modifiable engine: obfuscation, AICH, credits, official upload queue, source exchange, complete Kad 2, eMuleAI NAT-T, Partage P2P extensions.
- No more updates from upstream (a project with little activity): we own its maintenance.
- The Apache-2.0 licence is compatible with the app's GPL-3.0.

## Rejected options

- Porting aMule natively through JNI: a huge C++ surface, user interface mixed with the engine, a heavy Android build.
- Writing an engine from scratch: months of work to get back what jed2k already does.

## References

`third-party/jed2k/`, `net-ed2k/`, [PROJETS.md](../PROJETS.md) ([reader's guide](../PROJETS.en.md)).
