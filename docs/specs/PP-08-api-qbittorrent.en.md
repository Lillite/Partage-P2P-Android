# PP-08: qBittorrent-compatible API, known differences

*Version française : [PP-08-api-qbittorrent.md](PP-08-api-qbittorrent.md).*

- **Status**: in service with the web interface (Settings › Web interface), lot 4a (LE-14 to LE-26).
- **Code**: `net-bittorrent/…/bittorrent/qbtapi/` (routes), `net-bittorrent/…/bittorrent/web/` (server,
  sessions, TLS), `app/…/qbt/` (links with the app's search, RSS and settings).
- **Tests**: `QbtPureTest`, `QbtApiEngineTest`, `QbtSearchJobsTest`, `QbtRssBridgeTest`, `WebServerTest`,
  `QbtApiInteropTest` (driven for real by [qbittorrent-api](https://github.com/rmartin16/qbittorrent-api) 2026.11.0,
  "qbittorrent-api" interop job).

Partage P2P answers the qBittorrent 5.3.1 web API (Web API 2.16.2) under `/api/v2/`, so that the apps that
drive qBittorrent (Sonarr, Radarr, nzb360, LunaSea, browser extensions, qbittorrent-api scripts) drive the
phone too. The reference is the
[Web API changelog](https://github.com/qbittorrent/qBittorrent/blob/master/WebAPI_Changelog.md) and the
qBittorrent sources. This document only lists what differs; everything else behaves like qBittorrent.

## Announced versions

| Method | Answer | Why |
|---|---|---|
| `app/webapiVersion` | `2.16.2` | Clients pick their calls from this number. |
| `app/version` | `v` + Partage P2P version | Not passing for a qBittorrent version that does not exist. |
| `app/buildInfo` | libtorrent version, platform `android`, 64 bits; Qt, Boost, OpenSSL and zlib empty | Accurate: the app ships no Qt. |

## Sign-in and rights

- As in qBittorrent: `auth/login` answers 200 "Ok.", 401 "Fails.", 403 while locked out; without a session,
  `/api/v2/` answers 403. Basic (2.15.0) is refused when the one-time code is on.
- **Extra**: read-only API key, and three ways to give it (`Authorization: Bearer`, `X-Api-Key`, `apikey`
  parameter). `app/rotateAPIKey` and `app/deleteAPIKey` only touch the key made through the API; keys made
  in the app stay.
- **Extra**: read-only guest account.
- An address outside the allowed networks has its connection cut before anything is read. Default: local networks,
  loopback and `100.64.0.0/10` (Tailscale-style virtual private networks).
- Like qBittorrent's `web_ui_domain_list`, but closed by default: the host name must be an IP address,
  `localhost`, a `.local` name or a name of the settable list (default `*.lan`, `*.home.arpa`,
  `*.internal`, `*.ts.net`); otherwise 421.
- **Extra**: a read-only caller sees no passkey (addresses cut to scheme and host, a magnet cut to its
  hash and name); `torrents/export` of a private torrent answers it 403.
- HTTPS is **off by default** (as in qBittorrent): many clients refuse a self-signed certificate. When on,
  the certificate key never leaves the Android Keystore.

## Behaviour differences

| Area | qBittorrent | Partage P2P |
|---|---|---|
| `app/shutdown` | quits the program | stops transfers and the service; the app stays open |
| `app/setPreferences` | every preference | the preferences that have a setting in the app, saved; the others are ignored and named in the log; `app/preferences` reads them back with qBittorrent's default |
| Paths (`savepath`, `setLocation`, categories, RSS rules, `save_path`, `sourcePath`) | disk paths | phone paths; a relative path starts from the default folder; a path in the app's private data answers 403; a `renameFile` or `renameFolder` name that would leave the torrent answers 400 |
| `app/setPreferences` `save_path` | default folder | the app's BitTorrent folder, saved |
| `rss/addFeed` without `path` | feed named by its address | feed named by its site ("site (2)" when taken) |
| `rss/setFeedURL` | changes the address | changes the address; a public feed given an address with a key is sealed; a connected site's feed answers 409 |
| RSS folders | real folders | virtual folders: a feed `A\B` is feed `B` in folder `A`; an empty folder is kept in the app |
| Private RSS feed address | full address | never shown: a sealed reference or "privé:host"; the feed key does not leave |
| `search/start` | Python plugins only | the app's merged search (sites, Torznab, lot 3c Python plugins); `plugins=all` or `enabled` keeps the app's choice; a disabled source is not searched even when named |
| `search/installPlugin` | address or file | HTTPS address only, administrator right; same check by the Python extension as in the app, "link" origin recorded |
| Private torrent | — | every app rule applies (no DHT, no peer exchange, original trackers only) |

## Errors

Codes are qBittorrent's (400 missing or bad parameter, 404 unknown torrent or method, 409 conflict,
415 unreadable .torrent file). An unknown method answers 404 "Endpoint does not exist" to a signed-in caller
and leaves a line in the log; without a session, 403 like the rest of the API.
Beyond 16 metadata lookups running, `torrents/fetchMetadata` answers 429.
