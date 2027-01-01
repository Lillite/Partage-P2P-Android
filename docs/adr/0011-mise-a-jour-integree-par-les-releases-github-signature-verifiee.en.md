# ADR 0011: Built-in updates from GitHub releases, signature checked

*Version française : [0011-mise-a-jour-integree-par-les-releases-github-signature-verifiee.md](0011-mise-a-jour-integree-par-les-releases-github-signature-verifiee.md).*

- Date: 9 Dec. 2026
- Status: accepted

## Context

Outside app stores, users must be able to update the app without any risk of installing a tampered APK.

## Decision

The app reads the repository's public releases, downloads the APK for the phone's architecture, checks that it is signed with the same key as the installed app and checks its checksum, then installs it with `PackageInstaller` (with no user action on Android 12 and later when the app is the installer). Automatic checking is optional, pre-releases are opt-in, release notes are shown. Can be disabled at build time for F-Droid.

## Consequences

- One fixed signing key for every version (`cle-signature.yml`).
- The key is only read by a separate signing job; without a published checksum, installing needs the user's explicit agreement.
- The check is on the signing key, not on GitHub's TLS certificate (no pinning, which would break updates whenever the certificates are renewed).

## Rejected options

- No built-in updates: users would have to watch the releases themselves.
- Third-party store only: publication delays, and F-Droid builds the app itself with its own key.

## References

`app/…/update/Updater.kt`, `.github/workflows/build.yml`.
