# PP-07: Vuze and BiglyBT DHT

*Version française : [PP-07-dht-vuze.md](PP-07-dht-vuze.md).*

- **Status**: in service, set in Settings › BitTorrent › Advanced connection (LD-40).
- **Code**: `net-bittorrent/…/bittorrent/vuze/` (`VuzeWire`, `VuzePackets`, `VuzeIds`, `VuzeNode`,
  `VuzeTable`, `VuzeLookup`, `VuzeStore`, `VuzeDht`, `VuzeService`).
- **Tests**: `VuzeCodecTest`, `VuzeIdsTest`, `VuzeLocalTest`, `VuzeServiceTest`, `VuzeHardeningTest`,
  `VuzeTorrentsTest`, `VuzeBiglyBtInteropTest` (against a real BiglyBT 4.2.0.0 node, `interop/biglybt-dht.sh`).

This document invents no protocol: it describes the Vuze and BiglyBT DHT protocol as Partage P2P speaks
it, read in the BiglyBT sources (`core/src/com/biglybt/core/dht/transport/udp/impl`), so that another
client can check it. The mainline DHT (BEP 5) is still libtorrent's; this one comes on top of it and only
finds more peers for public torrents.

## Motivation

Vuze and BiglyBT users announce their torrents in their own DHT, separate from the mainline DHT. Speaking
it too brings peers that other clients do not see.

## Transport

- UDP, a port drawn once and kept (`vuze-dht-port.txt`), different from the I2P port; IPv6 on port + 1.
- Seeds: `dht.biglybt.com:6881` (IPv4) and `dht6.biglybt.com:6881` (IPv6).
- All integers are **big-endian**. A packet is at most 1,400 bytes.
- Networks (`network`): `0` = main IPv4 (Vuze and BiglyBT), `3` = main IPv6.
- Version spoken: `54`; lowest version accepted: `51`. A reply uses the lower of the two versions.

## Frame

| Direction | Content |
|---|---|
| Request | `connection_id` (`i64`, top bit set), `action` (`i32`), `transaction_id` (`i32`), request header |
| Reply | `action` (`i32`), `transaction_id` (`i32`), `connection_id` (`i64`, the request's), reply header |

The first byte of a request has its top bit set; a reply's does not (actions 1025 and up).

| Action | Request | Reply |
|---|---|---|
| PING | 1024 | 1025 |
| STORE | 1026 | 1027 |
| FIND_NODE | 1028 | 1029 |
| FIND_VALUE | 1030 | 1031 |
| ERROR | — | 1032 |

Request header: version (`u8`), vendor (`u8`, `0xff` = none), network (`i32`), sender version (`u8`),
sender address, instance id (`i32`), time (`i64`, ms), flags (`u8`), flags 2 (`u8`).

Reply header: version (`u8`), vendor (`u8`), network (`i32`), replier instance (`i32`), flags (`u8`),
flags 2 (`u8`), processing time (`i16`, ms).

## Types

- Length: `u8` when the maximum is under 256, `u16` under 65,536, else `i32`.
- Address: length (`u8`, 4 or 16), bytes, port (`u16`).
- Contact: type (`u8`, `1` = UDP), version (`u8`), address.
- Value: version (`i32`), creation (`i64`, ms), data (`u16` length, at most 512 bytes), author contact,
  flags (`u8`: `1` downloading, `2` seeding), lifetime in hours (`u8`), replication (`u8`, `0xff` = default).

## Identifiers

- Key = SHA-1 of the user key; for a torrent, the user key is the v1 infohash (20 bytes).
- IPv4 node: `r = port % 5`, `r = ((o4 << 8) | r) % 50`, `r = ((o3 << 16) | r) % 2500`,
  `r |= o2 << 24`, `r |= o1 << 32`; id = SHA-1 of `r` written in decimal.
- IPv6 node: SHA-1 of "address:port%8".
- A node whose id does not match its seen address is dropped.

SHA-1 is required by the protocol; it does no security work there. The token Partage P2P gives in its own
FIND_NODE replies comes from SHA-256.

## Announcing a torrent

- Value: ASCII text "`tcpPort[;C][;udpPort]`" (`C` = encryption required; UDP port left out when it is the DHT's).
- Writing: FIND_NODE towards the 20 closest nodes, then STORE with the token (`random_id`) each one gave.
- Reading: FIND_VALUE; each value becomes a peer (author address, TCP port).
- Very popular keys (diversification): derived key `i` (0 to 9) = SHA-1(key + byte `i`).

## Partage P2P rules

1. A private torrent is **never** announced or looked up in this DHT (LD-42).
2. Off with the network when the VPN kill switch applies; off when BitTorrent is.
3. Bounded storage: 2 MiB, 32 values per key, 64 per sender; local addresses refused.
4. A node saying our address changed is believed only when two nodes agree, at most once per 5 minutes.

## Parameters

K = 20, α = 5, 10 nodes asked, 10 s per request, republished every 8 h.
