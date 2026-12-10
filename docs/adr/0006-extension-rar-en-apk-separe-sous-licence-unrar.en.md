# ADR 0006: RAR extension as a separate APK under the UnRAR licence

*Version française : [0006-extension-rar-en-apk-separe-sous-licence-unrar.md](0006-extension-rar-en-apk-separe-sous-licence-unrar.md).*

- Date: 9 Dec. 2026
- Status: accepted

## Context

Opening encrypted RAR archives requires UnRAR (RARLAB), whose licence forbids using it to recreate a RAR compressor and is not compatible with the GPL-3.0. junrar has the same licence problem. libarchive (BSD) reads RAR4 and RAR5 without encryption.

## Decision

A separate extension (`extension-rar`, its own APK) contains UnRAR, downloaded at build time from rarlab.com and checked against a SHA-256 checksum. Our code for the extension and its contract are under Apache-2.0, no line of the app is copied into it, and `:app` has no Gradle dependency on it. It is signed with the app's key (signature permission); the app creates every file (path safeguards), the extension only writes the content; the password is wiped after use and never logged.

## Consequences

- The app stays entirely under GPL-3.0.
- The extension is never published on F-Droid; it is installed from the GitHub releases, signature checked.
- A robot reports every new UnRAR release.

## Rejected options

- Linking UnRAR or junrar into the app: incompatible with the GPL-3.0.
- Giving up on encrypted RAR archives.

## References

`extension-rar/README.md`, `extension-rar/src/main/cpp/unrar-source.cmake`.
