# Open problems

*Version française : [PROBLEMES-OUVERTS.md](PROBLEMES-OUVERTS.md).*

Known, hard or unsolved problems, with leads. Contributions on any of them are very welcome; open
a discussion first to agree on the approach.

## Security

| Problem | Detail | Lead |
|---|---|---|
| Secrets in plain text in the settings | `Indexer.apiKey` and proxy passwords are in the settings JSON (web interface ones are sealed since lot 4a, LE-8) | seal them with `KeystoreSealer` like the other keys, migrating existing values |
| Web interface passwords encrypted, not hashed | they are sealed by `KeystoreSealer` (reversible encryption) and compared in clear at login (`WebAuth.login`); the `crypto_password_storage` criterion of OpenSSF Best Practices asks for a slow, per-user salted hash ([OPENSSF.en.md](OPENSSF.en.md)) | keep a salted PBKDF2 or scrypt hash (the password itself is no longer needed once typed), migrating already sealed passwords at first start |

## Interface

| Problem | Detail | Lead |
|---|---|---|
| `.torrent` preview on the main thread | `MainViewModel.openAddFile` calls `preview` directly | move the call to `Dispatchers.IO` with a loading state |

## Engines

| Problem | Detail | Lead |
|---|---|---|
| Result merging | `ContentId` only knows the BitTorrent v1 infohash and the ed2k hash: a pure v2 torrent and AICH are not merge keys | add `BtInfoHashV2` and AICH, then cross-downloading the same file over eMule and BitTorrent (accepted idea) |
| aMule 2.3.3 in CI | aMule sometimes stops reading a connection under load (Asio bug) and sometimes leaves a file "Completing" (race in `ThreadScheduler`) | test workarounds (`AmuleStallWatch`, restart); a newer aMule image if one exists |
| Android 17 emulator in CI | gfxstream assertion in `system_server` on some runners | emulator image and options followed by the Android test robot |
| Followed mutable torrents (BEP 46) | BEP 46 recommends that those who follow a link also put the signed item back in the DHT; the app does not: libtorrent4j can only put an item it signs itself (secret key). A link whose author stays offline for more than two hours can no longer be read | in-house binding that puts an already signed item back (`dht_put_item` with the signature and sequence number read), then put again every hour by each follower |
| Compose bug | a key event reaching a `Dialog` window before its first layout crashes ("Cannot obtain node coordinator") | worked around in the app; to be reported upstream |

## Network

| Problem | Detail | Lead |
|---|---|---|
| Low ID without IPv6 or a Partage P2P peer | two ordinary eMule clients behind a CGNAT cannot reach each other | eMuleAI NAT-T already compatible; no general solution without a relay |
| Listing everyone connected to an eD2k server | the protocol only gives counts | none (protocol limit) |

## Documentation

| Problem | Detail |
|---|---|
| Origins not found | functions without a written origin: "Origine non retrouvée" section of [ORIGINES.md](ORIGINES.md) ([reader's guide](ORIGINES.en.md)) |

## Solved

| Problem | Solved by |
|---|---|
| Extensions sent without re-checking the client (rooms, "read" receipt) | PR 62: `OP_PPCHAT` only goes to a client whose Hello proves it runs Partage P2P (`Community.mayReceive`), both live and after connecting, and is only accepted from such a client; the request for the list of files is an ordinary eD2k packet, allowed as in eMule; the index exchange (PP-04) already checked the client (`IndexExchange`) |
| IPv6 outside the IP filter | PR 62: `Ipv6Link` applies the IP filter and bans to outgoing (`Ed2kLinks.reach`, servers) and incoming connections |
| Extension decoders not fuzzed | PR 62: Jazzer targets for ChatCodec and SharedIndex (`fuzz/…/PartageFuzzTest.kt`); `LanCast.parse`, `Stun.parse`, `Directory.parse` and NAT-T frames get random inputs in the `net-ed2k` `FuzzTest` (`partageFrames`, `natTraversalFrames`), since the `fuzz` module (JVM) cannot depend on that Android library |
