# PP-09: signed reviews and lists of torrents in the DHTs

*Version française : [PP-09-avis-et-listes.md](PP-09-avis-et-listes.md).*

- **Status**: in service (version 1), lot 5b (LF-13, LF-14).
- **Code**: `net-bittorrent/…/bittorrent/social/` (`ReviewCodec`, `TorrentListCodec`, `MiniBencode`,
  `TorrentFriends`), `TorrentEngine` (section "LF-13, LF-14"), `vuze/VuzeService.putValue` and `valuesOf`.
- **Tests**: `SocialCodecsTest`, `ReviewsEngineTest` (real libtorrent sessions on the machine),
  `AvisAnnuaireEcranTest` (emulator).

## Motivation

Rating and reviewing a torrent, and showing one's list of public torrents to the members who follow
it, **without a server**: everything goes through the BitTorrent DHT (BEP 44 mutable items) and the
Vuze and BiglyBT DHT ([PP-07](PP-07-dht-vuze.en.md)), which keeps one value per author under a key.

## Keys

1. The app keeps a 32-byte ed25519 seed sealed by the phone's keystore (the mutable torrents' one,
   `mutable-cle.bin`).
2. Each use has its own key, drawn from that seed: use seed = SHA-256(seed + name), with the name
   `partage-avis` for reviews and `partage-torrents` for the list. A review cannot be tied by its key
   to the mutable links published, nor to the list, except when the member gives their review key
   in their list (field `a`).

## Reviews (LF-13)

### Torrent key and target

- The **torrent key** is its v1 info hash (20 bytes). A v2-only torrent has no reviews.
- The Vuze DHT key of the reviews is `torrent key + "partage-avis"` (32 bytes); the Vuze DHT hashes
  it with SHA-1, so the target is **SHA-1(torrent key + "partage-avis")**.
- In the BitTorrent DHT, each author publishes a BEP 44 mutable item under their review key, with
  that same target (20 bytes) as salt. Its value is the record below, as a bencoded string.

### Record

The same record travels everywhere (Vuze DHT, BEP 44, and Kad once the Kad directory carries it).
Largest size: 512 bytes (a Vuze DHT value).

| Field | Size | Content |
|---|---|---|
| version | 1 | `1` |
| stars | 1 | 1 to 5 |
| date | 4 | seconds since 1970, big-endian `u32` |
| author | 32 | the author's ed25519 review public key |
| length | 2 | text length in bytes, big-endian `u16`, 408 at most |
| text | variable | UTF-8, 400 characters at most, no control character (line breaks allowed) |
| signature | 64 | ed25519 of `"partage-avis"` + torrent key (20 bytes) + every byte before the signature |

### Reading

A reader MUST:

1. refuse a record of inconsistent size, of an unknown version, or whose stars are not 1 to 5;
2. check the signature with the author's key **and the key of the torrent read** (a review of
   another torrent does not pass);
3. keep one review per author, the latest;
4. leave out reviews that hold an unwanted word (built-in list and the user's words, after the
   folding of look-alike letters by `SpamTraps`).

The app publishes its reviews again every hour while it runs (a BEP 44 item lives about two hours,
a Vuze DHT value 8 hours).

## List of torrents (LF-14)

- The list is published in pages, each a BEP 44 mutable item under the member's list key, with salt
  `partage-torrents-N` (N from 0), 64 pages at most.
- Value of each page (1000 bytes at most, bencoded dictionary with sorted keys):
  - `n`: number of pages;
  - `t`: list of `[v1 info hash (20 bytes), size (integer), name (UTF-8, 60 bytes at most)]`;
  - `a` (page 0 only): the member's review public key (32 bytes), to read their reviews.
- The list **never** holds a private torrent, nor a torrent kept off the DHT (I2P, DHT off), nor a
  v2-only torrent.
- The shared link is `partagep2p:torrents:` followed by the 64 hexadecimal characters of the list
  key. Publishing is voluntary and off by default (setting `torrentDirectory`); it is done again
  when the list changes and every hour.

### Example

A single page, one torrent of info hash `0102…14`, size 1000, name "a":

```text
d1:ni1e1:tll20:<20 bytes 01 02 … 14>i1000e1:aeee
```

## Link with the Kad directory

A member signed up in the Partage P2P directory ([PP-02](PP-02-annuaire-kad.en.md)) who publishes
their list also gives their list key on their profile, in the `PPdk` tag (64 lowercase hex
characters). Their list is then tied to their directory nickname; the setting's screen says so
before they turn it on. The profile no longer carries that tag as soon as they stop publishing
their list. The profile's "See their torrents" button follows the member and opens their list.

## File roots (LF-17)

So that another user's "Similar" tab finds a torrent holding the same file under another name,
every public hybrid (v1 and v2) torrent of the list says, in the Vuze DHT, under the BEP 52 root of each
of its biggest files (at most 8, of 1 MiB and more): "this file is in that torrent". The value is
put again every 4 hours, like the reviews (a value lives 8 hours in the Vuze DHT), and as soon as a torrent comes into the list. The
Vuze DHT keeps one value per sender and key: when two torrents of the list hold the same file, the
biggest torrent is said.

- Key: the 32 bytes of the root followed by `partage-racine` in ASCII; the DHT target is its SHA-1.
- Value: version (1 byte, 1), v1 info hash of the torrent (20 bytes), total size of the torrent
  (big-endian u64), name length (1 byte) then the name in UTF-8, at most 200 bytes, cut between two
  characters. Any other length, version or an all-zero hash is ignored. When reading, at most
  20 values are kept per root, control and direction characters are taken out of the name, and a
  name holding an unwanted word or a link is left out.

A value is a claim, not a proof: the line is shown as "content announced by another user", never
as "same content", and libtorrent checks every piece once the torrent is added. The tab also shows
the average stars of the reviews of each torrent found (at most 20 torrents, read in the Vuze DHT).
Nothing is looked up when the starting torrent is private, I2P or without DHT, nor for a history
line (its flags are no longer known) or a torrent of the list that may not go out. The local list
is shown at once; the Vuze DHT lookups take 20 seconds at most.

## Private torrents

Nothing goes to a DHT for a private torrent: no review written, no review read (reading would show
interest in that torrent), no line in the list, no file root said or looked up (LF-23).

## Security and privacy

- A review and a list are public: any node of the DHTs can read them. The review key does not give
  the member's eMule identity. It is not anonymous for all that: in the DHT Vuze a value carries the
  contact of whoever wrote it (IP address and port, as every value of that DHT), so the nodes that
  keep the review can tie the review key to that address. In the BitTorrent DHT (BEP 44), the node
  that receives the item sees the sender's address too.
- A review dated more than one day in the future is refused, so that an author cannot keep their
  review on top of the list.
- Reviews holding a link or an unwanted word are left out (the same filter as eMule's); so are the
  names of a followed list holding an unwanted word.
- Pace: a review is put again every hour in the BitTorrent DHT and every 4 hours in the DHT Vuze; a
  changed list is put again at most every 15 minutes, and only its changed pages; a put that failed
  is tried again 15 minutes later.
- A wrong signature, or one valid for another torrent, is left out.
- A node may refuse to keep a value, or keep an old one: the app takes the latest per author.
