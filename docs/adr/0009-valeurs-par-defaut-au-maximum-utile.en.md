# ADR 0009: Defaults at the useful maximum

*Version française : [0009-valeurs-par-defaut-au-maximum-utile.md](0009-valeurs-par-defaut-au-maximum-utile.md).*

- Date: 9 Dec. 2026
- Status: accepted

## Context

Peer-to-peer clients often ship cautious settings that users have to raise themselves. The maintainer does not want to touch anything, without the phone crashing or being overloaded.

## Decision

Sources, peers, connections, searches and rates default to the useful maximum. Only real safeguards remain: memory, number of sockets (notably behind a mobile operator's CGNAT), bans by servers and trackers. The low-battery pause defaults to « Jamais » (never). Settings saved before this rule are migrated once, without overwriting a choice made by the user.

## Consequences

- BitTorrent profiles « Vitesse maximale » (maximum speed, 7 GB of memory or more) or « Équilibré » (balanced) on first launch; « Données mobiles » (mobile data) keeps everything at the maximum except the number of connections.
- Every remaining limit is explained in the app.

## Rejected options

- Cautious defaults: the user misses sources and files.
- No limit at all: port or memory exhaustion, or bans.

## References

[REGLAGES.md](../REGLAGES.md) ([reader's guide](../REGLAGES.en.md)), `Prefs.kt` (`maxed`, `unlimited`), `BtSettings.preset`.
