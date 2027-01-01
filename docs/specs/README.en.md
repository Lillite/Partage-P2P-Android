# Partage P2P protocol extension specifications

*Version française : [README.md](README.md).*

This folder describes, byte by byte, every extension Partage P2P adds to the eD2k and Kad
protocols, so that another client can implement them and talk to Partage P2P without reading our
code. Each specification is written from the code and its tests, never from memory.

## Conventions

- **MUST**, **MUST NOT**, **SHOULD**, **SHOULD NOT** and **MAY** are to be read as in
  [RFC 2119](https://www.rfc-editor.org/rfc/rfc2119) and [RFC 8174](https://www.rfc-editor.org/rfc/rfc8174).
- `u8`, `u16`, `u32`, `i32`, `i64`: unsigned or signed integers of 1, 2, 4 or 8 bytes. Byte order
  is stated for each format ("LE" little endian, "BE" big endian): formats inherited from eMule
  are LE; some internal formats are BE, and this is flagged.
- Hex examples marked `<!-- exemple: … -->` are **checked in CI**: the `SpecExamplesTest` test
  (module `net-ed2k`) compares them with the output of the app's real codec, in both the French
  and the English documents. A wrong example fails that test, hence the CI.
- Addresses in examples are documentation addresses ([RFC 5737](https://www.rfc-editor.org/rfc/rfc5737),
  [RFC 3849](https://www.rfc-editor.org/rfc/rfc3849)); no real user data appears.

## Registry

| Item | Value | Transport | Specification |
|---|---|---|---|
| Hello tag `PPx` | extensions version | eD2k Hello (`OP_HELLO` / `OP_HELLOANSWER`) | [PP-01](PP-01-reconnaissance.en.md) |
| Hello and Kad source tag `PPv6` | reachable IPv6 address | eD2k Hello, Kad sources | [PP-01](PP-01-reconnaissance.en.md) |
| Hello and Kad source tag `PPnt` | public UDP address of the NAT traversal | eD2k Hello, Kad sources | [PP-01](PP-01-reconnaissance.en.md), [PP-05](PP-05-traversee-nat-udp.en.md) |
| Kad keyword `partagep2pannuaire` | user directory | Kad keyword publication | [PP-02](PP-02-annuaire-kad.en.md) |
| Kad tags `PPdv`, `PPda`, `PPdn`, `PPdc`, `PPdl`, `PPdf`, `PPdi`, `PPde`, `PPdb`, `PPdt`, `PPdr`, `PPds` | directory profile | Kad keyword entry | [PP-02](PP-02-annuaire-kad.en.md) |
| Opcode `0xE8` (`OP_PPCHAT`) | messaging | eMule extended protocol `0xC5`, TCP | [PP-03](PP-03-messagerie.en.md) |
| Opcode `0xE7` (`OP_SHAREDINDEX`) | searching another user's index | eMule extended protocol `0xC5`, TCP | [PP-04](PP-04-echange-index.en.md) |
| Leading byte `0xA9` | NAT traversal over UDP | UDP, dedicated port | [PP-05](PP-05-traversee-nat-udp.en.md) |
| Signature `PPLAN` | local network announcement | UDP multicast `239.255.77.84:4673` | [PP-06](PP-06-reseau-local.en.md) |
| UDP port drawn once (`vuze-dht-port.txt`) | Vuze and BiglyBT DHT (existing protocol) | UDP | [PP-07](PP-07-dht-vuze.en.md) |
| `/api/v2/` paths | qBittorrent-compatible API (existing protocol, differences) | HTTP or HTTPS, web interface port | [PP-08](PP-08-api-qbittorrent.en.md) |
| Target SHA-1(info hash + `partage-avis`), salts `partage-torrents-N` | signed reviews and lists of torrents | Vuze DHT, BEP 44 mutable items | [PP-09](PP-09-avis-et-listes.en.md) |
| UDP port drawn once (`tribler-port.txt`) | Tribler network: IPv8, Content Discovery (existing protocol) | UDP | [PP-10](PP-10-tribler.en.md) |
| List `anonymes.txt`, tunnel flags | Tribler's anonymous tunnels: circuits, anonymous torrents, searches through a circuit (existing protocol) | UDP (same socket), local SOCKS5 | [PP-11](PP-11-tunnels-tribler.en.md) |

Opcodes `0xE7` and `0xE8` are used neither by eMule 0.50 nor by aMule 2.3.3; `0x8E` is left to ICS
(`OP_FILEINCSTATUS`) and `0xAA` to eMuleAI's NAT-T (`OP_NATT_ENDPOINT_HINT`). Named tags all start
with `PP` so as not to collide with another client's.
Over UDP, `0xA6` and `0xA7` are the NAT callback of Lugdunum servers
(request to the server, then its forward to the other client), used by the app with nothing added (TM-1).

## Common rules

1. **Never to a client that did not announce it.** A PP-03 or PP-04 packet SHOULD only be sent to
   a client recognised as Partage P2P (PP-01); a packet with these opcodes from any other client
   MUST be ignored. The implementation does so for PP-03 (`Community.mayReceive`) and PP-04
   (`IndexExchange`).
2. **Defensive decoding.** A decoder MUST NOT throw on malformed input: it ignores it. The app's
   decoders return `null` or skip the entry; they are fuzzed (Jazzer for ChatCodec and
   SharedIndex, random inputs in the `net-ed2k` `FuzzTest` for the directory, local announcement,
   STUN and NAT-T frames).
3. **Compatibility.** A field added later goes at the end of a format, and a reader MUST ignore
   what follows the fields it knows, unless stated otherwise.
4. **Privacy.** The directory, index sharing and the local network announcement are off by
   default and turned on by the user. Exception: the `PPv6` and `PPnt` addresses (PP-01) are
   published by default in the Hello and in Kad sources, because downloads need them; two
   settings turn them off.

## Proposing a change

A format change goes through a PR that updates the specification (French and English), the hex
example and the test in the same PR. A compatibility break MUST bump the version number of the
format concerned.
