# PP-11: Tribler's anonymous tunnels

*Version française : [PP-11-tunnels-tribler.md](PP-11-tunnels-tribler.md).*

- **Status**: in service, set in Settings › BitTorrent › Peer discovery (LH-13 to LH-18, lot 7b).
- **Code**: engine `native/tunnels/` (JNI facade of ipv8-rust-tunnels, built by `native/build-tunnels.sh`,
  patch `native/patches/ipv8-rust-tunnels/0001-pyo3-facultatif.patch`); `net-tribler/…/tribler/tunnels/`
  (`NativeTunnels`, `TunnelTransport`, `TunnelCommunity`, `RelayPolicy`, `Socks5Udp`, `TunnelSearch`);
  `net-bittorrent/…/AnonymousSessions.kt`; app: `tribler/TriblerHost.kt`, `tribler/AnonymousTunnelsLink.kt`.
- **Tests**: `TunnelWireTest`, `RelayPolicyTest`, `Socks5UdpTest`, `AnonymousSessionsTest`; against real
  py-ipv8 nodes (`interop/tunnels-pair.py`): `TunnelInteropTest`, `AnonymousDownloadTest` (a real BitTorrent
  download through a circuit), `TunnelSearchTest` (a search against Tribler's real community).

This document invents no protocol: circuits, layered encryption, hidden services and the anonymous DHT are
Tribler's, done by its own Rust engine (ipv8-rust-tunnels, commit 58fb4f41 of 18 Dec. 2026, GPL-3), built
without Python. It describes what Partage P2P plugs into it and its rules.

## Motivation

Tribler hides the IP address of whoever downloads: traffic goes through 1 to 3 relays of the Tribler network,
encrypted layer by layer; only the last one (the exit) talks to the swarm, and does not know for whom. Partage
P2P offers the same, torrent by torrent, without changing the normal download.

## Socket and community

- One UDP socket for IPv8: the Tribler network's (PP-10), taken over by the engine (`openFd`, socket bound to
  the chosen interface, the VPN's if there is one). The engine keeps the packets of the tunnel community it
  handles and hands Kotlin **every other IPv8 packet** (prefix `00 02`): Content Discovery and the walk keep
  using the same socket.
- Tribler's tunnel community: identifier `a3591a6bd89bbaca0974062a1287afcfbc6fd6bc` (TriblerTunnelCommunity).
  Kotlin does the walk (introduction-request and -response) with, after the introduction, the node's flags as
  one big-endian `u16` (py-ipv8's ExtraIntroductionPayload): `1` relay, `2` BitTorrent exit, `4` IPv8 exit, `8`
  speed test, `16384` backup exit, `32768` HTTP exit. A missing field means "no flag"; a 1-byte field is
  refused. Known peers and their flags are passed to the engine every 5 s.
- Peers chosen as Tribler does (GoldenRatioStrategy): from 23 peers on, at most 9 out of 16 are ordinary
  peers, the rest exits.

## What we announce (LH-16)

- By default, **no flag**: we relay nobody and are never an exit. Without the relay flag, the engine ignores
  other people's circuit requests.
- "Relay for others": flags `1 | 8`. "Exit node for others" (a setting of its own, with the risk stated on
  screen: other people's traffic leaves from your address): `2 | 4 | 32768` as well.
- By default only on Wi-Fi (or Ethernet) and while charging. Ceiling (512 KiB/s by default): average rate
  carried for others over 60 s; above it, no flag at all for 5 min (`RelayPolicy`).
- An exit binds to `0.0.0.0:0` (the engine's value, `[::]:0`, fails without IPv6).

## Anonymous torrents (LH-14)

- "Anonymous" option when adding, 1 to 3 relays (1 by default, as Tribler); "New torrents anonymous" (off by
  default) ticks it in advance. **Never for a private torrent.**
- One libtorrent session per number of relays, apart from the normal session, behind the engine's SOCKS5
  server for that number of relays (127.0.0.1): SOCKS5 proxy for peers, trackers and names, `anonymous_mode`,
  **uTP only** (TCP off both ways), listening on `127.0.0.1:0`, no LSD, UPnP, NAT-PMP or mixed I2P, no
  announced address, no web seed; DHT through the proxy.
- List `anonymes.txt` (one "infohash relays" line): after a restart each torrent goes back to its anonymous
  session, never to the normal one. Without ready tunnels it waits ("Waiting for the anonymous tunnels"), it is
  added nowhere else.
- The side features of the normal session (mirror seeds, index, organising) do not see these torrents.

## Anonymous seeding and hidden sources (LH-15)

- Each anonymous torrent joins Tribler's hidden swarm (`joinSwarm`, the engine's introduction and rendezvous
  points): while downloading, and while seeding once complete; it leaves when paused or removed.
- The engine reports a hidden source by a virtual address derived from the circuit number (the engine's `circuit_id_to_ip`, port 1024): it is added to the
  anonymous torrent (`connect_peer`) and reachable only through the rendezvous circuit.

## Searches through a circuit (LH-18)

- Setting "Tribler searches through a circuit" (on). The node keeps a SOCKS5 UDP association open on one of
  the engine's SOCKS5 servers (number of relays = an anonymous torrent's), so that its circuits stay ready.
- Each search makes an IPv8 node of its own, with a **key drawn for it**, whose packets go through a SOCKS5 UDP
  association (RFC 1928 section 7: `00 00 00`, then address type `01` IPv4 or `04` IPv6, address, port, data;
  no fragment, no name accepted); its socket is on the loopback and listens to the relay only. It walks to the
  Content Discovery peers already known (20 at most), then sends them the search as in PP-10. It never answers
  anyone. Peers see the exit's address and that key.
- With no circuit ready within 15 s, the search goes out directly, as without tunnels (said on screen). Once
  the circuit is ready, the words never go out directly, even if nobody answers.

## State (LH-17)

Advanced connection › Tribler: tunnels running or why they stopped, circuits ready, being built and hidden,
circuits relayed and exits for others, the engine's peers, our rate through the tunnels, rate carried for
others and why the relay pauses (off, no Wi-Fi, not charging, ceiling), torrents waiting for the tunnels.
"Anonymous" badge in the list and an "Anonymous" line (number of relays) in the torrent's details.

## Still open

- The engine's circuit speed test depends on its Python part: not offered for now.
- Anonymous seeding (LH-15) has no automatic interoperability test yet.
