# ADR 0007: Bug reports through a relay, without a third-party service

*Version française : [0007-rapports-de-bug-par-un-relais-sans-service-tiers.md](0007-rapports-de-bug-par-un-relais-sans-service-tiers.md).*

- Date: 9 Dec. 2026
- Status: accepted

## Context

The maintainer wants to receive crash logs from every user, including users without a GitHub account, with no token inside the APK and no third-party telemetry service.

## Decision

A Cloudflare Worker relay (`relais/`) receives a scrubbed report and opens a « rapport-auto » issue; the GitHub token stays on the relay side. Anti-abuse limits, de-duplication by crash signature, nothing is stored. Every submission asks for the user's consent after a preview; scrubbing (`ReportScrubber`) removes keys, passkeys, passwords, IP addresses, file names, hashes, nicknames, friend identifiers and message contents, and is checked by leak tests. A pre-filled issue and private sharing remain possible.

## Consequences

- No third-party telemetry service. The report, already scrubbed, goes through Cloudflare (the relay's host) and then becomes a public GitHub issue: anyone can see what it contains, hence the scrubbing and the preview before consent.
- The relay needs a Cloudflare account from the maintainer (repository variable `PARTAGE_RELAIS_URL`, empty until it exists).

## Rejected options

- Sentry, Crashlytics, Bugsnag: data sent to a third party.
- A GitHub token inside the APK: extractable, therefore usable by anyone.
- Automatic reports without consent.

## References

`relais/README.md`, `core/…/ReportScrubber.kt`, `app/…/diag/`.
