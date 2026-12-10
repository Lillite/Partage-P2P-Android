# ADR 0010: User directory and messaging over Kad, without a server

*Version française : [0010-annuaire-et-messagerie-entre-utilisateurs-par-kad-sans-serveur.md](0010-annuaire-et-messagerie-entre-utilisateurs-par-kad-sans-serveur.md).*

- Date: 9 Dec. 2026
- Status: accepted

## Context

Partage P2P users want to find each other, talk and share among themselves. Writing to random eMule clients would be spam; the protocol does not give the list of users connected to a server.

## Decision

An opt-in directory: the profile is published in Kad under a keyword specific to the app, and every field is chosen by the user (discreet default: nickname and number of files). Messaging and index exchange go through private opcodes of eMule's extended protocol, between Partage P2P clients only. No central server.

## Consequences

- No infrastructure to host, no centralised data.
- Both parties must be online at the same time; the send queue retries on its own.
- These extensions are specified publicly so that other clients can implement them: [docs/specs](../specs/README.en.md) (PP-02 directory, PP-03 messaging, PP-04 index exchange).

## Rejected options

- A central directory server: cost, single point of failure, centralised data.
- Messages to strangers on the eMule network: spam, forbidden by [INTERDITS.md](../INTERDITS.md#rule) (English section « Rule »).

## References

`net-ed2k/…/Directory.kt`, `IndexExchange.kt`, `core/chat/`.
