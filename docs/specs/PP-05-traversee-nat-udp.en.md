# PP-05: NAT traversal over UDP and IPv6 link between Partage P2P clients

*Version française : [PP-05-traversee-nat-udp.md](PP-05-traversee-nat-udp.md).*

- **Status**: in service (version 1).
- **Code**: `net-ed2k/…/ed2k/NatTraversal.kt` (`Stun`, `NatTraversal`, `UdpStream`),
  `Ipv6Link.kt`, `PeerBridge.kt`, `Ed2kLinks.kt`.
- **Tests**: `NatTraversalTest` (including deliberate packet loss), `PartageLinksTest`,
  `EmuleQtIpv6Test`, `SpecExamplesTest`.

## Motivation

Two low-ID eD2k clients (behind a NAT or a mobile operator's CGNAT) cannot reach each other.
Between two Partage P2P clients, two paths make it possible, in the spirit of NeoMule's NAT-T:
IPv6 (where operators rarely filter incoming connections), or UDP hole punching followed by a
reliable stream over UDP. Either way the stream is handed to jed2k, which speaks the ordinary eD2k
protocol over it. Interoperability with eMuleAI's NAT-T is a separate mechanism, described in
[PROTOCOLES.en.md](../PROTOCOLES.en.md).

## Discovery

- Each client learns its public UDP address through **STUN** (binding request of
  [RFC 5389](https://www.rfc-editor.org/rfc/rfc5389)), at start then every 4 minutes, which also
  keeps the NAT mapping alive.
- It announces it in the `PPnt` tag (Hello and Kad sources, [PP-01](PP-01-reconnaissance.en.md)),
  and its IPv6 address in `PPv6`.
- The traversal UDP port defaults to the eD2k TCP port + 3.

## Rendezvous

1. The downloading client, firewalled, finds a firewalled Kad source carrying `PPnt`.
2. It asks the source's **Kad buddy** to relay an ordinary `OP_CALLBACK`; the TCP port field of
   that callback carries its **public traversal UDP port**.
3. On the relayed callback, the source sends 20 `PUNCH` packets with the "probe" role (one every
   500 ms) to the requester's address, to open its own NAT.
4. The requester sends a `PUNCH` with the "initiator" role every 200 ms, for 20 s at most, until a
   `PUNCH_ACK` or a first data segment.

## Packets

Every packet starts with a 6-byte header, integers **BE**:

| Field | Size | Content |
|---|---|---|
| lead | `u8` | `0xA9` |
| type | `u8` | see below |
| stream | `i32` | stream identifier, drawn at random by the initiator (`0` for a probe) |

| Type | Name | Body |
|---|---|---|
| `1` | `PUNCH` | user hash (16 bytes), role `u8`: `0` initiator, `1` probe |
| `2` | `PUNCH_ACK` | user hash (16 bytes) |
| `3` | `DATA` | segment number `i32` (from 0), data (at most the packet size less 10 bytes) |
| `4` | `ACK` | next expected segment `i32`, receive window `u16` (in units of 1,200 bytes, whatever the packet size), then optional: selective acknowledgement mask `i64` (bit *i* = segment expected + 1 + *i* already received) |
| `5` | `FIN` | segment number `i32`: end of stream at that rank |
| `6` | `KEEP` | empty; sent after 15 s without any packet sent |

A probe `PUNCH` only opens the NAT: the receiver MUST NOT create a stream. An initiator `PUNCH`
creates the stream (32 streams at most) and gets a `PUNCH_ACK`. A STUN datagram (first byte of the
form `00xxxxxx` and magic cookie `0x2112A442`) received on the same port is handled as a STUN
answer.

## Reliable stream

- Numbered segments, cumulative acknowledgement with window, selective acknowledgement over 64
  segments.
- Retransmission after RTO (TCP-like RTT estimate, Karn's rule, RTO from 200 ms to 10 s) or after
  three duplicate acknowledgements; 12 attempts at most per segment.
- TCP-like congestion window: slow start from 4 segments, then +1 per window; halved on fast
  retransmission, back to 2 segments on RTO expiry; 512 segments at most.
- Adjustable packet size (576 to 1,472 bytes, 1,300 by default, below every usual MTU).
- 60 s without any packet closes the stream.

## Examples

Initiator `PUNCH`, stream `0x01020304`, hash `00 01 … 0f`:

<!-- exemple: natt-punch -->
```text
a9 01 01 02 03 04 00 01 02 03 04 05 06 07 08 09 0a 0b 0c 0d 0e 0f 00
```

Segment 0 carrying "AB":

<!-- exemple: natt-data -->
```text
a9 03 01 02 03 04 00 00 00 00 41 42
```

Acknowledgement: segment 1 expected, window of 64 units (of 1,200 bytes), then the same with segments 2 and 4
already received (mask `0b101`):

<!-- exemple: natt-ack -->
```text
a9 04 01 02 03 04 00 00 00 01 00 40
```

<!-- exemple: natt-ack-sack -->
```text
a9 04 01 02 03 04 00 00 00 01 00 40 00 00 00 00 00 00 00 05
```

## IPv6 link

A client with a global IPv6 address listens on its eD2k TCP port over IPv6 and announces it in
`PPv6` (`[address]:port`). Another low-ID Partage P2P client MAY connect to it directly; the TCP
stream is the ordinary eD2k protocol. No packet format of its own.

## Security

- Both mechanisms are off while eMule is bound to a VPN (no traffic outside the tunnel).
- Addresses of the UDP traversal go through the IP filter and bans; the IPv6 link does not yet
  (open problem). The number of streams is bounded.
- The stream content is the ordinary eD2k protocol, with its obfuscation when enabled.
