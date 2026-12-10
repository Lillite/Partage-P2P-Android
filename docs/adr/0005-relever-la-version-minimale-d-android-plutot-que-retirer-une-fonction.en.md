# ADR 0005: Raise the minimum Android version rather than remove a feature

*Version française : [0005-relever-la-version-minimale-d-android-plutot-que-retirer-une-fonction.md](0005-relever-la-version-minimale-d-android-plutot-que-retirer-une-fonction.md).*

- Date: 9 Dec. 2026
- Status: accepted; implemented with PR 24

## Context

Emulator tests showed that libtorrent4j crashes on Android 8 and that some Java APIs we use (for example `URLDecoder.decode(String, Charset)`, missing before API 33) are not available everywhere.

## Decision

Rule: if compatibility with an old Android version forces us to remove a feature or degrades the app, we raise `minSdk` rather than sacrifice anything. Application: `minSdk` goes from 26 (Android 8) to 28 (Android 9) with the quality-robots pull request (PR 24, being merged as of 10 Dec. 2026). Calls missing from the versions still supported are replaced (fix in `Links.kt`).

## Consequences

- Once PR 24 is merged, Android 8 and older are no longer supported.
- From this `minSdk` on, AGP stores dex code uncompressed: the APK grows (+51 MB measured) but the installed size is smaller and installation is faster; kept.
- Once PR 24 is merged, emulator tests will cover API 28 and the most recent API.

## Rejected options

- Keeping Android 8 by removing or degrading the affected features.

## References

Gradle configuration files (`minSdk`), [ROBOTS.en.md](../ROBOTS.en.md).
