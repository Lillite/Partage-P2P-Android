# PP-04: searching another user's index (`OP_SHAREDINDEX`)

*Version française : [PP-04-echange-index.md](PP-04-echange-index.md).*

- **Status**: in service (version 2, which also reads and serves version 1).
- **Code**: `net-ed2k/…/ed2k/IndexExchange.kt` (transport), `core/…/core/SharedIndex.kt`
  (messages, validation, rate limit).
- **Tests**: `IndexExchangeTest`, `SharedIndexTest`, `SpecExamplesTest`.

## Motivation

A user who chooses to lets other directory members search their local DHT index (torrents seen on
the BitTorrent DHT). No server: the request goes straight to the member.

## Transport

- eMule TCP packet: protocol `0xC5`, opcode `0xE7`. Sent and accepted **only** between clients
  recognised by [PP-01](PP-01-reconnaissance.en.md); if the client reached is not Partage P2P, the
  request fails without sending it anything.
- Payload: `kind` (`u8`), `request id` (`u32` **LE**), then the index message.

| Kind | Direction | Message |
|---|---|---|
| `1` | request | index request |
| `2` | answer | index answer (64 KiB at most) |
| `3` | refusal | empty: index not shared or rate limit reached |

The answer and the refusal repeat the request id.

## Index messages (big endian)

Strings use Java's `writeUTF` format: length `u16` BE then modified UTF-8 (identical to UTF-8 for
any character other than U+0000 and outside surrogate pairs).

**Request**: version `u8` (`1`), offset `i32` (0 to 1,000,000), count `u16` (1 to 300), text
(string, 200 characters at most, not empty), then (since version 2) the highest answer version
the asker reads `u8` (`2`). A version 1 reader stops before that byte; a request without it gets a
version 1 answer.

**Answer**: version `u8` (`1`), "more" `u8` (0 or 1), count `u16` (300 at most), then for each
entry: BitTorrent v1 infohash (20 bytes), name (string, 300 at most), size `i64`, file count
`i32`, category (string, may be empty, 20 at most), path count `u8` (3 at most), paths (strings, 200
at most each). A sender MUST NOT announce more than 3 paths (the current reader only reads 3 and
would lose the rest of the answer).

**Version 2 answer** (RS-31, popularity exchanged as in Tribler): version `u8` (`2`), then the same,
with after the paths of each entry the known complete sources `i32` (`-1` when unknown) and when
the torrent was last seen `i64` (milliseconds since 1970, `0` when unknown). It is only sent to an
asker that announced it.

## Rules

1. Serving is **off by default**; a client that does not serve answers with a refusal.
2. A client MUST rate-limit requests from one member; the app accepts 20 a minute.
3. The reader MUST validate each entry received: 40-hex-character non-zero infohash, non-empty
   name, size from 1 byte to 2^50, 1 to 1,000,000 files, every searched word present in the name
   or a path, no forbidden name (the app's classification), each infohash once. Invalid entries
   are dropped; a member is ignored for the rest of the search if its answer does not decode, or
   if it has at least 10 entries of which fewer than half are valid.
4. An answer over 64 KiB is rejected; the sender cuts the page before that size and then sets
   "more" to 1.
5. Popularity (version 2): a source count over 1,000,000, or a date before 2001 or more than a day
   in the future, is ignored. When several members give the same torrent, the reader keeps the
   **lowest** value: one member alone cannot inflate a result.
6. Infohashes received may join the reader's index, but only once their metadata has been read
   from the swarm: what a member says is never stored as such. A torrent known by its name only is
   never served to others.

## Examples

Request id 7: "ubuntu", offset 0, 50 results:

<!-- exemple: index-requete -->
```text
01 07 00 00 00 01 00 00 00 00 00 32 00 06 75 62 75 6e 74 75 02
```

Answer id 7: one entry `ubuntu-26.04.iso`, 5,000,000,000 bytes, one file, category "iso", no path:

<!-- exemple: index-reponse -->
```text
02 07 00 00 00 01 00 00 01 01 23 45 67 89 ab cd ef 01 23 45 67 89 ab cd ef 01 23 45 67 00 10 75 62 75 6e 74 75 2d 32 36 2e 30 34 2e 69 73 6f 00 00 00 01 2a 05 f2 00 00 00 00 01 00 03 69 73 6f 00
```

The same answer in version 2, with 12 complete sources, last seen on 6 December 2025 at 05:46:40
UTC (1,765,000,000,000 ms):

<!-- exemple: index-reponse-v2 -->
```text
02 07 00 00 00 02 00 00 01 01 23 45 67 89 ab cd ef 01 23 45 67 89 ab cd ef 01 23 45 67 00 10 75 62 75 6e 74 75 2d 32 36 2e 30 34 2e 69 73 6f 00 00 00 01 2a 05 f2 00 00 00 00 01 00 03 69 73 6f 00 00 00 00 0c 00 00 01 9a f2 32 b2 00
```

Refusal id 7:

<!-- exemple: index-refus -->
```text
03 07 00 00 00
```
