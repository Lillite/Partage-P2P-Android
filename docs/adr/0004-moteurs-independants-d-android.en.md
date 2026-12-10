# ADR 0004: Engines independent of Android

*Version française : [0004-moteurs-independants-d-android.md](0004-moteurs-independants-d-android.md).*

- Date: 9 Dec. 2026
- Status: accepted

## Context

A desktop version (Windows, macOS, Linux) is planned once the current work is finished, using Compose Multiplatform. If the engines depend on Android, they will have to be rewritten.

## Decision

The code of the `core`, `search`, `net-ed2k`, `net-bittorrent` and `net-i2p` modules imports no Android API. `core`, `search` and `net-i2p` are pure JVM modules; `net-ed2k` and `net-bittorrent` are still built as Android libraries (packaging, Android coroutines) but without a single `import android.*`: moving them to pure JVM is part of the desktop port. Everything specific to Android (services, notifications, SAF, keystore, widgets) stays in `app`. When there is a conflict, the phone wins: `app` may do anything without restriction.

## Consequences

- Engine tests run on the JVM, without an emulator, against the `linux-x86_64` native library.
- The engines receive what they need from Android code through interfaces (folders, available network, keystore).
- An architecture check (the `architecture` module, Konsist, planned with the quality robots) will enforce the rule.

## Rejected options

- Engines inside `app`: simpler at first, but a complete rewrite for the desktop version.
- Kotlin Multiplatform right away: an immediate cost with no benefit while only the Android version exists.

## References

`settings.gradle.kts`, [ARCHITECTURE.en.md](../ARCHITECTURE.en.md).
