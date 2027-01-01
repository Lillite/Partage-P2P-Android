# PP-02: user directory on Kad

*Version française : [PP-02-annuaire-kad.md](PP-02-annuaire-kad.md).*

- **Status**: in service (version 1).
- **Code**: `net-ed2k/…/ed2k/Directory.kt` (`entryOf`, `parse`, `reported`).
- **Tests**: `DirectoryTest`, `AmuleKadTest.directoryProfileThroughAmule` (profile stored by a real
  aMule node and read back), `SpecExamplesTest`.

## Motivation

Let Partage P2P users who wish to find each other, write to each other and browse the files each
one opens, **with no server**: the profile is stored by ordinary Kad nodes (eMule and aMule keep
tags they do not know).

## Publication

1. Signing up is voluntary and off by default.
2. The profile is published as a **Kad keyword** entry (`KADEMLIA2_PUBLISH_KEY_REQ`) under the
   keyword `partagep2pannuaire` (a single word, since Kad indexes words).
3. The entry identifier (in place of a file hash) is the member's **eD2k user hash** (16 bytes).
4. Kad nodes keep a keyword entry for 24 h: the profile MUST be published again; the app does so
   every 4 h, and after 30 min when no node kept it. A change of setting or address publishes it
   at once.
5. A member leaving the directory stops publishing; the profile disappears within a day.
6. Publication is only attempted with a reasonably filled Kad routing table and a known public
   address.

## Profile tags

Kad entry tags (Kad form: type, name length `u16` LE, name, value; UTF-8 strings).

| Tag | Type | Content | Present |
|---|---|---|---|
| `TAG_FILENAME` (`0x01`) | string | nickname, no control characters, 40 characters at most; "Partage P2P" if empty | always |
| `TAG_FILESIZE` (`0x02`) | integer | `1` (nodes require a size; a profile is not a file) | always |
| `PPdv` | integer | profile version, `1` | always |
| `PPda` | string | `a.b.c.d:port`: public IPv4 address and eD2k TCP port | always |
| `PPdn` | integer | number of shared files | if the member shows it (yes by default) |
| `PPdc` | string | country, two capital letters (ISO 3166-1 alpha-2) | if the member shows it (no by default) |
| `PPdl` | integer | `1`: list of files open to every member | if the member opens it |
| `PPdf` | integer | `1`: behind a firewall (low ID) | when that is the case |
| `PPdi` | integer | number of entries of the shared DHT index ([PP-04](PP-04-echange-index.en.md)) | if the index is shared |
| `PPde` | integer | number of files of the public part of the eMule index the member gives, rounded to its order of magnitude ([PP-04](PP-04-echange-index.en.md), RS-143) | if the member shares their eMule index (no by default) |
| `PPdb` | string | introduction, 200 characters at most | if filled in |
| `PPdt` | string | interests, comma-separated words (10 at most) | if filled in |
| `PPdr` | string | rooms joined, comma-separated words (10 at most) | if the member joined any |
| `PPds` | string | user hashes (32 lowercase hex characters) reported as spammers, comma-separated (16 at most) | if the member shares their reports (no by default) |
| `PPdk` | string | ed25519 public key of the member's list of public torrents, exactly 64 lowercase hex characters ([PP-09](PP-09-avis-et-listes.en.md)) | if the member publishes their list of torrents (no by default); taken off the profile at the next publication as soon as they turn that setting off |

A "word" (interest, room) is lowercase, without accents, made of letters, digits and dashes, 2 to
24 characters long.

## Reading

A reader searches the keyword and MUST:

1. ignore any entry without `PPdv` ≥ 1 (a file whose name happens to contain the word);
2. ignore an entry whose `PPda` is not a valid, non-"any" IPv4 address with a port from 1 to 65535;
3. bound each field to the lengths above and strip control characters (except line breaks in the
   `PPdb` introduction);
4. repair strings that went through aMule 2.3.3, which reads Kad strings as Latin-1 and sends them
   back as UTF-8 (text encoded twice);
5. deduplicate by user hash;
6. ignore a `PPdk` that is not made of exactly 64 lowercase hex characters.

A reader ignores any tag it does not know: an older version of the app therefore reads a profile
carrying `PPdk` without error, without the "See their torrents" button.

A user is only filtered as a spammer when reported by **at least three different members**
(`reported`); a member counts once and cannot report themselves.

## Example

Profile of the member with hash `00112233445566778899AABBCCDDEEFF`, nickname "Alice", address
`192.0.2.10:4662`, 42 files, other fields not shown. The Kad identifier is written as four `u32` LE
(Kad's own byte order).

<!-- exemple: annuaire-fiche -->
```text
33 22 11 00 77 66 55 44 bb aa 99 88 ff ee dd cc 05 02 01 00 01 05 00 41 6c 69 63 65 09 01 00 02 01 03 04 00 50 50 64 76 01 00 00 00 02 04 00 50 50 64 61 0f 00 31 39 32 2e 30 2e 32 2e 31 30 3a 34 36 36 32 03 04 00 50 50 64 6e 2a 00 00 00
```

`05`: five tags; `02 01 00 01 05 00 41 6c 69 63 65`: name "Alice"; `09 01 00 02 01`: size 1 (one-byte
integer); then `PPdv` = 1, `PPda` = "192.0.2.10:4662", `PPdn` = 42.

## Security and privacy

- What is published is public: any Kad client can read the profile. Each optional field is the
  member's choice; the default is discreet (nickname and number of files).
- The app never writes to an eMule client that did not sign up: only entries with `PPdv` are
  members.
- A profile can lie (a third party's address). A client SHOULD check recognition (PP-01) after
  the Hello before sending an extension packet; the implementation does so for every PP-03 and
  PP-04 frame. The request for a list of files is an ordinary eD2k packet, allowed towards any
  client as in eMule.
