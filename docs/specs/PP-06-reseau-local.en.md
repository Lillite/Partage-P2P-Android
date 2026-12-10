# PP-06: local network announcement (LanCast)

*Version française : [PP-06-reseau-local.md](PP-06-reseau-local.md).*

- **Status**: in service (version 1), off by default.
- **Code**: `net-ed2k/…/ed2k/LanCast.kt`.
- **Tests**: `LanCastTest`, `SpecExamplesTest`.

## Motivation

Like the LAN sharing of some eMule mods: two Partage P2P phones or computers on the same Wi-Fi
exchange at local network speed. Each client heard becomes a source of every download; it answers
the ordinary eD2k file request (a source without the file is dropped as any eD2k source is).

## Transport

- UDP multicast, group `239.255.77.84` (organisation-local scope,
  [RFC 2365](https://www.rfc-editor.org/rfc/rfc2365)), port `4673`.
- One announcement a minute; a client not heard for 3 minutes is forgotten.

## Packet

| Field | Size | Content |
|---|---|---|
| signature | 5 bytes | `PPLAN` (ASCII) |
| version | `u8` | `1` |
| user hash | 16 bytes | sender's eD2k user hash |
| port | `u16` **BE** | eD2k TCP port |

A reader MUST ignore a packet shorter than 24 bytes, with another signature or version, or with a
zero port; it MUST ignore its own announcements and any sender whose address is not private,
link-local or loopback (never an Internet address).

## Example

Hash `00 01 … 0f`, port 4662:

<!-- exemple: lan -->
```text
50 50 4c 41 4e 01 00 01 02 03 04 05 06 07 08 09 0a 0b 0c 0d 0e 0f 12 36
```

## Privacy

The announcement tells the local network that the device runs Partage P2P (not what it shares):
this is why it is off by default.
