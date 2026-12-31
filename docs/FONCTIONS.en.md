# Functions by network and by screen

*Version française : [FONCTIONS.md](FONCTIONS.md).*

Map of the functions as they appear in the app (the app's interface is in French; tab and screen titles
are given in French with a translation, items inside a screen are translated only: the French
names are in [FONCTIONS.md](FONCTIONS.md)). For the origin of each function, its exact status and the PR
that delivered it, look up its identifier in [ORIGINES.md](ORIGINES.md) ([reader's guide](ORIGINES.en.md)); for each setting and its
default value, see [REGLAGES.md](REGLAGES.md) ([reader's guide](REGLAGES.en.md)). The identifier families cited here (ED, MOD, BT, BU,
CF…) are explained at the top of ORIGINES.md.

## Tabs

The bottom bar shows 1 to 5 pages, in the order the user chooses (Réglages › Application,
batterie et stockage › Ordre des onglets et barre du bas — Settings › App, battery and storage ›
Tab order and bottom bar), then a fixed **Plus** (More) button that opens every other page. By
default: **Accueil** (Home), **Flux** (Feeds), **Torrents**, **eMule**, the fifth place being kept
for the next network; **Recherche** (Search), **Réglages** (Settings), **Mes fichiers** (My files)
and **Tous les transferts** (All transfers) sit behind **Plus** or are opened by the Home cards.
The opening tab is adjustable (Home by default). Each network has its **Outils** (Tools) and
**Réglages** (Settings) sub-tabs (settings grouped by family: Profile, Connection, Rates,
Security, Automation, Advanced). The universal search of the Settings finds any page and any
setting by its name. Families: BB, OA.

### Accueil (Home)

Cards: networks (state and start of eD2k, Kad, BitTorrent, I2P), transfers in progress, speeds,
messages, all transfers, my files, free space. Families: CF (lot S).

### Recherche (Search)

| Function | Where | Families |
|---|---|---|
| Simultaneous unified search: eD2k servers, Kad, public sites, Cardigann engine (Prowlarr and Jackett definitions), Torznab indexers, local and shared DHT index, media databases | search field | SE, RE, ED |
| Results merged by content, flagged (already here, shared, known fake, suspicious) | result list | ED, RE |
| "Sites" window: public, private, others; filter; select all | Sites button | RE |
| On-demand pages, sorting, hide what is already here, saved filters | result bar | CF (lot R) |
| Work page (film, series, anime) from media databases | tap on a work | RE, CF |
| Wider work search (more databases, retry without accents, article or subtitle) and file search under every title and language of the work | Œuvres › work page › "Titres cherchés ensemble" | OE |
| Language of each title of a work, "Langues de recherche" chips (all, none, original, one per language), default languages in the settings, files in those languages only | Œuvres › work page; Œuvres › media databases | OE |
| Exact search, on or off at each search (exact phrase, all words, same title; accents, case), left-out results shown on the spot, "Les noms doivent contenir" filter | "Exacte" chip; Filters | OE |
| Search history (deletable, can be turned off) | search field | RE |
| Saved searches, wish list and followed series | Recherche › Liste de souhaits | ED, CF |
| Voice search, multiple selection | search bar | CF |

### Flux (Feeds)

Sub-tabs: **Tout** (all), **Alertes** (alerts), **Flux** (feeds), **Règles** (rules).

| Feature | Where | Families |
|---|---|---|
| Unified, de-duplicated list of everything that arrives (torrent RSS feeds, new items from DHT, Kad and sites), full-text search, filters saved as views, sorting, read / unread, favorites | Flux › Tout (all) | FX |
| Item sheet and its actions (download, save or share the `.torrent`, search elsewhere) | tap on an item | FX, BU |
| "Tell me when it comes out" alerts | Flux › Alertes | FX |
| Feeds (adding with type detection and preview, folders, pause, OPML, health), automatic download rules (live preview, quality profiles, quotas, decision log; off for private feeds) | Flux › Flux (feeds) and Flux › Règles (rules); « Gérer les flux et les règles » (manage feeds and rules) button | FX, RE |

### Torrents

Sub-tabs: **Torrents**, **Pairs et envois** (peers and uploads), **Statistiques** (statistics),
**Journal** (log), **DHT**, **Outils** (tools), **Réglages** (settings).

| Function | Where | Families |
|---|---|---|
| Torrent list, filters, bulk actions | Torrents tab | BT, BU |
| Torrent page: Infos, Fichiers (files), Pairs (peers), Trackers, Pièces (pieces) | tap on a torrent | BT, BU |
| Adding a magnet or a `.torrent` (preview, file choice, presets) | share to the app, Add button | BT, BU |
| Save or share the `.torrent`, copy the magnet | torrent menu | BU |
| Creating v1, v2 and hybrid torrents | Torrents › Outils › Créer un torrent | BT |
| Download history | Torrents tab | BU |
| Public trackers added automatically (catalogue), rested when they fail | Torrents › Outils › Trackers publics | T |
| Private trackers: login for search only | Recherche › Sites › Comptes | RE |
| RSS feeds and automatic download (off for private feeds) | Flux › Gestion des flux et règles | RE, FX |
| Seedbox | Torrents › Outils › Seedbox | SB |
| Raw libtorrent settings editor | Torrents › Réglages › Avancé › Éditeur brut libtorrent | BU |

### eMule

Sub-tabs: **Transferts** (transfers), **Partagés** (shared), **Envois** (uploads), **Serveurs**
(servers), **Kad**, **Clients**, **Statistiques** (statistics), then **Outils** (tools: eMule status, assistant) and **Réglages** (settings, by family).

| Function | Where | Families |
|---|---|---|
| Downloads: sources, parts, priorities, categories, ratings and comments, file check | Transferts | ED, MOD |
| Shared files: rating and comment published (eD2k and Kad), priorities | Partagés | ED, MOD |
| Upload queue, credits, anti-leecher | Envois | ED, MOD |
| Server list (simple and expert), connection, global search | Serveurs | ED, SE |
| Kad: state, contacts, firewall, buddy | Kad | ED |
| Clients met, private notes, actions on a source (message, files, friend, ban) | Clients | MOD |
| Messaging (bubbles, receipts, attachments, send queue), Spam folder, blocks, friends | Clients › Messages, Spam, Amis; Messages card on Home | CF (lot M), MOD |
| Directory of Partage P2P users, rooms | Clients › Annuaire Partage P2P | MOD, CF; [PP-02](specs/PP-02-annuaire-kad.en.md) |
| Scheduler, reduced speed | Torrents › Réglages › Automatisation › Vitesse réduite et planificateur | MOD |
| IRC chat (off by default) | IRC sub-tab once turned on | MOD |
| Statistics and graphs | Statistiques | ED, MOD |

### Réglages (Settings)

all networks (every network and sub-network: BitTorrent, I2P and the i2pd router, eMule, Kad, IRC, directory…, on or off, its real state and a check for each, family RX), BitTorrent profile, networks and sources, eMule, finished files, public and private trackers, IP
filter and banned peers, RSS feeds, wish list and series, seedbox, create a torrent, file hashes,
my files, all transfers, space used, trash, backup, statistics, app, battery and storage (theme,
opening tab, tab order, battery optimisation), health centre (one table of how each network, the ports,
the VPN, the space, the battery and the permissions stand, "repair everything", and its Diagnostic part:
keep the app alive, log, crashes and reports, a single page: diagnostic file with chosen contents, saved to Downloads or shared, crash reports, app health,
bug report, live log), updates, what's new, help and glossary, origins, projects and licences
(read from [ORIGINES.md](ORIGINES.md) and [PROJETS.md](PROJETS.md), copied into the app at build
time), replay the start-up assistant.

## Cross-cutting functions

| Area | Functions | Families |
|---|---|---|
| Finished files | name cleaning, sorting into folders, archive extraction (zip, 7z, tar…), encrypted RAR through the separate extension, danger check, VirusTotal (off by default), hidden trash never shared | CF (lot F) |
| Notifications and Android | per-download notifications, quiet hours, quick tiles, shortcuts, widgets, start at boot, foreground service | CF (lot N) |
| Diagnostics | structured log, native crashes and ANRs, anomalies, scrubbed report sent with consent, single page and file with chosen contents | JR, JD |
| Updates | check of GitHub releases, signature verified, notes shown | CF (lot N) |
| Between app users | recognition, IPv6, NAT traversal, local network, shared index | [specs](specs/README.en.md) |
