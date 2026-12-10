# Open problems

*Version française : [PROBLEMES-OUVERTS.md](PROBLEMES-OUVERTS.md).*

Known, hard or unsolved problems, with leads. Contributions on any of them are very welcome; open
a discussion first to agree on the approach.

## Security

| Problem | Detail | Lead |
|---|---|---|
| Secrets in plain text in the settings | `Indexer.apiKey`, proxy and web interface passwords are in the settings JSON | seal them with `KeystoreSealer` like the other keys, migrating existing values |
| Extensions sent without re-checking the client | room messages (`Community.roomAttempt` → `toClient`), the "read" receipt (`markRead`) and the request for the list of files from the directory go to a profile's address without an `isPartage` check after the Hello; a lying profile can target an ordinary eMule client | filter `OP_PPCHAT` by `Ed2kLinks.isPartage` in `toClient` and `onHelloDone` |
| IPv6 outside the IP filter | `Ed2kLinks.reach` connects to a `PPv6` address and `Ipv6Link` accepts any incoming connection without going through the IP filter and bans | call `blocked()` in both places |
| Decoders not fuzzed | ChatCodec, SharedIndex, `LanCast.parse`, `NatTraversal` and `Directory.parse` have no Jazzer target (only jed2k's combinators, links and search expressions do) | add these targets to `fuzz/` |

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
