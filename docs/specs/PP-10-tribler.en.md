# PP-10: Tribler network (IPv8, Content Discovery)

*Version française : [PP-10-tribler.md](PP-10-tribler.md).*

- **Status**: in service, set in Settings › BitTorrent › Peer discovery (LH-1 to LH-12, lot 7a).
- **Code**: `net-tribler/…/tribler/` (`Wire`, `Ipv8Key`, `Packets`, `Discovery`, `Ipv8Node`, `Community`,
  `Lz4Frame`, `TorrentMetadata`, `ContentDiscovery`, `TriblerStore`, `TriblerNode`); app: `tribler/TriblerHost.kt`.
- **Tests**: `TriblerWireTest` (vectors made by py-ipv8 3.2.1 and Tribler, `interop/vecteurs.py`),
  `TriblerRobustTest`, `TriblerGateTest`, `TriblerInteropTest` (against Tribler's real Content Discovery
  community, `interop/tribler-pair.py`), Jazzer targets `TriblerFuzzTest`, emulator test `TriblerEcranTest`.

This document invents no protocol: it describes IPv8 and Tribler's Content Discovery community as Partage P2P
speaks them, read in py-ipv8 3.2.1 (`ipv8/messaging`, `ipv8/community.py`) and in Tribler
(`src/tribler/core/content_discovery`, `src/tribler/core/database/serialization.py`, commit 2e24bdf6 of
15 Dec 2026). The anonymous tunnels (community a3591a6b…) are described in [PP-11](PP-11-tunnels-tribler.en.md).

## Motivation

Tribler finds torrents without any site: each user keeps the torrents they have seen and answers the searches
of others. Speaking this network adds a search source that depends on no server.

## Transport

- UDP, a port drawn once and kept (`tribler-port.txt`), or the one of the « Tribler UDP port » setting.
- Bootstrap: the six fixed addresses of py-ipv8's bootstrap servers (`ipv8/configuration.py`, taken as they
  are in `Community.kt` `Bootstrap`) and its DNS names (`dispersy1.tribler.org` to `dispersy4.tribler.org`,
  `dispersy1.st.tudelft.nl` to `dispersy3.st.tudelft.nl`, ports 6421 to 6424 by number), resolved at most once an
  hour on a thread of its own, and only while the gate lets traffic out.
- Bootstrap at most every 30 s while there are fewer than 5 peers, every 60 s otherwise.
- All integers are **big-endian**. A packet is at most 1,500 bytes (beyond: ignored).
- Nothing leaves while the kill switch (VPN) blocks: the node's gate refuses every send, and the node is
  stopped within 15 s.

## Frame

| Bytes | Field |
|---|---|
| 2 | version `00 02` |
| 20 | community identifier |
| 1 | message number |
| … | body |

Signed message (all but `puncture-request`): after the number, `u16` length + public key, then the body, then
64 bytes of Ed25519 signature over everything before. The public key MUST be the LibNaCL form:
`LibNaCLPK:` + X25519 (32 bytes) + Ed25519 (32 bytes), 74 bytes; any other form is refused. A peer's
identifier (`mid`) is the SHA-1 of these 74 bytes. Our private key, `LibNaCLSK:` + X25519 secret + Ed25519 seed,
is sealed by the Android Keystore (`tribler-cle.bin`) and backed up sealed.

## Discovery (every community)

Discovery messages start with the global time (`u64`). We speak both formats:

| No. | Message | Body after the global time |
|---|---|---|
| 246 | introduction-request | destination, LAN, WAN (IPv4: 4 + 2 bytes each), flags byte, `u16` identifier |
| 245 | introduction-response | destination, LAN, WAN, introduced LAN, introduced WAN, flags, `u16` identifier |
| 234 / 233 | same, « new style » | typed addresses (`01` IPv4, `03` IPv6, `02` name), `u16` identifier before the flags |
| 250 / 232 | puncture-request (unsigned) | walker's LAN and WAN, `u16` identifier |
| 249 / 231 | puncture | LAN and WAN, `u16` identifier |

Request flags (most significant bit first): connection type (2 bits), `supports_new_style`, 4 free bits,
`advice`. A peer is kept on a signed request or answer, and « proven » only by an answer to our own request (same
address, same identifier, 10 s); an unasked answer adds nobody, an address or a key changes only on a proven
answer, introduced addresses that are multicast, zero or with a port < 1024 are ignored; 30 peers at most
(« Tribler peers » setting), a walk every 0.5 s.

## Content Discovery (community `9aca62f878969c437da9844cba29a134917e1648`)

| No. | Message | Body |
|---|---|---|
| 201 | RemoteSelect | `u32` number, `u16` length + JSON query |
| 202 | SelectResponse | `u32` number, LZ4 frame of entries, then optional health |
| 3 | HealthRequest | `u8` type (`1` popular, `2` random) |
| 4 | Health | `u8` type, `u8` count, then each torrent as a py-ipv8 nested payload: `u16` length, then 20-byte infohash, `u32` seeders, `u32` leechers, `u64` date, `u16` length + tracker; 1,200 bytes of trackers at most |
| 101 / 102 | Version | empty question; answer: `u32` length + « Partage P2P <version> », `u32` length + « android » |

Query sent, as Tribler does: `{"first": 1, "last": 50, "sort_by": null, "sort_desc": true,
"hide_xxx": false, "category": null, "txt_filter": "\"word1\" \"word2\""}` (each word in quotes, words as in
Python's `\w+`), to 20 random peers; answers awaited 15 s, 10 packets at most per peer.

Torrent entry (type 300): `u16` type, `u16` flags, 64-byte key (publisher's Ed25519, or zeros), `u64` id,
`u64` origin, `u64` timestamp, 20-byte infohash, `u64` size, `u32` torrent date, `u32` length + title,
`u32` length + tags, `u32` length + tracker, then 64 bytes of signature. A signed entry MUST carry a right
signature; a « free-for-all » entry has a zero key and signature. Deleted entries (type 500: signed header, 64-byte delete
signature, 64-byte signature) are skipped. Joined health: `u32` length + `seeders,leechers,date;` per entry, taken
only when there is one per entry. Reserved flags are kept as they are (they are signed).

LZ4 frame: LZ4 1.6 « frame » format, linked or independent blocks, compressed or stored, optional checksums; a
frame that would unpack beyond 4 MiB is refused. We write stored blocks (valid for any LZ4 reader); each
answer packet, envelope and signature included, fits in 1,500 bytes (an entry too big for one packet is never
sent), 10 packets at most per request as Tribler accepts them; the empty answer is `04224d184040c000000000`.

## Answers to others

- MUST come only from the store of torrents learned on Tribler (20,000 by default, 50,000 at most, « Tribler torrents
  kept » setting, in memory while the node runs): never our downloads, never a private torrent (none enters it, nothing comes into it from elsewhere).
- Only to a peer whose address is proven (it answered our own walk), within a budget of 32 KiB at once then
  8 KiB/s per address: a spoofed address never makes us flood someone else.
- 100 results at most (`first` to `last`, bounded), one text search at a time; a query with the old parameters (`subscribed`,
  `attribute_ranges`, `complete_channel`): empty answer, as Tribler.
- « Answer Tribler searches » setting (on by default): off, we no longer answer, we still search; we no longer give our health nor our version either.

## Privacy

A Tribler search is read in the clear by the 20 peers that receive it, with our IP address (as any search
without a site). The Advanced connection page says so. With a proxy or BitTorrent's anonymous mode, the node
stops by itself (its UDP would go around them). Lot 7b's tunnels will send the search through a circuit.
