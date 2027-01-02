# Our patches to the native engines

*Version française : [CORRECTIFS.md](CORRECTIFS.md).*

Partage P2P builds libtorrent 2.1.3 and i2pd 3.0.0.1 itself (`native/build-native.sh`, versions and
hashes in `native/versions.properties`) and applies the patches of `native/patches/`. This
document gives, for each one, the problem, what the patch does, what justifies it (measurement or
test) and the state of its upstreaming.

Rules:

- a patch only goes in with a **measured gain** or a **function checked by a test**;
- it is applied once, in number order, after the verified download of the sources; the build fails
  if it no longer applies (version upgrade);
- the Java bindings (`third-party/libtorrent4j`, SWIG) are regenerated when a patch adds a
  function; the "Liaisons SWIG à jour" (SWIG bindings up to date) job of `moteur-natif.yml` fails
  otherwise;
- **upstreaming**: no patch has been proposed to libtorrent or i2pd yet. Each will only be, one by
  one, with the maintainer's agreement.

The `verifier-origines.py` check requires a section in the French document for each file of
`native/patches/`.

## Overview

| Patch | Lines (+/−) | Files touched | Justification |
|---|---|---|---|
| libtorrent 0001-udp-receive-buffer-floor | +16 / −0 | `aux_/set_socket_buffer.hpp`, `session_impl.cpp` | measurement: uTP from 89 to 800 Mbit/s (medians) |
| libtorrent 0002-peer-info-webrtc-flag | +5 / −0 | `peer_info.hpp`, `bt_peer_connection.cpp` | function: `PeerFlagsTest` |
| libtorrent 0003-bep31-tracker-retry-in | +20 / −2 | `announce_entry.cpp`, `http_tracker_connection.cpp` | function: `TrackerRetryTest` |
| libtorrent 0004-i2p-datagram-subsessions-and-i2p-dht | +450 / −9 | `i2p_stream.*`, `extensions/i2p_dht.*`, `session_params.cpp`, CMake, Jamfile | function: `I2pDhtSamTest`, `I2psnarkInteropTest`, `I2pUdpTrackerTest` |
| libtorrent 0005-no-holepunch-on-private-torrents | +20 / −2 | `aux_/torrent.hpp`, `bt_peer_connection.cpp`, `peer_connection.cpp` | protection of private torrents: `PrivateTorrentTest` |
| libtorrent 0006-remove-one-tracker | +94 / −0 | `remove_tracker.hpp`, `aux_/torrent.hpp`, `aux_/tracker_list.hpp`, `tracker_list.cpp`, `torrent.cpp`, `test_tracker_list.cpp` | function: C++ test `test_remove`, `ActionsTest` |
| libtorrent 0007-bep28-tracker-exchange | +298 / −0 | `extensions/lt_tex.*`, `session_params.cpp`, CMake, Jamfile | function: `PublicTrackersEngineTest` |
| libtorrent 0008-websocket-close-on-shutdown | +36 / −1 | `websocket_stream.cpp` | function: `FermetureWebSocketTest` |
| libtorrent 0009-websocket-tracker-no-restart-after-close | +47 / −1 | `aux_/websocket_tracker_connection.hpp`, `aux_/tracker_manager.hpp`, `websocket_tracker_connection.cpp`, `tracker_manager.cpp`, `websocket_stream.cpp` | function: `FermetureWebRtcTest` |
| libtorrent 0010-webrtc-handshake-swarm-info-hash | +33 / −1 | `aux_/rtc_signaling.hpp`, `aux_/rtc_stream.hpp`, `rtc_signaling.cpp`, `websocket_tracker_connection.cpp`, `torrent.cpp` | function: `FermetureWebRtcTest.unPairWebRtcDUnTorrentHybrideSeConnecteDesLaPremiereOffre` |
| libtorrent 0011-request-allowed-fast-after-files-checked | +7 / −1 | `torrent.cpp` | function: `FermetureWebRtcTest.desPiecesAllowedFastRecuesPendantLaVerificationSontDemandeesEnsuite` |
| libtorrent 0012-pin-v2-rehash-buffers | +43 / −7 | `aux_/disk_cache.hpp`, `disk_cache.cpp`, `pread_disk_io.cpp` | integrity: C++ bench `native/tests/banc-hachage-v2.sh` (Linux engine CI) |
| libtorrent 0013-webrtc-after-torrent-abort | +86 / −29 | `aux_/rtc_signaling.hpp`, `rtc_signaling.cpp`, `torrent.cpp`, `peer_list.cpp`, `tracker_manager.cpp` | taken from libtorrent RC_2_1; non-regression: `FermetureWebRtcTest.deuxConnexionsWebRtcEntreLesMemesSessionsSeFermentSansErreur`, `SignalisationWebRtcFermeeTest` |
| libtorrent 0014-ip-filter-disconnect-before-erase | +149 / −99 | `aux_/peer_list.hpp`, `peer_list.cpp`, `torrent.cpp`, `test_peer_list.cpp` | taken from libtorrent RC_2_1 (RS-48); C++ tests `test_peer_list` (`native/tests/tests-libtorrent.sh`) |
| libtorrent 0015-ip-port-filter-skip-i2p-peers | +122 / −12 | `peer_list.cpp`, `session_impl.cpp`, `torrent.cpp`, `test_peer_list.cpp` | taken from libtorrent RC_2_1 (RS-48); C++ tests `test_peer_list` (`native/tests/tests-libtorrent.sh`) |
| libtorrent 0016-port-filter-skip-webrtc-peers | +63 / −0 | `peer_list.cpp`, `test_peer_list.cpp` | taken from libtorrent RC_2_1 (RS-48); C++ tests `test_peer_list`, `FiltresWebRtcTest.ignorerLesPortsPrivilegiesNeCoupePasUnPairWebRtc` |
| libtorrent 0017-ca-certificates-from-the-app | +67 / −0 | `ca_certificates.hpp`, `session_impl.cpp` | `TrackerHttpsTest` (DG-39) |
| libtorrent 0018-bound-webrtc-negotiations | +71 / −1 | `rtc_signaling.cpp`, `rtc_signaling.hpp` | measured: 60 torrents and 4 WebTorrent trackers, 4,808 sockets at once → 776; `OffresWebRtcTest` |
| libtorrent 0020-retry-over-tcp-after-utp | +39 / −10 | `peer_list.hpp`, `torrent.hpp`, `peer_connection.cpp`, `peer_list.cpp`, `torrent.cpp` | `DemarrageRapideTest.aPeerWithoutUtpIsCalledOverTcpAtOnce` (OPT-17) |
| libtorrent 0021-pace-dht-pings-to-peers | +33 / −1 | `session_impl.hpp`, `session_interface.hpp`, `session_impl.cpp`, `torrent.cpp` | `DemarrageRapideTest.peersAreAskedForTheDhtLittleByLittle` (OPT-16) |
| libtorrent 0022-unanswered-connections-apart | +48 / −12 | `torrent.hpp`, `peer_connection.cpp`, `settings_pack.cpp`, `torrent.cpp` | `DemarrageRapideTest.silentPeersNoLongerHoldEveryPlace`, `theMaximumPerTorrentStillHolds`, `theMaximumHoldsWhenPeersCallUsToo` (OPT-17) |
| libtorrent 0023-one-connect-boost-for-all-torrents | +16 / −1 | `session_impl.hpp`, `session_interface.hpp`, `torrent.cpp` | `DemarrageRapideTest.torrentsStartedTogetherShareTheBurst` (OPT-16) |
| libtorrent 0025-second-path-over-another-network | +545 / −15 | `second_path.cpp`, `torrent.cpp`, `peer_connection.cpp`, `session_impl.cpp`, `settings_pack.cpp`, `session_stats.cpp` | `SecondReseauTest` (VT-T15) |
| libtorrent 0019-webrtc-follows-listen-interfaces | +42 / −0 | `rtc_signaling.cpp` | `AdressesAnnonceesTest` (VP-1) |
| libtorrent 0024-shared-listen-port-and-announce-port | +82 / −5 | `session_impl.cpp`, `bt_peer_connection.cpp`, `kademlia/node.cpp` | `PortSansBoxBtTest` (TM-11) |
| libtorrent 0026-call-peers-again-after-a-network-change | +97 / −1 | `session_impl.cpp`, `torrent.cpp`, `peer_list.cpp`, `settings_pack.cpp` | `RepriseReseauTest`, `NetworkChangeSettingTest` (CX-65) |
| libtorrent 0027-flush-a-copied-file-before-its-original-goes | +76 / −0 | `copy_file.cpp`, `test_copy_file.cpp` | data: C++ tests `test_copy_file` (`native/tests/tests-libtorrent.sh`, Linux engine CI) (DG-71) |
| i2pd 0001-sam-subsession-datagram-version | +21 / −3 | `Datagram.cpp`, `Datagram.h`, `SAM.cpp` | SAM 3.3 conformance: review of i2pd's code (not testable without the I2P network) |
| i2pd 0002-reseed-answer-timeout | +48 / −0 | `Reseed.cpp`, `Reseed.h` | start never held: `I2pReseedTimeoutTest` |
| i2pd 0003-sam-datagrams-in-destination-thread | +22 / −7 | `SAM.cpp`, `Datagram.cpp` | native crash: `native/tests/fils-i2pd.sh` (ThreadSanitizer, Linux engine CI) |
| i2pd 0004-sam-stop-after-its-thread | +3 / −2 | `SAM.cpp` | native crash: `native/tests/fils-i2pd.sh` (ThreadSanitizer, Linux engine CI) |
| ipv8-rust-tunnels 0002-console-subscriber-retire | +0 / −1 | `Cargo.toml` | security and weight: 49 fewer crates, including humantime (unmaintained); 9 engine tests |
| ipv8-rust-tunnels 0003-communaute-arretee-liberee | +26 / −17 | `engine.rs`, `hiddenservices.rs`, `tasks.rs`, `tunnels.rs`, `tests/common.rs` | memory: a stopped community is freed; `cargo test -p partage-tunnels` (`a_stopped_community_is_freed`) |
| bencode without rustc-serialize (`native/bencode`) | +96 / −1373 | `src/lib.rs`, `src/util.rs`, `src/streaming.rs` | security: a DHT packet can no longer stop the app (nesting, truncated input, huge length or number); `cargo test -p bencode` |

The tests cited are in `net-bittorrent/src/test/kotlin/fr/lillite/partage/bittorrent/` (and
`…/bittorrent/i2p/` for I2P); they run on every pull request against the native library built for
`linux-x86_64`.

## libtorrent

### 0001-udp-receive-buffer-floor

- **Problem.** A single UDP socket carries every uTP connection and the DHT. The system's default
  receive buffer (about 200 KB) overflows under load; uTP (LEDBAT) takes these losses for
  congestion and slows down.
- **Patch.** When no size is set (`recv_socket_buffer_size = 0`), ask for at least 2 MB of receive
  buffer for this socket; the kernel caps the value (`rmem_max`).
- **Measurement** (`PerformanceTest`, two local sessions): uTP goes from a median of 89 Mbit/s,
  with losses, to a steady 800 Mbit/s. With a system ceiling of 256 KB (stock Android value, often
  raised by manufacturers), the median stays at 800 Mbit/s, with 2 runs out of 5 slower.
- **Upstream.** Not proposed.

### 0002-peer-info-webrtc-flag

- **Problem.** `peer_info` cannot tell that a peer is reached over WebRTC (WebTorrent).
- **Patch.** New flag `peer_info::rtc_socket` (bit 21), set when the connection is a WebRTC data
  channel (if libtorrent is built with `TORRENT_USE_RTC`).
- **Check.** `PeerFlagsTest`; the peers tab shows "WebTorrent".
- **Upstream.** Not proposed.

### 0003-bep31-tracker-retry-in

- **Problem.** A failing tracker can itself ask for a delay before the next attempt (BEP 31
  `retry in` key, in minutes, or `never`). libtorrent 2.1 ignores it and retries on its own
  schedule, which amounts to insisting with a tracker that asks to wait.
- **Patch.** `retry in` is read in a failure response: a number of minutes, or `never` treated as
  7 days. Without the key, the usual wait stays. The 5-minute floor (`min_announce_interval`)
  still applies. Bound assertions are adapted.
- **Check.** `TrackerRetryTest`.
- **Upstream.** Not proposed.

### 0004-i2p-datagram-subsessions-and-i2p-dht

- **Problem.** libtorrent only talks to I2P with streams (SAM `STREAM`): no I2P DHT, no UDP
  trackers over I2P, hence I2P swarms limited to HTTP trackers and peer exchange.
- **Patch.** With a SAM 3.3 router (i2pd, Java I2P), the I2P session becomes a `MASTER` session
  carrying the usual stream subsession and two datagram subsessions (signed on the query port, raw
  on port + 1), forwarded to local ports of the app. Adds i2psnark's `i2p_dht` extension (I2P peers
  exchange their DHT ports) and `add_i2p_dht_peer`. The I2P DHT itself is written in Kotlin
  (`net-bittorrent/…/i2p/`). Three more subsessions serve UDP trackers over I2P (Datagram2 for the
  connection, Datagram3 for the announce, raw answers, separate port) with `add_i2p_tracker_peer`.
  libtorrent itself still refuses `udp://….i2p` addresses; the Kotlin code announces to them. An
  older router keeps the plain stream session.
- **Check.** `I2pDhtSamTest` (simulated SAM bridge, including
  `torrentFindsPeersThroughAnI2pUdpTracker`), `I2psnarkInteropTest` (against i2psnark's code, the
  I2P project's BitTorrent client), `I2pUdpTrackerTest` (simulated tracker); the real i2pd router is
  started by `I2pRouterTest`.
- **Upstream.** Not proposed; it is the largest patch.

### 0005-no-holepunch-on-private-torrents

- **Problem.** NAT hole punching (`ut_holepunch`) routes rendezvous through third-party peers. On
  a private torrent, any peer discovery outside the tracker is forbidden (BEP 27). The app also
  treats as private torrents without the flag whose tracker is known to be private; it marks them
  `disable_dht` and `disable_pex`.
- **Patch.** `holepunch_disabled()` is true for a torrent with the private flag or marked both
  `disable_dht` and `disable_pex`: the extension is not offered, its messages are ignored and no
  rendezvous is requested.
- **Check.** `PrivateTorrentTest`.
- **Upstream.** Not proposed.

### 0006-remove-one-tracker

- **Problem.** libtorrent can only replace the whole tracker list (`replace_trackers`), which
  resets each tracker's state (next announce, failures, `retry in` delay of patch 0003) and
  re-announces everywhere. Resting failing public trackers per torrent needs to remove just one.
- **Patch.** `lt::remove_tracker(handle, url)` (header `remove_tracker.hpp`, outside SWIG's view;
  binding `remove_tracker_ex`) removes one tracker; the others keep their state and nothing is
  re-announced.
- **Check.** C++ test `test_tracker_list.cpp` (`test_remove`), passed on libtorrent 2.1.3 with
  patches 0001 to 0005; on the app side, `ActionsTest` (one tracker removed, the others stay).
- **Upstream.** Not proposed.

### 0007-bep28-tracker-exchange

- **Problem.** Tracker exchange between peers (BEP 28, libtorrent's `lt_tex` extension from 0.16 to
  1.1) was removed from libtorrent. It helps a public torrent find live trackers.
- **Patch.** Default `lt_tex` plugin: sends the trackers of the .torrent and those that answered
  (at most 100 per message, first sending 5 s after the handshake, then additions every minute).
  Never for a private torrent, nor with `disable_pex`, nor for an I2P torrent without mixed mode.
  Received addresses are checked (udp, http or https, port, no credentials, 300 characters at
  most) and queued (`pop_tex_trackers()`, binding `pop_tex_trackers_ex`): never added to the torrent
  directly, the app tests them before any use.
- **Note.** `announce_entry::verified` is never set to true by libtorrent 2.1; "answered" means
  here an announce endpoint without failure that got a response.
- **Check.** `PublicTrackersEngineTest`.
- **Upstream.** Not proposed. The extension had been removed upstream because of abuse: validating
  received addresses and the test queue are the answer to that risk.

### 0008-websocket-close-on-shutdown

- **Problem** (issue #112). When the session stops, `websocket_stream::close()` (connections to
  WebSocket trackers, WebTorrent) left pending, with no time limit, either the connection in
  progress (name lookup, TCP, TLS or WebSocket handshake: a tracker that accepts the connection
  and never answers) or the closing handshake (a connected tracker that never sends back its close
  frame). The session's network thread then never stopped: `delete_session` never returned and
  stopping the app hung. In CI it depended on the public wss trackers added to the tests' torrents
  (about 30 % of the runs of some tests).
- **Patch.** While connecting (TCP, TLS or WebSocket handshake), `close()` closes the underlying
  socket, which ends the operation in progress; a name lookup in progress is not cancelled there
  (the session stops its resolver), but the next step no longer starts after `close()`. Once
  connected, the closing handshake stays, limited to 2 seconds.
- **Check.** `FermetureWebSocketTest`, two local ws:// trackers (one silent from the connection on,
  the other silent after the handshake): shutdown blocked for more than 60 s without the patch;
  0.8 s and 2 s with it. Three cases added later, green with the patch (2 to 2.6 s): a wss://
  tracker (TLS, self-signed test certificate) silent after the handshake, a wss:// tracker that
  sends back its close frame but never closes TLS, and a ws:// tracker that sends back its close
  frame but never closes TCP.
- **Upstream.** Not proposed (to be proposed with the maintainer's agreement).

### 0009-websocket-tracker-no-restart-after-close

- **Problem** (issue #112, second path, seen in CI in `PerformanceTest` on 15 Dec.). When a
  WebTorrent tracker relays a WebRTC offer, libtorrent prepares the answer in the background, then
  calls `start()` on the tracker connection to send it. If that connection had been closed in the
  meantime (tracker dropping it, a read or write error), `start()` opened a new WebSocket
  connection that the `tracker_manager` no longer knew about (it had left its list when closed).
  Nothing ever closed it, not even the session shutdown: its keepalive ping every 10 s and its
  pending read kept the network thread alive, and `delete_session` never returned. The Asio
  readout from CI showed exactly that: a pending TLS read and a `websocket_stream` keepalive timer,
  with `m_websocket_conns` empty.
- **Patch.**
  - `websocket_tracker_connection::close()` marks the connection closed for good (`m_closed`);
    after that `start()` and `queue_answer()` do nothing (a closed connection never reconnects).
    `queue_request()` checks, in debug builds, that nothing is queued on it after the close.
  - An answer ready after the close is not lost when that can be avoided: it is handed to the
    `tracker_manager` (`forward_rtc_answer`), which sends it on the connection it tracks for the
    same tracker URL if that one is started. It never opens a connection for this and does nothing
    during shutdown. With no tracked connection, the answer is dropped: the remote peer's offer
    expires on its side and the next announce brings new offers. Before, that answer went out
    through the orphan connection, which leaked and blocked the shutdown.
  - `websocket_stream::arm_keepalive()` no longer re-arms the keepalive timer after the close (a
    write or ping completing after `close()` re-armed it: up to 10 s more waiting at shutdown).
- **Check.**
  `FermetureWebRtcTest.uneReponseWebRtcPreteApresLaCoupureDuTrackerNeBloquePasLaFermeture`: a local
  WebTorrent tracker relays the leecher's offer to the seeder, then shuts down its sending side
  towards it. The seeder sometimes answers before it sees the drop (its answer then goes through
  the dropped connection): the test runs rounds until two of them reach the window (no answer
  through the dropped connection, which is an inference: a dropped answer and an answer never
  produced look the same from outside), and fails if it sees none. Without the patch, the answer arrives
  through a connection opened after the drop from the first round on and the seeder's shutdown
  stays blocked for more than 60 s; with it, no orphan answer and shutdown in 0.8 s. The other
  three tests of the class and the five of `FermetureWebSocketTest` stay green. The hand-over
  through `forward_rtc_answer` has no dedicated test (a new connection to the same tracker would
  have to be already started within the fraction of a second the answer takes): it is covered by
  the review.
- **Upstream.** Not proposed (to be proposed with the maintainer's agreement).

### 0010-webrtc-handshake-swarm-info-hash

- **Problem** (issue #166, `FermetureWebRtcTest` intermittent in CI on 16 Dec.). A hybrid torrent
  (v1 + v2) is announced under both its info-hashes: the v1 one and the truncated v2 one. Two peers
  that find each other through a WebTorrent tracker connect over WebRTC, then both send their
  BitTorrent handshake at the same moment. Neither can therefore reuse the info-hash the other
  picked, as the side receiving a TCP connection does. Each one used the info-hash given by the
  peer entry (`protocol_v2`). For a WebRTC connection that entry does not say in which swarm the
  other peer found us: it is false when created, and can keep the value of an earlier connection
  to the same peer. A hybrid seeder thus sent the v1 info-hash to a leecher that came from a magnet
  with the truncated v2 info-hash and only knows that one: « invalid info-hash ». The first
  connection failed every time, and only the next offer, 30 s later, went through. In CI it
  happened that no offer went through within the test's 120 s limit. libtorrent's log, locally:
  `received invalid info_hash` on the first connection, then a successful connection at the next
  announce.
- **Patch.** The info-hash of the announce an offer or answer arrived on is kept with it
  (`rtc_offer::info_hash`, `rtc_answer::info_hash`, set by `websocket_tracker_connection`). It is
  stored in the `rtc_signaling` connection and passed on in `rtc_stream_init`.
  `torrent::on_rtc_stream()` then sets the peer's `protocol_v2` from that swarm (true only if the
  torrent has a v2 info-hash and the info-hash is its truncated v2 one), before creating the
  connection. An unknown info-hash (all zeros) keeps the former behaviour.
- **Check.** `FermetureWebRtcTest.unPairWebRtcDUnTorrentHybrideSeConnecteDesLaPremiereOffre`: a
  hybrid torrent's seeder and a leecher coming from a magnet, once with the v1 info-hash and once
  with the truncated v2 one. The file must arrive in under 20 s, so before the second announce.
  Locally: 30.1 s every time without the patch (truncated v2 case), 1.0 s with it, over 51
  exchanges. The test's tracker now keeps every info-hash announced on one connection, like a real
  tracker. When it fails, the test gives a timestamped readout of the signalling: offers, answers
  and ICE candidates.
- **Upstream.** Not proposed (to be proposed with the maintainer's agreement).

### 0011-request-allowed-fast-after-files-checked

- **Problem** (issue #166 reopened on 22 Dec.: the hybrid torrent test was still slow about one
  time in eight with 0010, 10 times in 82 locally). The WebRTC connection opened and the handshakes
  went through, then nothing for 29 s. Full libtorrent log: the seeder still chokes the leecher and
  sends it its "allowed fast" pieces, the ones a choked peer may request anyway. When they arrive
  while the leecher is checking its files (right after the metadata), they are kept but cannot be
  requested. At the end of the check, `torrent::files_checked()` only requests blocks from peers
  that no longer choke us. So nothing was sent, and the seeder did not free a slot: with the
  "rate based" choker, a single slot, kept for the optimistic unchoke, which comes every 30 s. When
  the pieces arrived after the check, `peer_is_interesting()` requested them at once (the normal
  case, 1.0 s). The fault depends neither on WebRTC nor on hybrid torrents: it affects any peer,
  and above all a file that is already there (longer check). Still present in libtorrent RC_2_1 and
  master (checked on 22 Dec.).
- **Patch.** In `torrent::files_checked()`, an interesting peer that still chokes us but has
  "allowed fast" pieces also gets its requests, the same rule as `peer_is_interesting()`.
  `request_a_block()` then only picks among those pieces.
- **Check.** `FermetureWebRtcTest.desPiecesAllowedFastRecuesPendantLaVerificationSontDemandeesEnsuite`: the leecher already has a damaged 64 MB file of the same name, checked in full
  after the metadata, so the "allowed fast" pieces always arrive during the check. The first blocks
  must arrive in under 10 s (without the patch they wait for the seeder's optimistic unchoke,
  counted every 30 s from its session start). Locally: 30.0 s and 30.1 s without the patch (2 times out of 2), 1.0 s with it
  (5 times out of 5, metadata and check included). The 0010 hybrid test passes 30 times out of 30
  with 0011 (10 slow in 82 before).
- **Upstream.** Not proposed (to be proposed with the maintainer's agreement).

### 0012-pin-v2-rehash-buffers

- **Problem** (ticket #199: `StartTest.firstDataComesQuicklyDespiteDeadPeers` failed about once in
  a hundred in CI, torrent stopped on "v1 and v2 hashes do not describe the same data").
  Reproduced outside the JVM with a C++ bench (pread seeder and leecher, 4 MiB hybrid torrent from
  a magnet, file renamed when the metadata arrives): about 2 runs in 100 under load. Recording every
  hash: each piece's SHA-1 and the data on disk are right, but one block's SHA-256 is wrong (block
  205 gets the one of block 222, another block an unknown hash). The leecher received no layer of
  the seeder's v2 tree (download too fast): it checks the whole file at once on the last block,
  and the failure lands on that last piece. The Merkle tree itself is not at fault (2,000 orders of
  setting the right hashes tested on their own, all right).
- **Cause.** In the pread disk cache, each block's SHA-256 is computed separately (queue
  `m_v2_hash_queue`). When a hash job arrives and a block's SHA-256 is not stored yet,
  `do_job(hash)` computes it again from the cache buffer (`hash_piece()`). But `hash_piece()` only
  keeps buffers alive from the SHA-1 cursor (`hasher_cursor`), and in a hybrid torrent that block is
  often already SHA-1 hashed. The write to disk (`flush_piece_impl`) therefore frees its buffer
  during the read, and the buffer pool hands it to another block received meanwhile. A rename (a
  disk fence that holds the writes, then inserts them at once) or a heavy load widens the window.
  AddressSanitizer does not see it: the read happens in OpenSSL's SHA-256 assembly, which is not
  instrumented. Still present in libtorrent RC_2_1 (checked on 23 Dec.).
- **Fix.** `hash_piece()` receives the first block the job will read again (the first missing
  SHA-256) and keeps it in `read_cursor` while it holds the hashing flag. The write to disk and the
  v2 queue keep buffers alive from `min(hasher_cursor, read_cursor)` instead of `hasher_cursor`. The
  count of blocks not yet SHA-1 hashed does not change.
- **Verification.** `native/tests/banc-hachage-v2.sh` (source `native/tests/hachage-v2.cpp`), run
  by `moteur-natif.yml` on every build of the Linux engine: 4 copies in parallel, 300 runs each, no
  inconsistency allowed. Locally: 1 inconsistency in 600 without the fix with this bench, 26 in
  1,200 with the ticket's instrumented bench; 0 in 1,200 with the fix, and 0 in 1,200 with the
  instrumented bench. A Kotlin test going through the app's engine does not trigger the race (0 in
  150 without the fix): the bench is therefore in C++.
- **Upstream.** Not proposed (to be proposed with the maintainer's agreement).

### 0013-webrtc-after-torrent-abort

- **Problem** (issues #110 and #114: native SIGSEGV crashes in CI, in tests where sessions meet
  over WebRTC through the public WebTorrent trackers). The readable capture of 22 Dec. shows a
  write into a WebRTC peer entry already freed (`prev_amount_download`, written by
  `torrent::remove_peer`, at the same bytes as boost::pool's free-list pointer), then a corrupted
  free list in the `rtc_peer` pool (`torrent_peer_allocator::allocate_peer_entry`). The test named
  in that capture announces to no WebSocket tracker: the damaged session is most likely another
  test's, still open in the same JVM. Most likely path: with several connections per IP (the
  app's preset), two WebRTC connections between the same sessions have two entries with the same
  address and port (0 for a WebRTC peer); when one is closed (same peer id),
  `peer_list::erase_peer(torrent_peer*)` looks the entry up by address and port and can free the
  one of the remaining connection, which then writes into it when it closes. Other defects of the
  same path in libtorrent 2.1.3: `torrent::abort()` closes the signalling but keeps it; an offer,
  an answer or a data channel arriving later is still handled (the last one creates a peer entry
  and a connection on the closing torrent); a request for offers creates the signalling again; an
  offer generated after `close()` reads `m_torrent` (a raw pointer, destroyed if the torrent
  already is) and counts in the first waiting offer batch, not necessarily its own;
  `torrent::on_rtc_stream()` does not call `peers_erased()` when `add_rtc_peer()` erased peers to
  make room, so the piece picker and the smart ban plugin keep pointers to freed entries.
- **Fix.** The fixes of libtorrent's RC_2_1 branch (checked on 23 Dec.): `erase_peer(torrent_peer*)`
  looks the entry up by pointer; `abort()` closes then releases the signalling;
  `generate_rtc_offers()`, `on_rtc_offer()`, `on_rtc_answer()` and `on_rtc_stream()` do nothing
  after `abort()`; `peers_erased()` after `add_rtc_peer()`; each outgoing connection holds its
  offer batch (a shared `offer_batch`), an offer arriving after its connection was closed is
  ignored, `close()` tells the waiting batches (`operation_aborted`), the destructor no longer
  calls `close()`, a connection closed before its offer was ready counts as a failure in its
  batch; `tracker_manager` treats `operation_aborted` as a refusal (no WebSocket announce without
  offers for a removed torrent, nor during session shutdown). The swarm info-hash of 0010 is
  kept. Not taken (they depend on other upstream changes): refusing SSL torrents in
  `rtc_allowed()`, `disconnect_and_erase()` for the IP and port filters (since taken in 0014).
- **Verification.** The race was not reproduced on demand: the local machine cannot reach the
  public trackers, and the new test
  `FermetureWebRtcTest.deuxConnexionsWebRtcEntreLesMemesSessionsSeFermentSansErreur` (two sessions
  with several connections per IP, transfer then shutdown, 3 times) also passes with the old
  engine, even built with AddressSanitizer and a pool without recycling. It stays as a
  non-regression test. Locally with 0013: `FermetureWebRtcTest` (7 tests),
  `SignalisationWebRtcFermeeTest` (2) and `PerformanceTest` green. The issues stay open until CI
  has run long enough without a relapse.
- **Upstream.** Already fixed in libtorrent RC_2_1 (fixes taken).

### Upstream changes of RS-48 (filters, DHT, I2P per torrent)

The RS spec (RS-48) asked to take from libtorrent, without a version bump (agreed in the BitTorrent
thread: not before libtorrent 2.1.4 or 2.2), the IP filter applied to WebRTC peers and to DHT
nodes, the DHT protection against flooding from a single IPv6 prefix, and the per-torrent I2P
flags. Checked on libtorrent's RC_2_1 branch on 24 Dec.:

- **already in libtorrent 2.1.3**, so already in the engine, no patch needed:
  ["apply the IP filter to WebRTC peers"](https://github.com/arvidn/libtorrent/commit/4e0cd613c871a408b9fe1a43bf7fe3874c45f9ae) (4e0cd613),
  ["apply IP filter to DHT traffic"](https://github.com/arvidn/libtorrent/commit/abc121b1e91ee876552e048b5d19eccc8e05f299) (abc121b1, since 2.1.1, setting
  `apply_filter_to_dht` true by default) and
  ["mitigate IPv6 flooding of the DHT"](https://github.com/arvidn/libtorrent/commit/6089cdeead62cea6a610d2006c5496952ac9a972) (6089cdee: at most 16 peers per IPv6 /56 and
  per torrent in the DHT storage). Their upstream tests (`test_webtorrent_transfer`, `test_dht`,
  `test_dht_storage`) pass on libtorrent 2.1.3 with our patches 0001 to 0016 (locally, in debug
  mode with AddressSanitizer, and in CI through `native/tests/tests-libtorrent.sh`);
- **taken**: the three upstream fixes newer than 2.1.3 that correct these filters on the peer list
  (0014 to 0016 below);
- **not taken**: ["new controls for i2p torrents and mixed mode, per torrent"](https://github.com/arvidn/libtorrent/commit/5a3b1433d5201c06b03593309858d35d9356a847)
  (5a3b1433: `allow_i2p_peers` and `allow_clearnet_peers` flags, and I2P PEX on any torrent that
  allows I2P). Reasons: the RS-48 decision keeps them only if a bench shows a gain, and that bench
  cannot run in CI (it needs the real I2P network, no tunnels offline); the change touches the
  public API (`torrent_flags`, two new bits, `torrent_handle`, resume data) and the SWIG bindings;
  the app already has its model (per-torrent `I2P_TORRENT` mark and the session-wide `i2pMixed`
  setting, libtorrent's `allow_i2p_mixed`), which covers "I2P only" and "mixed". The expected gain
  (mixed for one torrent, I2P only for another, at the same time; I2P PEX on an ordinary torrent)
  will come with the move to 2.1.4 or 2.2.

### 0014-ip-filter-disconnect-before-erase

- **Problem.** `peer_list::apply_ip_filter()` and `apply_port_filter()` (called when the IP filter
  changes, when the port filter changes or when "Ignore ports < 1024" is turned on) disconnected
  then erased the blocked peers one at a time. Disconnecting calls back into
  `torrent::remove_peer()`, which touches the piece picker; but the entries already erased by the
  previous rounds are freed while the piece picker and the smart ban plugin still know them, until
  the final `peers_erased()`: a read or write into a freed entry. With several connections per IP
  (the app's preset), `connection_closed()` could also erase the entry of the peer being
  disconnected. The app changes the filter while running (banning an IP, block lists, country
  filter).
- **Fix.** Taken from ["simplify and fix re-entrancy issiue in peer_list::apply_ip_filter() and
  peer_list::apply_port_filter()"](https://github.com/arvidn/libtorrent/commit/f11dad34a957bc4ffdad1e4888870ba07d3c3be4) (f11dad34, RC_2_1, 18 Dec.): the blocked peers are
  first collected, then all disconnected (each one locked while it is disconnected, so that
  `connection_closed()` does not erase it), and only then erased (`disconnect_and_erase()`). Both
  functions return the list of disconnected addresses instead of filling a parameter. This is the
  part 0013 left aside (it needed erasing by pointer, which 0013 brought).
- **Verification.** Upstream C++ tests added to `test/test_peer_list.cpp`:
  `ip_filter_disconnect_before_erase`, `port_filter_disconnect_before_erase`,
  `ip_filter_incoming_multiple_connections_per_ip`. Locally (CMake, debug, AddressSanitizer):
  `test_peer_list` 45 tests green; the first two fail when the interleaved disconnect and erase of
  2.1.3 is put back. In CI: `native/tests/tests-libtorrent.sh` against the built Linux engine.
- **Upstream.** Already fixed in libtorrent RC_2_1 (fix taken).

### 0015-ip-port-filter-skip-i2p-peers

- **Problem.** An I2P peer has neither an IP address nor a port: its fake address is `0.0.0.0` and
  its port 0. The IP filter (many block lists block `0.0.0.0/8`) and the privileged ports filter
  ("Ignore ports < 1024") therefore erased every I2P peer from the list and disconnected them; an
  incoming I2P connection was refused the same way by the session and by the torrent. A
  consistency assertion of the list was also wrong in mixed mode (I2P peers sort after IP peers).
- **Fix.** Taken from ["fix peer_list issue combining ip- and port filter with I2P torrents,
  especially mixed mode"](https://github.com/arvidn/libtorrent/commit/00721b0f504cdf164db094a16d7927ad06ded5b5) (00721b0f, RC_2_1, 20 Dec.): the IP and port filters skip I2P
  peers (`apply_ip_filter`, `apply_port_filter`, incoming connection in the session and in the
  torrent, `torrent::update_peer_port()`). Not taken: the removal of a comment, and the upstream
  tests that depend on looking I2P destinations up by hash (e3ce3797, not taken); the tests are
  rewritten with the full destinations of 2.1.3.
- **Verification.** C++ tests `ip_filter_i2p`, `port_filter_i2p`, `mixed_ip_and_i2p_peers` in
  `test/test_peer_list.cpp`. Locally: green; `ip_filter_i2p` and `port_filter_i2p` fail without
  the fix. Not testable from the app without the I2P network.
- **Upstream.** Already fixed in libtorrent RC_2_1 (fix taken).

### 0016-port-filter-skip-webrtc-peers

- **Problem.** A WebRTC peer has no listen port (0 in the peer list). Turning on "Ignore ports
  < 1024" (`no_connect_privileged_ports`) or setting a port filter that covers 0 therefore
  disconnected every WebRTC connection of the torrent and erased their peers, found again only at
  the next WebTorrent announce.
- **Fix.** Taken from ["fix peer_list issue combining port filter with WebRTC peers"](https://github.com/arvidn/libtorrent/commit/ca0081dd028b863801b8b435f9ea2fb8c46db0b0)
  (ca0081dd, RC_2_1, 20 Dec.): `apply_port_filter()` skips WebRTC peers (we never call them, and
  the remote port of a WebRTC connection is not a service port).
- **Verification.** Upstream C++ tests `port_filter_rtc`, `port_filter_rtc_connected` (green
  locally, failing without the fix); app test
  `FiltresWebRtcTest.ignorerLesPortsPrivilegiesNeCoupePasUnPairWebRtc` (two sessions over WebRTC
  through a local WebTorrent tracker, setting turned on in the middle of the transfer: the peer
  stays and the file arrives). `FiltresWebRtcTest.unPairWebRtcDUneAdresseBloqueeEstRefuse` also
  guards the WebRTC IP filter of 2.1.3 (the seeder blocks every address: no metadata). Both tests
  run in CI only (Linux native engine).
- **Upstream.** Already fixed in libtorrent RC_2_1 (fix taken).

### 0017-ca-certificates-from-the-app

- **Problem.** libtorrent checks the certificate of HTTPS and WSS trackers and web seeds against the
  authorities found where a desktop Linux keeps them (`/etc/ssl/certs/ca-certificates.crt`,
  `/etc/pki/tls/certs/ca-bundle.crt`). Android has none of these files: the list was empty and every
  HTTPS tracker was refused ("certificate verify failed").
- **Patch.** `lt::set_ca_certificates(pem)` keeps the authorities given by the app; every session
  started afterwards adds them to those of the usual places. The app gives the list Android applies
  to the rest of the app (`CaCertificates.kt`): an authority turned off on the phone is refused here
  too, from the next start of the session. Each certificate is added on its own: an unreadable one
  does not discard the others. This patch never switches certificate checks off (setting
  `validateHttpsTrackers`, on by default).
- **Check.** `TrackerHttpsTest`: a local HTTPS tracker whose authority is given receives the
  announce; the same one, authority not given, does not; the PEM holds every authority of the
  system. These tests run in CI only (Linux native engine).
- **Upstream.** Not proposed.

### 0018-bound-webrtc-negotiations

- **Problem.** At each announce to a WebTorrent tracker, libtorrent prepares up to 10 WebRTC offers.
  Each holds a UDP socket until it opens or times out, two minutes later. The offers are bounded per
  announce, never in total: 60 hybrid torrents and 4 trackers opened 4,808 sockets at once, 100
  torrents and unreachable trackers about 19,500. The app could run out of file descriptors ("Too
  many open files"), on every network.
- **Patch.** One counter shared by every torrent and session bounds the WebRTC negotiations under way
  to 1,024, or an eighth of the descriptors the process may open when that is less. Our own offers
  take three quarters at most, the rest is kept for the offers received. As the slots run out each
  announce offers fewer, leaving some for the torrents announced last. When every slot is taken the announce
  goes out without offers: the tracker keeps relaying us those of the other peers. An open connection no
  longer counts (the maximum number of connections covers it).
- **Check.** `OffresWebRtcTest` (60 torrents, 4 local trackers): 4,808 sockets and 315 MiB without the
  patch, 776 sockets and 114 MiB with it; the 480 announces go out either way.
  `SourcesLot16Test.rs85EveryActiveTorrentAnnouncesItself` (100 torrents) failed for lack of
  descriptors two times out of three.
- **Upstream.** Not proposed.

### 0020-retry-over-tcp-after-utp

- **Problem.** A peer that does not accept µTP was meant to be called again over TCP at once. The code
  was there, but read the peer's record after closing the connection, which had just cleared it: the
  second call never happened, and the peer waited for the ordinary delay between two tries.
- **Patch.** The record is read before closing, and the peer is called over TCP right away if it still
  can be (the torrent's places and the general limit are respected).
- **Check.** `DemarrageRapideTest.aPeerWithoutUtpIsCalledOverTcpAtOnce`: first data from a peer without
  µTP lost among 150 silent ones, at 5 calls per second, in 2 to 3 s; without the patch, 36 to 58 s, since
  it waits for its turn to come again.
- **Upstream.** Not proposed.

### 0021-pace-dht-pings-to-peers

- **Problem.** Every peer a tracker names is also asked whether it is a DHT node. With 1,400 peers, 1,400
  packets left within a tenth of a second, each taking an entry in the router's connection table.
- **Patch.** Fifty at once, then ten per second, all torrents together.
- **Check.** `DemarrageRapideTest.peersAreAskedForTheDhtLittleByLittle`: 50 peers out of 300 asked within
  the first second.
- **Upstream.** Not proposed.

### 0022-unanswered-connections-apart

- **Problem.** A peer that was called and has not answered yet takes a place in the torrent's maximum
  number of connections. Most known peers are gone: they kept the others from being called.
- **Patch.** The `half_open_limit` setting is the number of peers waiting for an answer, per torrent, that
  do not count in that maximum. 0, the engine's value, keeps the original behaviour. The maximum still
  holds for connected peers, and the general limit still counts everything.
- **Check.** `DemarrageRapideTest`: `silentPeersNoLongerHoldEveryPlace` (150 silent peers for 40 places,
  first data in about 1 s), `theMaximumPerTorrentStillHolds` and `theMaximumHoldsWhenPeersCallUsToo`
  (the maximum also holds when peers call us).
- **Upstream.** Not proposed.

### 0023-one-connect-boost-for-all-torrents

- **Problem.** Every torrent that starts calls up to 255 peers at once. Twenty torrents resumed together
  called more than 5,000 within the same second.
- **Patch.** Torrents that start together share a single burst. Each keeps what is left of its own for the
  next tracker answers.
- **Check.** `DemarrageRapideTest.torrentsStartedTogetherShareTheBurst`: 8 torrents and 1,200 known peers,
  200 called at once.
- **Upstream.** Not proposed.

### 0025-second-path-over-another-network

- **Goal.** VT-T15: download over Wi-Fi and mobile data at the same time.
- **Patch.** The `second_path` setting ("network families share maximum", empty by default) names a second
  network. A share of the outgoing TCP connections is tied to it before leaving, one by one
  (`android_setsocknetwork`; off Android, a local address, for the tests). Nothing else changes: trackers,
  DHT, uTP, incoming connections, web seeds. Private torrents never use it, nor does a torrent whose
  files are not known yet or already complete; never with a proxy, a chosen interface, anonymous mode, I2P or SSL, nor towards the local
  network. When the system refuses, the connection takes the usual way. A peer that does not answer is
  called again the usual way, without counting as a failure. Emptying the setting closes these connections
  at once, and they may be called again straight away. Two optional fields give the addresses of the device:
  those on the second network, where nobody comes in (the listen port is not announced there either), and those on
  the usual one, whose IPv6 /64 prefix stays local. When every slot is taken, the least useful connections of the
  usual network give up a few (5% every 10 s, and only for peers that would take the second one).
  Counted apart: `peer.second_path_*`, `peer.num_second_path_peers`, `peer.num_second_path_connected`.
- **Check.** `SecondReseauTest`: file received over both ways at once, private torrent, magnet whose files are
  not known yet, chosen interface, anonymous mode, proxy, refusal by the system, peer out of reach, stop, general
  cut, maximum of connections, counters, slots given up, incoming connection refused, bytes of an earlier
  connection, stop without waiting for the engine.
- **Upstream.** Not proposed.

### 0019-webrtc-follows-listen-interfaces

- **Goal.** One interface setting, `listen_interfaces`, for TCP, uTP and WebRTC.
- **Patch.** When `listen_interfaces` names addresses or devices, the WebRTC sockets bind to the
  first one. With `0.0.0.0` or `::` nothing changes. A device without an address gives the loopback;
  an address marked local (`l`) is not taken.
- **Check.** `AdressesAnnonceesTest`: the offers a local tracker receives carry the address that was
  set (to be run on a machine with two addresses).
- **Upstream.** Not proposed.

### 0024-shared-listen-port-and-announce-port

- **Goal.** TM-11: open the TCP port without the router (mobile data, two routers), then announce that public port.
- **Patch.** (1) The TCP listen port is marked `SO_REUSEPORT` once taken: the app keeps STUN connections
  from that very port; a port already in use is still refused. (2) `announce_port` is only given over
  IPv4 and plain text: not to I2P trackers, over IPv6, nor for the SSL port. (3) Peers get it too in the
  extended handshake ("p"), except on the local network. (4) IPv4 DHT nodes also get the `implied_port`
  announce, in the same lookup, so that the uTP port stays known; IPv6 ones keep the listen port. With `announce_port` at 0, only (1) changes anything.
- **Check.** `PortSansBoxBtTest`: STUN connections leaving from the listen port, public port received by a
  local tracker and DHT node, uTP announce still there, original port announced again afterwards.
- **Upstream.** Not proposed.

### 0026-call-peers-again-after-a-network-change

- **Goal.** CX-65: download again at once when the phone changes network.
- **Patch.** The `network_change` setting ("number duration families addresses", empty by default) tells of a
  change of network. Peers lost, or called in vain, within that duration may be called again at once, without
  waiting for `min_reconnect_time` nor keeping a failure; those that gave the most come first. The pace of the
  calls does not change. When addresses are given, they are those of the device: connections made from any other
  one are closed, except I2P. The families (4, 6) are for those that do not say where they leave from (uTP,
  connections being opened).
- **Check.** `RepriseReseauTest`: twelve sources cut are back in less than 5 s (30 s without the patch), the same
  after 3 s without a network; a connection left on the old address is made again, once.
- **Upstream.** Not proposed.

### 0027-flush-a-copied-file-before-its-original-goes

- **Problem.** A torrent moved to another storage is copied, then its originals are deleted. A full storage
  may only say so once the cache is written out: the copy had the right name and size, wrong content, and
  the original was gone.
- **Fix.** `copy_file` writes the copy out to the storage (`fsync`) before returning; an error stops the
  move and the originals stay.
- **Check.** `test_copy_file`, case `storage_full_when_flushed`: storage found full at the last moment, and
  a file system without `fsync`.
- **Upstream.** Not proposed.

## i2pd

### 0001-sam-subsession-datagram-version

- **Problem.** In a SAM `MASTER` session, i2pd 3.0 sends every datagram in the format of the first
  subsession created (Datagram1). UDP trackers over I2P require Datagram2 for the connection and
  Datagram3 for the announce.
- **Patch.** Each datagram leaves in the format of the subsession that sends it (`SendDatagramTo`
  with an explicit version).
- **Check.** Not testable outside the I2P network (no tunnels without the network): checked by
  reviewing i2pd's code. libtorrent patch 0004 and its tests cover the app-side use.
- **Upstream.** Not proposed.

### 0002-reseed-answer-timeout

- **Problem.** At start, i2pd reseeds when it knows too few routers, on the thread that starts it.
  A reseed server that accepts the connection and never answers held the TLS handshake and the
  reads (no time limit), hence the router start and any stop asked after it.
- **Fix.** A watchdog per exchange with a reseed server (HTTPS and Yggdrasil): when the exchange
  has not ended in 60 seconds, it shuts the connection down, which wakes the blocked call with an
  error; i2pd then tries the next server or gives up as usual. In the app, the start also runs on
  a thread of its own and a stop asked while starting no longer waits (`I2pRouter.start`,
  `I2pRouter.stop`).
- **Check.** `I2pReseedTimeoutTest` (`:net-i2p` module): real router, silent local server, the
  start returns, so does the stop, and the start ends alone.
- **Known limits.** The 60 seconds cover the whole exchange, su3 download included (a few tens of
  KiB): a very slow server behind a proxy may be cut, and i2pd then tries the next one. The
  connection itself stays bounded by i2pd's `RESEED_CONNECT_TIMEOUT`. The cut comes from another
  thread (`shutdown` on the socket, the simplest way to wake a blocking call); if the watchdog
  thread cannot be created, the exchange runs without a limit, as before the patch.
- **Upstream.** Not proposed.

### 0003-sam-datagrams-in-destination-thread

- **Problem.** The built-in I2P router stopped all at once (corrupted memory, `SIGSEGV` or `SIGABRT`
  depending on the moment): 3 times in 40 six-minute passes of the real network bench, never in
  20 passes without I2P. The app runs i2pd with `sam.singlethread=false`, without which its stop
  crashed: each destination has a thread of its own. But the SAM bridge sent datagrams (I2P DHT, I2P
  UDP trackers) from its own thread, so both threads changed the datagram sessions and their
  encryption together. The datagram header (`Datagram.h`) itself lists this as a "TODO".
- **Fix.** The datagram is copied, then sent on its destination's thread. Two upstream fixes made
  after 3.0.0.1 are taken with it for the router stop: 22c76b7e (the answer to a destination lookup
  keeps its session alive) and bfcb7157 (sessions stopped and send queue emptied on destruction).
  `sam.singlethread=false` stays.
- **Check.** `native/tests/fils-i2pd.sh` (on every build of the Linux engine): i2pd built with
  ThreadSanitizer, no network, 2,000 datagrams to 20 unknown destinations, then the router stops
  while datagrams still arrive. Without the patch, every pass reports simultaneous accesses to the
  datagram sessions and some crash; with it, none.
- **Known limits.** A datagram still waiting when its session closes is dropped. ThreadSanitizer also
  reports simultaneous accesses when i2pd starts and stops, unrelated to datagrams: the test does
  not count them. Without a network, the test goes through neither encryption nor reception, which
  only the real network bench exercises. The queue to the destination's thread has no maximum size. A
  very short window remains, there before the patch: a session closed right as it receives a datagram.
- **Upstream.** Not proposed (both backports come from it).

### 0004-sam-stop-after-its-thread

- **Problem.** The built-in I2P router could crash during its own stop (`SIGSEGV` in
  `SAMSocket::Terminate`), seen once on Android 11. `SAMBridge::Stop` closed the clients' connections
  from the thread that stops the router while the bridge's thread still read the same ones: when a
  client left at that moment, both threads closed the same connection.
- **Fix.** The bridge's thread is stopped and joined first; the connections are closed afterwards.
- **Check.** `native/tests/fils-i2pd.sh`: 160 clients wait for a connection, and all leave as soon as
  the router closes the first one. Without the patch, 3 passes out of 8 crash at the same place as on
  the test phone; with it, none in 20 passes.
- **Known limits.** Destinations stop after the bridge: one of them can still write to a connection
  right as it closes. Never seen, and already possible before. ThreadSanitizer also reports an older
  simultaneous access, with no crash seen, when a client waiting for a connection leaves while the
  router runs: the test does not count it.
- **Upstream.** Not proposed (same order in i2pd's main branch on 2 January 2027).

## ipv8-rust-tunnels

### 0001-pyo3-facultatif

- **Problem.** Tribler's tunnel engine (`ipv8-rust-tunnels`, commit 58fb4f41) only builds as a
  Python extension: pyo3 is used everywhere (exposed types, callbacks, exceptions, module), and
  the engine hands non-tunnel packets to a Python callback. An Android app has no Python
  interpreter.
- **Fix.** pyo3 becomes an optional feature of the crate (`python-extension`, on by default, so
  the upstream Python build does not change). Without it, the types and functions exposed to
  Python are left out (`cfg`), the packet callback becomes `PacketCallback::Native` (a Rust
  closure) next to `PacketCallback::Python`, `WorkerPool::start_with` and
  `HiddenServiceState::with_callback` start without Python, and `.cargo/config.toml` gives
  `--cfg tokio_unstable`, which the engine needs.
- **Check.** `cargo test --no-default-features` (9 engine tests); the Python build
  (`--features python-extension`) still works; `TunnelInteropTest` (module `:net-tribler`): our
  engine, without Python, builds a circuit through real py-ipv8 nodes on ipv8-rust-tunnels 0.1.84
  and a packet makes the round trip through a real exit.
- **Known limits.** A few imports become unused without Python (compiler warnings, harmless).
- **Upstream.** Not proposed.

### 0002-console-subscriber-retire

- **Problem.** The engine declares `console-subscriber` (a tokio debugging tool) but never calls
  it. It pulls in 49 crates (tonic, prost, hyper…), including `humantime`, which RustSec reports
  as unmaintained (#390); rustc-serialize, the 50th crate removed, goes with
  `native/bencode`.
- **Fix.** The `console-subscriber` line is removed from the engine's `Cargo.toml`. No function
  changes: the code never refers to it. `--cfg tokio_unstable` is kept.
- **Check.** `cargo test --no-default-features` (9 engine tests); the facade builds with
  `--locked`; with `native/bencode`, `Cargo.lock` loses 50 crates (188 → 138) and gains none.
- **Upstream.** Not proposed.

### 0003-communaute-arretee-liberee

- **Problem.** A community (`TunnelCommunity`) holds itself through a strong pointer
  (`self_handle`), and the closure of the circuit notifier holds a second one. Once stopped, it is
  therefore never freed: about 5 MB of native memory stay after each « Stop everything ».
- **Fix.** `self_handle` becomes a `OnceLock<Weak<TunnelCommunity>>`, read through `handle()`, and
  the closure of the notifier holds a `Weak`. A running task keeps the community until it ends, as
  before. Nothing changes on the network.
- **Check.** `a_stopped_community_is_freed` (facade `native/tunnels`): a community started then
  stopped has no reference left; it fails without the fix. Run at each build of the Linux engine by
  `build-tunnels.sh`. `cargo test --no-default-features` (9 engine tests).
- **Upstream.** Not proposed.

### bencode without rustc-serialize (`native/bencode`)

- **Problem.** The engine reads and writes its DHT messages with `bencode` 0.1.16, which is no
  longer maintained and depends on `rustc-serialize` 0.3.25: unmaintained (RUSTSEC-2025-0025,
  #392) and covered by RUSTSEC-2022-0004 (#391). Its JSON decoder is never reached, but the bencode
  reader has three flaws on packets from the network. It calls itself without limit for each
  nested list or dictionary (stack overflow measured between 5,000 and 7,000 levels, a 2,048-byte
  DHT packet holds 2,047). It panics on a truncated packet starting with `d` (for example
  `d1:a`), which stops the engine's DHT receive loop. And it checks neither the lengths nor the
  numbers it reads: a malformed packet can stop the whole app (process abort, which the facade
  cannot catch) or have a wrong value accepted.
- **Fix.** `native/bencode`: the code of bencode 0.1.16 from crates.io, without the
  rustc-serialize parts (`encode`, `Encoder`, `Decoder`), plugged in through `[patch.crates-io]`
  in `native/tunnels/Cargo.toml`. `Bencode::to_writer` writes the same bytes without the Encoder
  (and without calling itself). The reader refuses nesting deeper than 64 levels (DHT messages use
  at most 4), returns an error instead of panicking on truncated input, checks numbers and
  lengths (`checked_mul`, "Number too large" error) and never reserves more than 4,096 bytes up
  front. It takes `num-traits` 0.2 instead of 0.1 (0.1.43 was only a re-export of 0.2, which
  the engine already pulled in: one crate fewer, same code).
- **Check.** `cargo test -p bencode`, in debug and optimised builds (47 original tests: 27 of the
  streaming reader, 20 of writing and reading; 7 of ours in `native/bencode/tests/partage.rs`:
  same bytes as the original 0.1.16, read back, 64 levels accepted, 65, 2,047 and 1,000,000
  refused without overflow, truncated input refused without a panic, huge lengths and numbers
  refused without an abort), run by `build-tunnels.sh` for the linux-x86_64 target; 9 engine
  tests; `TunnelInteropTest` against real Tribler nodes. Review (benches outside the repository): 21 million random inputs without a panic or abort, and a differential bench of 300,000
  values between the original and our version, same bytes written, same result read wherever the
  original did not crash.
- **Known limits.** The 2015-edition warnings of the original code (`try!`, `...`) are kept, so
  as not to rewrite what works.
- **Upstream.** Unmaintained package: not proposed.

## In-house bindings without a patch

Some native functions do not touch libtorrent: they are written in
`third-party/libtorrent4j/swig/libtorrent.hpp` or in the `.i` files of that folder (`_ex` suffix) and regenerated like the others.

- `bdecode_string_bytes_ex` (lot 2 of the RS spec, RS-10): returns the raw bytes of a bencoded
  string. `string_value_ex` goes through a Java `String` and breaks binary data (BEP 33 `BFsd`/`BFpe`
  filters, compact node lists). The BEP 33 scrape itself needs no patch: libtorrent answers scrapes,
  and the app sends its own through `dht_direct_request` (a Kademlia lookup written in Kotlin,
  `DhtScrape.kt`). Tests: `DhtScrapeAnswerTest`, `DhtScrapeTest`.
- lot 3b (LD-11): `session_handle::create_peer_class_ex(char const*)`,
  `set_peer_class_ex(int, peer_class_info const&)`, `get_peer_class_ex(int)` and, on
  `peer_class_type_filter`, `add_ex(socket_type_t, int)` and `remove_ex(socket_type_t, int)`. They
  give µTP connections a peer class of their own, with their own limits. Checked by
  `AutomationEngineTest.ld8Ld11PriorityAndUtpClass`.
- lot 5b (LF-11): `dht_put_item_cb`, the callback that signs the BEP 44 mutable items published,
  never goes below the time in seconds since 1970 (`seq = max(seq + 1, time(nullptr))` instead of
  `++seq`). Without it, a link the DHT forgot (author offline for more than two hours) started
  again at 1, below the number kept by those who follow it: nodes and followers refused the new
  version (BEP 44, "never backwards"). Checked by
  `MutableEngineTest.aPublishedTorrentIsReadFollowedAndReplaced`.
- Empty buffers (AddressSanitizer robot, 1 Jan): `read_resume_data_ex`, `bdecode`,
  `load_torrent_buffer` and `add_piece_bytes` took the address of the first byte (`&buffer[0]`),
  which is undefined on an empty buffer (empty resume file): libstdc++'s bounds checks stopped the
  JVM. They pass `buffer.data()`, nothing else changes (for `add_piece_bytes`, the caller must still give a whole piece, which the app checks). Checked by `TamponsVidesTest` (under the
  `asan.yml` robot, which would have stopped it before).
- DG-81: an object read inside another one (the "info" part of a decoded .torrent and its bytes, the
  files of a torrent, a line of a vector) keeps a reference to it. Without this, Java could free the original object
  while libtorrent was still reading its part, and the app stopped. Added to the generated classes
  by `swig/garder-parent.py`, called by `run-swig.sh`. In the same way,
  `torrent_handle::torrent_file_shared` (and the one of `torrent_status`) replaces
  `torrent_file_ptr`: Java holds its own share of a torrent's description, readable even if the
  torrent is removed at that moment. Not covered: the alerts (their memory belongs to the
  session). Checked by `NativeParentsKeptTest`.

## Adding a patch

1. Write the patch in `git diff` format (root of the engine sources), name it
   `NNNN-short-description.patch` in `native/patches/<engine>/`.
2. Add the test that justifies it (Kotlin against the `linux-x86_64` library, or the engine's C++
   test) or the reproducible measurement.
3. Describe the patch in `native/README.md` and in this document and its French version (same
   outline as above).
4. If a function is added: expose it in `third-party/libtorrent4j/swig` and regenerate the bindings
  (`third-party/libtorrent4j/swig/run-swig.sh`).
