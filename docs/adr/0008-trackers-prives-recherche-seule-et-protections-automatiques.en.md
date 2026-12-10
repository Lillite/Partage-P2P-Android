# ADR 0008: Private trackers: search only, with automatic protections

*Version française : [0008-trackers-prives-recherche-seule-et-protections-automatiques.md](0008-trackers-prives-recherche-seule-et-protections-automatiques.md).*

- Date: 9 Dec. 2026
- Status: accepted

## Context

Private trackers require a ratio, forbid peer discovery outside the tracker (BEP 27) and ban clients that are too insistent. A mistake by the app can cost the user their account.

## Decision

A private tracker is used for **search only**: signing in never starts a download. Every automation (RSS, saved searches) is off by default for these sites and is enabled feed by feed. One request at a time per site, pauses doubled on 429 or 503 (30 min up to 24 h), a 30-minute floor and `ttl` honoured for RSS. A torrent is "private" if it carries the flag or if its tracker is in the list of known private trackers: DHT, PEX, LSD, NAT hole punching (patch 0005) and adding trackers are then switched off.

## Consequences

- Goal: the app should never be the cause of a ban; the user stays in control of their ratio. The rules above reduce that risk without being able to guarantee how each site behaves.
- The list of private domains is taken from Prowlarr's public definitions and kept up to date by a robot; the public documentation names none of these sites.

## Rejected options

- Treating private trackers like public ones: risk of being banned.
- Offering nothing for them: users would lose unified search.

## References

[ORIGINES.md](../ORIGINES.md) ([reader's guide](../ORIGINES.en.md)) (RE-22, PR-20), `core/…/PrivateTrackers.kt`, `PrivateTrackersSafetyTest`.
