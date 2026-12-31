# Security and privacy

*Version française : [SECURITE.md](SECURITE.md).*

This document describes what the app protects, how, and what it does not protect yet. To report a
vulnerability: GitHub's **private reporting** (the repository's "Security" tab, "Report a
vulnerability"), never a public issue.

## Principles

1. **Nothing leaves without the user's consent.** Every function that writes to others or sends to
   an outside service (away message, VirusTotal, shared spam list, IRC rooms, directory, local
   network announcement, index sharing) is off by default.
2. **Protect communities.** Private trackers and their rules (ratio, no peer discovery outside the
   tracker) are respected by design; see below.
3. **No private information in the public repository**: no name of a private tracker or discreet
   community, no passkey, no personal information. A CI check enforces it
   ([ROBOTS.en.md](ROBOTS.en.md), "Origins and privacy").
4. **Absolute prohibitions**: cheating, impersonation, harming a network ([INTERDITS.md](INTERDITS.md)).

## Private torrents and trackers

| Protection | Detail | Evidence |
|---|---|---|
| Recognition | `private` flag (BEP 27) **or** tracker present in the list of known private trackers (`core/…/trackers-prives.txt`, whose changes are flagged by a weekly robot) | `PrivateTorrentTest` |
| No peer leak | DHT, PEX, LSD, holepunch (libtorrent patch 0005) and adding trackers are off for these torrents | `PrivateTorrentTest` |
| Search only | logging in to a private tracker in the search starts no download | `PrivateTrackersSafetyTest` |
| Read-only RSS | automatic download off by default for a private feed, can be turned on feed by feed; 30 min minimum interval, `<ttl>` respected, "Refresh" does not bypass it | `PrivateTrackersSafetyTest` |
| Politeness | one request at a time per site with an account; pause on 429 and 503 doubled from 30 min to 24 h, kept on disk | `PrivateTrackersSafetyTest` |
| Passkeys | private feed addresses and credentials sealed by the Android keystore, private guids hashed | see "Secrets" |

These rules aim to never make the app the cause of a ban (ADR 0008); they cannot guarantee each
site's behaviour.

## Secrets

| Data | Storage |
|---|---|
| Site keys, media database keys, VirusTotal key, private RSS feed addresses, seedbox access | sealed by `KeystoreSealer` (AES-256-GCM, key generated inside the Android Keystore, never exportable) |
| Web interface passwords and its API keys | the passwords are never kept, even sealed: only their salted PBKDF2-HMAC-SHA512 hash (100,000 rounds, 16-byte salt, 64 bytes, qBittorrent's scheme); hashes and keys sealed by `KeystoreSealer` in `webui-secrets.bin`, saved in the encrypted backup; a file from an earlier version is hashed when first read; the old settings field is only emptied once the sealed file reads back the same (LE-8). A password sent with Basic and already checked is recognised by its HMAC under a key drawn at start-up, in memory only; at most two hashes computed at a time, so that a burst of wrong passwords cannot hold the phone. Going back to an earlier app version closes the web interface until a password is chosen again |
| Web interface HTTPS certificate key | EC P-256 key made in the Android Keystore, never exportable; an imported certificate (PKCS#12) is sealed in `webui-cert-importe.bin` (LE-3) |
| Mutable torrents publishing key (BEP 46) | 32-byte ed25519 seed sealed by `KeystoreSealer` in `mutable-cle.bin`, kept by the backups; every published link is signed with it, and every value read from the DHT has its signature checked by the app before use; a private torrent is never published (LF-10, LF-11) |
| Keys of the reviews and of the list of torrents ([PP-09](specs/PP-09-avis-et-listes.en.md)) | drawn from the same sealed seed by SHA-256(seed + use), one key per use, never written in clear; every review read has its signature checked with the key of the torrent read; nothing is written to or read from a DHT for a private torrent (LF-13, LF-14, LF-23) |
| OpenSubtitles key and account (LG-16) | sealed with the media database keys (`medias/cles-medias.bin`), never shown again; « Oublier » erases the key, the account and the token |
| Certificate fingerprint of each Chromecast (LG-13) | private preferences `tele-empreintes` (a fingerprint is no secret): kept at the first contact; a certificate changed afterwards stops playback until the person keeps the new one (a Chromecast renews its own every day or two); « Forget known TVs » erases them. CASTV2 device authentication planned: issue #287 |
| Telegram bot token, e-mail application password | sealed by `KeystoreSealer` in `notify-secrets.bin`, never shown again (LE-47, LE-49) |
| Torznab indexer API key, proxy passwords | sealed field by field by `KeystoreSealer` in the settings JSON (`SealedFields`, DG-13); a plain value left by an older version is sealed at the first write |
| Log | recognised secrets (keys, passkeys, passwords) are masked when written |

## Web interface and qBittorrent-compatible API

- Off by default. When on, it only accepts the allowed networks (default: local networks, loopback,
  `100.64.0.0/10`); any other address has its connection cut before anything is read (LE-6).
- The host name asked must be an IP address, `localhost`, a `.local` name or a name of the settable list
  (default `*.lan`, `*.home.arpa`, `*.internal`, `*.ts.net`): a page of another site reaching the phone by
  DNS rebinding comes under its own name and gets 421.
- 64 connections at most, 16 per address; a request head must arrive within 10 s; the body is only read
  once the caller is known and its rights checked (64 KiB at most without a session, 16 MiB otherwise).
- Every path given through the API (save folder, category, RSS rule, rename, file served, source of a
  creation) stays outside the app's private data; a name inside a torrent cannot leave it (`..` refused).
- A read-only account (guest, read-only key) never sees a passkey: tracker, feed and link addresses keep
  only their scheme and host, a magnet its hash and name; a private torrent's .torrent is refused to it.
- Administrator and guest (read-only) accounts, optional one-time code, growing lockout after 5 failures
  (1 min doubled up to 60 min), sign-in log (LE-11).
- 32 random byte API keys, shown only once, full or read-only (LE-5). A key never goes in an address:
  prefer the `Authorization: Bearer` or `X-Api-Key` header.
- Writes by cookie or Basic need `Origin` or `Referer` equal to `Host` (CSRF, LE-10).
- Headers: Content-Security-Policy with no outside source, `X-Frame-Options: DENY`, `nosniff`,
  `same-origin` (no referrer to another site; `no-referrer` would make the sign-in form send `Origin: null`, refused), `no-store` for the API, HSTS over HTTPS (LE-9).
- Optional HTTPS on the same port, TLS 1.2 and 1.3 only, SHA-256 fingerprint of the certificate shown in
  the app to check it in the browser (LE-3). The address of a private RSS feed is never returned by the
  API ([PP-08](specs/PP-08-api-qbittorrent.en.md)).
- The web page (LE-28 to LE-34) runs no inline script or style: the CSP is
  `script-src 'self'; style-src 'self'`, and no text coming from the phone (torrent, feed or file name)
  is read as HTML. A secret of the settings is never sent to the page.
- Temporary link (LE-35, LE-36): a 128-bit random token in the address `/s/<token>`, compared in constant
  time and never written to the log, valid until its date (366 days at most) or its number of downloads,
  revocable; an unknown, revoked or expired link gets the same 404 answer. Only an account that may write
  sees the links. The count goes by the bytes really sent: a download counts each time an address has
  received as many bytes as the file holds, however they were asked; a HEAD, a messaging app's preview
  or a refused range count nothing. A limited link has a budget of bytes for everyone together: its
  number of downloads times the file's size, plus a margin for resumes (a tenth of the file, at least 64 KiB, always under one file);
  once the number is reached, the link closes.
  Each answer books its bytes, and the booking is written to the disk before they leave: neither
  simultaneous requests, nor a crash, nor a restart yield more whole copies than the count. What a cut
  answer did not send goes back to the budget. A preview spends only its bytes and blocks nobody. A
  file changed since the link was made is no longer served (410).
- Only the administrator opens a link "to every network". It lets an address outside the allowed
  networks in for this link only: before any other check, any other address asked answers it 404 (never
  405 or 421), those addresses have their own places (8 connections, 2 per address) and never take the
  local network's; once no such link is valid, they are cut again before anything is read.

## Remote clients (qBittorrent, Transmission, another phone)

- The « Remote clients » page (LE-37 to LE-45) goes through the same HTTP client as the rest of the app:
  proxy, VPN cut and I2P guard respected; plain HTTP only on the local network, with a warning on screen
  (HTTPS advised).
- A certificate the phone does not know (self-signed, as on a NAS) is refused and its SHA-256 fingerprint
  is shown. Once the user trusts it, that certificate is accepted for that client, host name included
  (the fingerprint is the check); any other certificate the phone does not know is refused with the word
  « changed », and the screen then advises not to accept (the main button is « Cancel », replacing the
  fingerprint takes a ticked box). A certificate the phone recognises (public authority) is still accepted
  with the usual host name check, and is not pinned (LE-44).
- Passwords and API keys stay sealed by `KeystoreSealer` like the seedboxes'; the accepted fingerprint is
  kept with the client's entry and follows the full backup.
- The finish notification only asks the clients where the option is ticked (off by default), every
  5 minutes.

## Remote notifications (Telegram, e-mail)

- Everything is off until the user sets up their own bot or their own account (LE-46).
- The bot token and the application password are sealed by `KeystoreSealer` in `notify-secrets.bin`,
  never shown again, never written to the log (their `toString` is masked); a network error message
  that would hold the API address (hence the token) is replaced (LE-47).
- Messages hold no tracker address, no passkey, no link: addresses and any run of 24 or more
  alphanumeric characters are removed; torrent names are only sent if the user turns it on (off by
  default) (LE-51).
- The bot only obeys the chosen private conversation (never a group, whose members could all
  command); a message from anywhere else is ignored and logged, one line per conversation and per hour.
  Messages sent while the app was closed are never run. `/add` only accepts a magnet link. `/list`
  gives the torrent names even with the names option off: it is an explicit request, from your own
  conversation only (LE-48).
- E-mail: STARTTLS is required when chosen (a server that does not offer it is refused, never a fallback
  to plain text), the certificate name is checked, addresses holding a line break are refused (SMTP
  command injection) (LE-49).
- Telegram goes through the app's HTTP client; e-mail opens its own connection (system DNS) after
  checking the VPN kill switch. Nothing leaves during a cut: notices wait (6 h at most) without spending
  a try, and the cut is told once the VPN is back (LE-50).
- The diagnostic report holds neither the e-mail addresses nor the Telegram conversation.

## BiglyBT chat and IRC announces

- Chat (LF-18, LF-20): each room has its own identity (ECDSA signing key) and its own nickname,
  sealed by `KeystoreSealer` in `chat-biglybt.bin` (kept by the backups); nothing ties two rooms.
  As in BiglyBT, a room's key comes from its name, which is public: a room is not private. Others' messages are checked by their signature, blocked authors and unwanted
  words are hidden; a link (magnet, ed2k, web) opens only after a confirmation (the add screen, or
  the real address shown first).
- A download's room never exists for a private torrent, an I2P one or one without a v1 hash
  (LF-23); it is not kept from one start to the next. I2P rooms (LF-19) are not open yet
  (ticket #283).
- IRC announces (LF-21, LF-22): TLS connection with the certificate's name checked (plain text only
  exists if the user turns TLS off themselves). The account key, the server password and the NickServ
  password are sealed in `irc-annonces.bin`. A torrent's link is built with https only when the
  definition requires it. The app never writes in the announce channel: it only sends the
  identification and the commands the definition plans (invitation), then listens. During a VPN
  cut nothing is sent, not even the server password.

## Bug reports and diagnostics

- `ReportScrubber` removes from a report: keys, passkeys, passwords, IP addresses, file names,
  hashes, nicknames, friend identifiers, message contents. Leak tests (`ReportScrubberTest`) check
  each category.
- Each submission asks for the user's consent after a preview. The report goes through a
  Cloudflare Worker relay and becomes a public GitHub issue; no telemetry service (ADR 0007). No
  token in the APK.

## Network

| Protection | Detail |
|---|---|
| IP filter | lists in eMule format (`ipfilter.dat`), static ranges, allow list; bans |
| Anti-leecher | detections (nickname theft, fake mods, source exchange abuse) that only stop **our** upload, never a download |
| VPN | eMule can be bound to the VPN interface; VPN Guard checks the country of the public address (Cloudflare `cdn-cgi/trace`); IPv6 extensions and NAT traversal are off under VPN |
| Obfuscation | eMule protocol encryption; MSE/PE for BitTorrent |
| Less safe eMule servers | usurpers, seized or dead addresses, fake servers of the IP filter: shown with their reason, never used on their own; connection only when the user picks one, after a warning; the list of shared files is not published to them, except to those the user added (setting on by default); the server.met export leaves them out; no status request unless the user agrees (SV requirements, [ORIGINES](ORIGINES.md#sv)) |
| Playing on the TV (LG-12 to LG-15, LG-19, LG-20) | the stream for the TV (`CastStream`) only exists while it plays: opened on the phone's address in the TV's network (never a VPN interface, never a TV outside the local network), it cuts before any byte every connection from another address than the chosen TV's, and each path carries a random 128-bit token of its own session; relaying a file still downloading only reads the phone's local stream (127.0.0.1); DLNA descriptions are read without DOCTYPE and their control addresses must stay on the same device; the Chromecast is reached in TLS, its certificate kept at the first contact; every socket to the TV (TLS, SSDP, SOAP, description) is bound to the Wi-Fi or Ethernet network, so a VPN never carries it; if the VPN forbids that binding, the TV is only reached when that VPN lets the local network through (its most precise route to the TV), otherwise nothing is sent and the reason is said; a DLNA `URLBase` naming another host is ignored and SOAP only goes to the local network; leaving the player closes the stream and the TV |
| Online subtitles (LG-16, LG-19, LG-20) | through the common HTTP client: VPN cut-off applied (the search waits), HTTPS only to the Internet; search by hash first (no name sent); for a file of a private torrent, searching by name needs a box ticked each time |
| Tribler network | search read in the clear by the 20 peers that receive it, with the IP address (said on screen); answers to others only from torrents learned on Tribler, never our downloads nor a private torrent; Ed25519 signature checked on each message and each signed entry; LZ4 frames bounded to 4 MiB, packets to 1,500 bytes; answers only to peers whose address is proven, within a byte budget per address (no amplification); bootstrap DNS names resolved only while the gate lets traffic out; socket bound to the interface chosen for BitTorrent (VPN); node stopped by the kill switch, a proxy or the anonymous mode, and gate closed to any send during the cut; identity sealed by the Android Keystore ([PP-10](specs/PP-10-tribler.en.md)) |
| Tribler's anonymous tunnels | anonymous torrents (never a private one) in libtorrent sessions of their own, behind the tunnels' local SOCKS5, uTP only, without TCP, LSD, UPnP, NAT-PMP, announced address or web seed: no leak outside the circuit; a torrent without ready tunnels waits and is added nowhere else; relay and exit for others off by default, then only on Wi-Fi and while charging, with a ceiling; the exit is a setting of its own, its risk stated on screen; searches through a circuit under a key drawn for each one, directly only with no circuit within 15 s (said on screen); Tribler's Rust engine built by us (pinned versions) ([PP-11](specs/PP-11-tunnels-tribler.en.md)) |
| Partage P2P extensions | sent to recognised clients ([specs](specs/README.en.md)); sent and accepted only after a Hello that proves a Partage P2P client; recognition still does not authenticate (a client can imitate it); IPv6 goes through the IP filter |

## App and updates

- **Fixed signature**: every APK is signed with the same key; the built-in update refuses an APK
  signed with another key and checks the fingerprint (ADR 0011).
- **Isolated signing key**: the build signs with a throwaway key; the real key is read only by the
  "signature" job of `build.yml`, where no Gradle, plugin or library runs. It checks that the content of
  each APK has not changed. If GitHub published no checksum for an update, nothing installs by itself:
  the app says so and the user decides.
- **Checked libraries**: each file Gradle downloads must have the SHA-256 checksum written in
  `gradle/verification-metadata.xml`, otherwise the build stops.
  Only separate analysis tools (CodeQL, dependency graph, SBOM), of which nothing enters the APK, merely warn.
- **RAR extension**: separate APK (UnRAR licence), signature permission, password never logged,
  the app creates each file (path guards) (ADR 0006).
- **Python extension** (LD-39, qBittorrent search plugins): separate APK **without the Internet
  permission** (Android refuses every connection), signature permission checked on every message.
  Every request of a plugin is made by the app: HTTPS only to the Internet (HTTP asked over HTTPS),
  `.i2p` sites through the I2P router only, this phone and the local network refused unless allowed
  plugin by plugin (checked on the address really reached, on every redirection, short forms such
  as `127.1` and `0.0.0.0` included), cookies per search; the app itself counts the requests (120
  per search, 8 at a time), the results (5,000) and the size of answers (8 MB). Code, sent forms
  and files go through pipes, never through the binder buffer. A local address is refused
  **before** the connection opens (guarded socket factory), then checked again on the real
  connection. Plugins allowed on the local network run in a **separate process** (`:reseau_local`)
  with their own Python and their own folders: they never see the searches of the others. Both processes remain the same Android app (same system account): the separation covers the interpreter and the working folders, not file permissions. A stuck plugin is stopped at
  its deadline, then the process is killed. **Known limits**: plugins without local access share
  one Python; one of them can act on the searches of the others while they run (the consent dialog
  says so). A refused plugin has already been loaded once to be shown: Python then starts afresh.
  If a non-direct **system proxy** is set on the phone, the app cannot see the final address that
  proxy reaches: the local-network refusal then applies to the name asked, not to the address the
  proxy resolves.
- **Supply chain**: native sources checked by SHA-256 or commit, pinned actions, dependency
  review, CodeQL, Scorecard, MobSF audit of the APK ([ROBOTS.en.md](ROBOTS.en.md)).

## Known and explained alerts

| Alert | Explanation |
|---|---|
| CodeQL: SHA-1 in the fingerprint tool | hash computed at the user's request (comparison with a site), not a protection |
| CodeQL: no certificate pinning in the updater | security comes from checking the APK signature; pinning GitHub's certificates would break updates when they are renewed |
