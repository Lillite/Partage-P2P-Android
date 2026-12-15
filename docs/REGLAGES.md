# Réglages de Partage P2P

*English: [reader's guide](REGLAGES.en.md).*

Document **généré depuis le code** par `.github/scripts/reglages.py` : chaque réglage, son type, sa valeur
par défaut telle qu'écrite dans le code, et ce qu'il fait. Le contrôle `reglages.py` échoue à chaque pull
request si ce document ne correspond plus au code ; pour le mettre à jour :
`python3 .github/scripts/reglages.py --ecrire`.

## Comment les réglages sont gardés

- Les réglages des écrans Réglages forment un seul objet `UserSettings` (Kotlin, `@Serializable`), enregistré
  en JSON dans les préférences privées de l'appli (`Prefs.kt`, clé `v1`). Une clé inconnue d'une version plus
  récente est conservée telle quelle (`keepUnknownKeys`) : revenir à une version antérieure ne perd rien.
- Quelques états propres à une fonction sont gardés à part, dans d'autres préférences privées, et ne sont
  pas des réglages au sens de ce document : démarrages programmés, état de la messagerie, quota de données
  mobiles. Les clés d'API, passkeys et identifiants des sites, bases de médias, flux RSS, seedbox et
  VirusTotal sont scellés par le coffre Android ; les mots de passe de l'interface web et du proxy et la clé
  d'un indexeur Torznab ajouté à la main sont pour l'instant dans `UserSettings`, en clair dans les
  préférences privées de l'appli.
- **Valeurs par défaut au maximum utile** (règle du mainteneur, 9 déc. 2026) : sources, pairs, connexions,
  recherches et débits sont réglés au plus haut sans risque pour le téléphone ; seuls restent les garde-fous
  réels (mémoire, nombre de sockets, bannissement par les serveurs et les trackers).
- **Migrations** : `migrate()` applique une seule fois aux réglages enregistrés avant le 9 déc. 2026 les
  nouvelles valeurs (`EmuleSettings.unlimited()`, `withSources()`, `UserSettings.maxed()`), sans toucher
  une valeur que l'utilisateur avait changée.
- **BitTorrent** : `bt` vaut `null` jusqu'au premier lancement, qui choisit un profil selon la mémoire du
  téléphone (`BtProfile.recommended` : « Vitesse maximale » à partir de 7 Go, sinon « Équilibré »). Chaque
  profil part des valeurs par défaut ci-dessous et en change certaines (tableau des profils).
  L'éditeur expert de l'appli permet aussi de régler n'importe quel réglage de libtorrent par son nom
  (`rawOverrides`).
- La colonne « Description » reprend le commentaire du code (en anglais) quand l'appli n'affiche pas
  d'aide pour ce réglage ; « — » : pas de commentaire, le nom suffit.

## Réglages généraux (`UserSettings`, 71 réglages)

Où : Réglages (écran principal) et ses sous-pages. Code : `app/src/main/kotlin/fr/lillite/partage/Prefs.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `wifiOnly` | `Boolean` | `false` | — |
| `poorLink` | `Boolean` | `false` | — |
| `theme` | `String` | `"system"` | "system", "light" or "dark". |
| `dynamicColor` | `Boolean` | `true` | Material You colours from the wallpaper (Android 12 and later). |
| `display` | `DisplaySettings` | `DisplaySettings()` | Text size, interface scale, compact mode, accent colour and the rest of Réglages › Apparence (cahier AF). |
| `keepAwake` | `Boolean` | `true` | Keep the processor (and Wi-Fi) awake while something transfers, screen off. Off: Android may put the phone to sleep and transfers slow down or stop until it wakes, but the battery lasts longer. |
| `privateLockScreen` | `Boolean` | `false` | Lock screen: messages and file names hidden in notifications (CF-71). |
| `appLock` | `String` | `"OFF"` | App lock (CF-78): « OFF », « APP » or « MESSAGES » (LockMode); off by default. |
| `appLockDelayS` | `Int` | `30` | Seconds away before the lock is asked again (0: each time). |
| `secureScreen` | `Int` | `0` | Protected screen (CF-79): 0 off, 1 preview hidden in the recent apps, 2 screenshots blocked too. |
| `encryptPrivate` | `Boolean` | `true` | Private data written encrypted with the Keystore's key (CF-80): conversations, friends, histories, wishes. |
| `vpnKillSwitch` | `Boolean` | `false` | One kill switch (CF-83): VPN down, BitTorrent, eMule and the sites' search stop together. Off: only for VPN users. |
| `chargingOnly` | `Boolean` | `false` | Pause every transfer while the phone is not charging. |
| `lowBatteryPercent` | `Int` | `0` | Pause every transfer below this battery level when not charging; 0 (« Jamais », the default) turns the rule off. |
| `ipv6Firewall` | `Boolean` | `true` | Ask the box to let incoming IPv6 connections through to our ports (UPnP IGD 2, PCP). |
| `startOnBoot` | `Boolean` | `true` | Start the transfer service when the phone boots: transfers go on after a restart. |
| `webUi` | `Boolean` | `false` | Remote control page for a computer on the same network. |
| `webUiPort` | `Int` | `8080` | — |
| `webUiPassword` | `String` | `""` | — |
| `webUiGuestPassword` | `String` | `""` | Guest account of the web interface: read only (empty: none). |
| `webUiTotp` | `Boolean` | `false` | Web interface (CF-84): one-time code of an authenticator app asked after the password (secret kept sealed). |
| `webUiLoginAlert` | `Boolean` | `true` | Web interface (CF-84): a notification on the phone at each sign-in, and after failed attempts. |
| `bt` | `BtSettings?` | `null` | Every BitTorrent engine setting; null until first launch picks the profile that suits the phone. |
| `bittorrent` | `Boolean` | `true` | — |
| `ed2k` | `Boolean` | `true` | — |
| `kad` | `Boolean` | `true` | — |
| `emule` | `EmuleSettings` | `EmuleSettings()` | — |
| `internetArchive` | `Boolean` | `true` | — |
| `fluxLiveMode` | `String` | `"continu"` | DG-31: how the Flux reads the sites of its « En direct » sources (public sites, PeerTube, Internet Archive, and account sites when turned on): « continu » in the background too, at a polite rhythm; « ecran » only while the live screen is open; « coupe » never. |
| `fluxLiveMinutes` | `Int` | `15` | DG-31: minutes between two readings of one site in the background (never below the site's own rhythm: 15 min public, 30 min with account). |
| `peertube` | `Boolean` | `true` | PeerTube videos through Sepia Search (the shared index of PeerTube servers), downloaded by their torrent. |
| `indexers` | `List<Indexer>` | `emptyList()` | — |
| `disabledSources` | `Set<String>` | `emptySet()` | Built-in public catalogues the user switched off, by name. |
| `btFolder` | `String` | `""` | Where BitTorrent downloads go by default; empty: the phone's public Download folder. |
| `emuleFolder` | `String` | `""` | Where eMule downloads go; empty: Download/eMule. eMule shares everything in its folder, so it gets its own sub-folder: the rest of Download is not shared. |
| `favoriteFolders` | `List<String>` | `emptyList()` | Folders the browser shows first (absolute paths). |
| `recentFolders` | `List<String>` | `emptyList()` | — |
| `detailedLog` | `Boolean` | `false` | Detailed log: every libtorrent alert and HTTP request too (bigger files). |
| **Search** | | | |
| `searchEmule` | `Boolean` | `true` | Network selector of the search screen (Tout = both), remembered between searches. |
| `searchBittorrent` | `Boolean` | `true` | — |
| `emuleSearchMode` | `String` | `"all"` | eMule search: "all" (server, global, Kad), "server", "global" or "kad". |
| `blockedWords` | `List<String>` | `emptyList()` | Results whose name holds one of these words are never shown (ED-25). |
| `hideFakes` | `Boolean` | `false` | Hide fakes and suspects instead of showing them in red. |
| `liveSearch` | `Boolean` | `true` | The open search keeps asking its sources for files published since, at a careful rhythm. |
| `showOrigins` | `Boolean` | `true` | Each result shows the sites and networks that gave it (« Trouvé sur »). |
| `searchHistoryOff` | `Boolean` | `false` | The searches typed are not kept (history off); what was kept stays until cleared. |
| `mediaDbsOff` | `Set<String>` | `emptySet()` | Media databases (works search) the user switched off; the others are asked when they have their key. |
| `imdbFiles` | `Boolean` | `false` | IMDb's own files, kept on the phone: an option, off by default, fetched on Wi-Fi only. |
| `savedSearchHours` | `Int` | `6` | Saved searches with an alert are checked this often, in hours. |
| `searchSort` | `String` | `"RELEVANCE"` | Order of the result list (CF-37): a [fr.lillite.partage.core.search.ResultSort] name. |
| `hideOwned` | `Boolean` | `false` | Results already here (shared, downloading, downloaded, deleted since) are hidden (CF-38). |
| `wishHours` | `Int` | `6` | Wishes and followed series are searched this often, in hours (CF-43, CF-44). |
| `savedFilters` | `List<fr.lillite.partage.wishes.SavedFilter>` | `emptyList()` | Search filters saved under a name (CF-40). |
| `startOnOpen` | `Boolean` | `true` | Start the networks as soon as the app is opened (screen shown), not only at the first search or download. On by default: without it the Home screen stayed on « démarrage en cours… » until the user did something. |
| **Socle** | | | |
| `clipboardLinks` | `Boolean` | `true` | A magnet or ed2k link copied elsewhere is offered when the app comes back (CF-31). |
| `startTab` | `String` | `"search"` | Tab shown when the app opens (CF-57): one of [Tabs.ALL]. |
| `tabOrder` | `List<String>` | `Tabs.ALL` | Order of the bottom tabs (CF-57); missing ones are added at the end. |
| `barVersion` | `Int` | `0` | 1 once [tabOrder] went through [Tabs.migrate] (the « Flux » page and « Plus »), done once only. |
| `onboardingDone` | `Boolean` | `false` | The first-launch assistant was completed or skipped (CF-55). |
| `newsSeen` | `List<String>` | `emptyList()` | Titles of the « Nouveautés » sections already shown (CF-60). |
| **Notifications et Android** | | | |
| `transferNotifications` | `Boolean` | `true` | One notification per running download, with progress, Pause and Open (CF-32). |
| `liveUpdates` | `Boolean` | `true` | Android 16 and later: downloads as live updates in the status bar and on the lock screen (CF-69). |
| `quietHours` | `Boolean` | `false` | Quiet hours (CF-70): notifications silent between [quietFrom] and [quietTo] (minutes of the day), a summary after. |
| `quietFrom` | `Int` | `23 * 60` | — |
| `quietTo` | `Int` | `7 * 60` | — |
| `autoUpdateCheck` | `Boolean` | `true` | Look for a new version on GitHub once a day (mise à jour intégrée). Sends nothing about the user. |
| `preReleases` | `Boolean` | `true` | Offer test versions (pre-releases) too: every published version is one until v1.0.0. |
| `autoDownloadUpdate` | `Boolean` | `true` | Download a new version as soon as it is found (installation still asks, unless Android allows it silently). |
| `files` | `FilesSettings` | `FilesSettings()` | What happens to finished files (lot F). |
| `btTab` | `BtTabSettings` | `BtTabSettings()` | The BitTorrent tab: list layout, units, notifications (lot 1a, LA-4, LA-14 to LA-21). |
| `defaultsRev` | `Int` | `0` | 1 once the defaults of 9 Dec. 2026 (« tout à fond ») were applied to settings saved before ([maxed]); 2 once the DHT routers added that day were given to them. |

## eMule (eD2k et Kad) (`EmuleSettings`, 189 réglages)

Où : Réglages › eMule ; champ `emule` de UserSettings. Code : `app/src/main/kotlin/fr/lillite/partage/Prefs.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `onMobile` | `Boolean` | `true` | eMule on mobile data (on: everything at full by default, maintainer's rule of 9 Dec. 2026; CGNAT often gives a low ID). |
| **Connection** | | | |
| `tcpPort` | `Int` | `0` | TCP port; 0 until the first start picks one at random (10000–60000). |
| `udpPort` | `Int` | `0` | UDP port (Kad, UDP sources, global search); 0 = TCP + 10. |
| `portMapping` | `Boolean` | `true` | Open the ports on the home router (UPnP, NAT-PMP, PCP). |
| `networkMode` | `Int` | `0` | Networks eMule runs on: 0 Wi-Fi and (if allowed) mobile data, 1 Wi-Fi only, 2 mobile data only. |
| `maxConnections` | `Int` | `2_000` | — |
| `newConnectionsPer5s` | `Int` | `100` | — |
| `halfOpen` | `Int` | `100` | — |
| `connectTimeout` | `Int` | `30` | Seconds: to open a connection, and of silence before a client is dropped. |
| `idleTimeout` | `Int` | `40` | — |
| `servers` | `Boolean` | `true` | Servers at all; off = Kad only. |
| `autoConnect` | `Boolean` | `true` | — |
| `favoritesOnly` | `Boolean` | `false` | — |
| `secondaryWifi` | `Int` | `3` | — |
| `secondaryMobile` | `Int` | `3` | — |
| `globalSearch` | `Boolean` | `true` | — |
| `udpSources` | `Boolean` | `true` | — |
| `updateListOnStart` | `Boolean` | `true` | — |
| `listUrls` | `List<String>` | `fr.lillite.partage.ed2k.ServerList.DEFAULT_URLS` | — |
| `offeredListUrls` | `List<String>` | `emptyList()` | Default list addresses already offered to this install (see [withSources]). |
| `lastListUpdate` | `Long` | `0` | Unix time (ms) of the last list update, shown on the Servers screen. |
| `addAnnouncedServers` | `Boolean` | `true` | — |
| `maxServerFails` | `Int` | `5` | Dead servers are removed after this many failures in a row (0 = never). |
| `blockedServers` | `List<String>` | `emptyList()` | Server names or addresses the user blocks (a "*" matches anything). |
| `showServerMessages` | `Boolean` | `true` | — |
| `wifiFavorites` | `Set<String>` | `emptySet()` | Servers tried first on Wi-Fi and on mobile data (by host:port). |
| `mobileFavorites` | `Set<String>` | `emptySet()` | — |
| **Sharing and upload** | | | |
| `shareFolders` | `List<String>` | `emptyList()` | Folders shared besides finished downloads: Storage Access Framework tree URIs. |
| `shareSubfolders` | `Boolean` | `true` | — |
| `shareExclude` | `List<String>` | `emptyList()` | Extra exclusion patterns (* and ?), on top of the built-in ones (.part, .tmp…). |
| `shareIncomplete` | `Boolean` | `true` | Share the verified parts of files still downloading (eMule does, it helps rare files). |
| `hashOnlyCharging` | `Boolean` | `false` | Hash new shared files only while charging (MD4 + AICH reads the whole file). |
| `uploadEnabled` | `Boolean` | `true` | — |
| `uploadOnMobile` | `Boolean` | `true` | Upload on mobile data (eMule credits: who sends gets more). |
| `uploadLimitWifi` | `Int` | `AUTO_LIMIT` | Upload limits in KiB/s; 0 = no limit. On Wi-Fi, [AUTO_LIMIT] = 80 % of the line's capacity. |
| `lineDownKb` | `Int` | `0` | Line capacity in KiB/s, given by the user; 0 = the measured one (speed test on Wi-Fi). |
| `lineUpKb` | `Int` | `0` | — |
| `uploadLimitMobile` | `Int` | `0` | — |
| `downloadLimitWifi` | `Int` | `0` | Download limits in KiB/s; 0 = no limit. |
| `downloadLimitMobile` | `Int` | `0` | — |
| `crossLimits` | `Boolean` | `false` | eMule's 1:3 / 1:4 rule: a small upload limit caps the download (off: the download is never held back). |
| `schedule` | `List<String>` | `emptyList()` | Scheduler rules, one per line (Schedule.encode). |
| `speedSense` | `Int` | `1` | Adaptive upload: 0 off, 1 latency (USS), 2 whole device (NAFC). |
| `pingTolerance` | `Int` | `80` | Extra latency allowed over the quietest one, ms (USS). |
| `flags` | `Boolean` | `true` | Country flags of clients and servers (local DB-IP base, updated monthly on Wi-Fi). |
| `pingHost` | `String` | `"1.1.1.1"` | Host pinged by USS: past the router, so that the modem's queue shows. |
| `uploadSlots` | `Int` | `0` | Upload slots; 0 = automatic (eMule's rule: open slots while each runs well). |
| `maxQueue` | `Int` | `5_000` | — |
| `uploadCompression` | `Boolean` | `true` | — |
| `compressionLevel` | `Int` | `6` | — |
| `credits` | `Boolean` | `true` | eMule credits (clients.met): who sent us data moves up our queue. |
| **Mods** | | | |
| `powerShare` | `Set<String>` | `emptySet()` | PowerShare: files (MD4) served before the queue, and how many slots they may take. |
| **Upload mods** | | | |
| `releaseFiles` | `Set<String>` | `emptySet()` | Release Bonus: files we just released (MD4 hex); their downloaders count double waiting time. |
| `powerShareMaxCopies` | `Int` | `0` | — |
| `spreadCredits` | `Boolean` | `true` | — |
| `payBackFirst` | `Boolean` | `false` | — |
| `fairPlay` | `Boolean` | `true` | — |
| `recycleSlowSlots` | `Boolean` | `true` | — |
| `enforceRatio` | `Int` | `0` | Enforce Ratio: download held to N × what we send (0 = off; never on by default). |
| `powerShareSlots` | `Int` | `1` | — |
| `sotn` | `Boolean` | `false` | — |
| `hideOvershares` | `Int` | `0` | Hide parts already sent this many times (0 = off). |
| `pushSmallFiles` | `Boolean` | `false` | — |
| `pushRareFiles` | `Boolean` | `false` | — |
| `maxOffered` | `Int` | `2_000` | Most files offered to each server (big lists get refused). |
| **Identity and security** | | | |
| `ipFilter` | `Boolean` | `true` | — |
| `ipFilterLevel` | `Int` | `127` | eMule's level: ranges below it are blocked (127 = eMule's default). |
| `ipFilterUrl` | `String` | `fr.lillite.partage.ed2k.IpFilter.DEFAULT_URL` | — |
| `ipFilterAutoUpdate` | `Boolean` | `true` | Download the list again every week. |
| `ipFilterLastUpdate` | `Long` | `0` | Unix time (ms) of the last successful download of the list. |
| `filterServers` | `Boolean` | `true` | Apply the IP filter to servers too. |
| `secureIdent` | `Boolean` | `true` | Secure identification (RSA): protects the credits others earn with us. |
| `obfuscation` | `Int` | `2` | Protocol obfuscation: 0 off, 1 supported, 2 requested (eMule's default), 3 required. |
| `aich` | `Boolean` | `true` | AICH: repair corrupt parts block by block, and answer other clients. |
| `corruptBanHours` | `Int` | `3` | Hours a client that sent corrupt data stays banned; 0 = no ban. |
| `antiLeech` | `Boolean` | `true` | Anti-leecher (step 8): known leecher mods and names, stolen credits, hammering clients. |
| `antiLeechHours` | `Int` | `2` | — |
| `antiLeechNames` | `List<String>` | `emptyList()` | — |
| `antiLeechCreditThieves` | `Boolean` | `true` | — |
| `antiLeechAggressive` | `Boolean` | `true` | — |
| `antiLeechNickThief` | `Boolean` | `true` | — |
| `antiLeechFakeMods` | `Boolean` | `true` | — |
| `antiLeechSxAbuse` | `Boolean` | `true` | — |
| `antiLeechSdc` | `Boolean` | `false` | Strict SDC leecher lists (Chinese mods' DLP): off by default, catches some normal mods. |
| `antiLeechListUrl` | `String` | `""` | Online anti-leecher list (one name or mod per line), fetched weekly; empty = none. |
| `antiLeechOnline` | `List<String>` | `emptyList()` | — |
| `antiLeechListUpdated` | `Long` | `0` | — |
| `ipWhitelist` | `List<String>` | `emptyList()` | White list (never filtered) and static filter (always blocked): IPs, CIDR or ranges. |
| `ipStaticBlock` | `List<String>` | `emptyList()` | — |
| `vpnGuardCountries` | `Set<String>` | `emptySet()` | VPN Guard: eMule stops while our public address is in one of these countries (ISO codes). |
| `randomPort` | `Boolean` | `false` | A new random port at each start (off by default: useless, even harmful, with a forwarded port). |
| `lanCast` | `Boolean` | `false` | LanCast: other Partage phones on the same Wi-Fi become sources (off: it tells the LAN we run the app). |
| `directoryShareIndex` | `Boolean` | `false` | Let other users of the app search our DHT index (needs the directory; off by default). |
| `proxy` | `String` | `""` | SOCKS5 proxy for outgoing eMule TCP: "host:port", empty for none. |
| `proxyUser` | `String` | `""` | — |
| `proxyPassword` | `String` | `""` | — |
| **Community** | | | |
| `showShared` | `Int` | `1` | Who may list our shared files: 0 nobody, 1 friends, 2 everybody. |
| `messages` | `Boolean` | `true` | — |
| `messagesFriendsOnly` | `Boolean` | `true` | — |
| `chatCaptcha` | `Boolean` | `true` | Strangers copy a few letters before their first message reaches us (eMule's chat captcha). |
| **IRC (eMule's chat window), off by default** | | | |
| `ircEnabled` | `Boolean` | `false` | — |
| `ircServer` | `String` | `fr.lillite.partage.ed2k.IrcConfig.DEFAULT_SERVER` | — |
| `ircPort` | `Int` | `6667` | — |
| `ircTls` | `Boolean` | `false` | — |
| `ircNick` | `String` | `""` | — |
| `ircChannels` | `List<String>` | `listOf("#emule")` | — |
| `ircShowJoins` | `Boolean` | `false` | — |
| **Partage P2P directory (voluntary; each field is the user's choice)** | | | |
| `directoryEnabled` | `Boolean` | `false` | — |
| `directoryPseudo` | `String` | `""` | — |
| `directoryShowFiles` | `Boolean` | `true` | — |
| `directoryShowCountry` | `Boolean` | `false` | — |
| `directoryOpenList` | `Boolean` | `false` | — |
| `spamFilter` | `Boolean` | `true` | — |
| `spamWords` | `List<String>` | `emptyList()` | — |
| **Instant messaging** | | | |
| `readReceipts` | `Boolean` | `true` | Tell other Partage P2P users when we read their messages. |
| `spamLearning` | `Boolean` | `true` | The spam filter learns from "spam" / "not spam". |
| `spamTraps` | `Boolean` | `true` | Disguised letters, short links, waves of one text… |
| `spamDays` | `Int` | `30` | Days a held message stays in the Spam folder, 0: kept until deleted. |
| `sharedSpamList` | `Boolean` | `false` | Spammers reported by several directory members are held at once (shares our reports too). |
| `spamDigest` | `Boolean` | `false` | One notification a day that sums up the held messages (none by default). |
| `away` | `Boolean` | `false` | Automatic answer while away (off by default: it writes to people). |
| `awayText` | `String` | `"Je ne suis pas disponible pour le moment, je te réponds dès que possible."` | — |
| `autoAttachments` | `Boolean` | `true` | Attachments from friends and trusted senders download on their own. |
| `probeFriends` | `Boolean` | `true` | Friends are tried every 10 min to know who is online. |
| `quickReplies` | `List<String>` | `listOf("D'accord", "Merci !", "Je regarde ça", "Plus tard")` | Quick answers shown above the message field. |
| `directoryBio` | `String` | `""` | Short introduction and interests in the directory profile. |
| `directoryInterests` | `List<String>` | `emptyList()` | — |
| `directoryRooms` | `List<String>` | `emptyList()` | Discussion rooms joined (directory members only). |
| `directoryHidden` | `List<String>` | `emptyList()` | Directory members hidden by the user (user hashes). |
| `spamReports` | `List<String>` | `emptyList()` | Spammers the user reported (user hashes), shared only with [sharedSpamList]. |
| `addPresets` | `List<AddPreset>` | `emptyList()` | Named add presets for ed2k links: category (and its folder), priority, paused, in order (CF-35). |
| **Notifications** | | | |
| `notifyFinished` | `Boolean` | `true` | — |
| `notifyHighIdLost` | `Boolean` | `true` | — |
| `notifyServerLost` | `Boolean` | `false` | — |
| `notifyDiskLow` | `Boolean` | `true` | — |
| `vpnOnly` | `Boolean` | `false` | Every eMule socket on the VPN's address; eMule stops when the VPN goes down. |
| `vpnInterface` | `String` | `""` | VPN interface to use (tun0, wg0…); empty = the active VPN, whatever its name. |
| `vpnForward` | `Int` | `0` | VPN port forwarding (assistant): 0 none, 1 NAT-PMP (Proton…), 2 fixed port (AirVPN…). |
| `vpnGateway` | `String` | `"10.2.0.1"` | — |
| `vpnFixedTcp` | `Int` | `0` | — |
| `vpnFixedUdp` | `Int` | `0` | — |
| **Between Partage P2P apps** | | | |
| `linkIpv6` | `Boolean` | `true` | Reach other Partage P2P users over IPv6 (no CGNAT there). |
| `linkNatTraversal` | `Boolean` | `true` | UDP hole punching between two low ID Partage P2P users. |
| `linkNatPort` | `Int` | `0` | UDP port of the NAT traversal; 0 = TCP port + 3. |
| `stunServers` | `List<String>` | `emptyList()` | STUN servers ("host:port"); empty = the built-in ones. |
| **Kad** | | | |
| `kadPublish` | `Boolean` | `true` | Publish our files in Kad: keywords, sources, notes. |
| `kadServeBuddy` | `Boolean` | `true` | Be the buddy of a firewalled client when we are open. |
| `kadMaxResults` | `Int` | `0` | Kad answers kept per search (0 = all). |
| `kadParallel` | `Int` | `5` | — |
| `kadPerSubnet` | `Int` | `2` | Contacts of one /24 per bucket of the Kad table (eMule: 2). |
| `kadNodesUrls` | `List<String>` | `fr.lillite.partage.ed2k.Ed2kEngine.DEFAULT_NODES_URLS` | — |
| `offeredNodesUrls` | `List<String>` | `emptyList()` | Default nodes.dat addresses already offered to this install (see [withSources]). |
| `localIndex` | `Boolean` | `true` | ED-17: keep every keyword answer for offline searches (local index). |
| **Downloads and sources** | | | |
| `maxActiveDownloads` | `Int` | `0` | Downloads running at once (0 = all); the others wait in the queue. |
| `addPaused` | `Boolean` | `false` | — |
| `startNextInCategory` | `Boolean` | `true` | — |
| `autoPriority` | `Boolean` | `true` | eMule's automatic priority (high when rare, low when common) for new downloads. |
| `firstLastFirst` | `Boolean` | `true` | — |
| `ics` | `Boolean` | `true` | Intelligent Chunk Selection (eMule mods): parts finished one by one, rare ones first. |
| `a4afMode` | `Int` | `0` | A4AF: 0 automatic, 1 to the rarest file, 2 manual. |
| `maxSourcesPerFile` | `Int` | `0` | Sources per file and in all (0 = no limit: a rare file never loses a source). |
| `maxSourcesTotal` | `Int` | `0` | — |
| `autoHardLimit` | `Boolean` | `true` | — |
| `sourceExchange` | `Boolean` | `true` | — |
| `lanSources` | `Boolean` | `false` | — |
| `dropNoNeededMinutes` | `Int` | `0` | Dropping of useless sources: minutes without a needed part (0 = never), full queue, rank. |
| `dropFullQueue` | `Boolean` | `false` | — |
| `dropRankAbove` | `Int` | `0` | — |
| `saveSources` | `Boolean` | `true` | Source saver: sources kept between two runs. |
| `savedSourcesPerFile` | `Int` | `5_000` | — |
| `finishedFolder` | `String` | `""` | Copy finished files to this SAF folder too (empty = they stay in Téléchargements/eMule). |
| **Rates** | | | |
| `uploadLimitRoaming` | `Int` | `5` | Limits while roaming abroad, KiB/s (0 = none). |
| `downloadLimitRoaming` | `Int` | `100` | — |
| `altRates` | `Boolean` | `false` | Alternative rates: a share of the normal limits, toggled from the notification. |
| `altPercent` | `Int` | `50` | — |
| **Mobile data and battery** | | | |
| `mobileQuotaMb` | `Int` | `0` | eMule pauses past this much mobile data in a month, MiB (0 = no quota). |
| `heatPause` | `Boolean` | `true` | Pause eMule while the phone is hot (Android's thermal state, severe and above). |
| **Files and storage** | | | |
| `reserveSpace` | `Boolean` | `false` | Reserve the whole size on disk when a download is added. |
| `minFreeMb` | `Int` | `2_048` | Downloads pause below this free space, MiB. |
| `partMetMinutes` | `Int` | `5` | .part.met saved this often, minutes (with a .bak copy). |
| **Advanced** | | | |
| `diskBufferMb` | `Int` | `32` | — |
| `udpPacketSize` | `Int` | `1_300` | Largest UDP packet (NAT traversal), bytes. |
| `serverSourcesMinutes` | `Int` | `20` | — |
| `clientSourcesMinutes` | `Int` | `40` | — |
| `nickname` | `String` | `"Partage P2P"` | Name and mod other clients see. |
| `modShown` | `String` | `fr.lillite.partage.ed2k.ModName.DEFAULT` | Anti-leech mods ban "Partage P2P" (ModName): older saved values are shown as ModName.DEFAULT. |
| **Profile and display** | | | |
| `profile` | `String` | `"MAX_SPEED"` | Last profile applied (EmuleProfile name). |
| `expert` | `Boolean` | `false` | Expert mode: every setting; simple mode shows the lines marked (simple) in the specification. |
| `limitsRev` | `Int` | `0` | 1 once the limits of 9 Dec. 2026 were lifted (see [unlimited]). |

## BitTorrent (moteur libtorrent) (`BtSettings`, 152 réglages)

Où : Réglages › BitTorrent ; champ `bt` de UserSettings. Code : `net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtSettings.kt`.

| Réglage | Type | Défaut | Libellé dans l'appli | Aide affichée ou commentaire du code |
|---|---|---|---|---|
| `profile` | `BtProfile` | `BtProfile.BALANCED` | — | — |
| **Connexion** | | | | |
| `listenPort` | `Int` | `0` | Port d'écoute | Port sur lequel les autres pairs te contactent. 0 = un port au hasard entre 49152 et 65535. |
| `randomPortOnStart` | `Boolean` | `false` | Port aléatoire à chaque démarrage | Change de port à chaque lancement, plus difficile à repérer ou à bloquer. |
| `upnp` | `Boolean` | `true` | UPnP | Demande à la box d'ouvrir le port automatiquement. Plus de pairs joignables. |
| `natpmp` | `Boolean` | `true` | NAT-PMP | Même rôle qu'UPnP, avec un autre protocole (box Apple, certains routeurs). |
| `showNatErrors` | `Boolean` | `false` | Afficher les erreurs NAT | Prévient quand la box refuse d'ouvrir le port. |
| `tcpIncoming` | `Boolean` | `true` | TCP entrant | Accepter les connexions TCP des autres pairs. |
| `tcpOutgoing` | `Boolean` | `true` | TCP sortant | Contacter les pairs en TCP. |
| `utpIncoming` | `Boolean` | `true` | µTP entrant | Accepter µTP : protocole sur UDP qui laisse passer le reste du trafic (navigation, appels). |
| `utpOutgoing` | `Boolean` | `true` | µTP sortant | Contacter les pairs en µTP. |
| `mixedMode` | `MixedMode` | `MixedMode.PREFER_TCP` | Partage TCP / µTP | Comment répartir le débit quand des pairs TCP et µTP sont connectés. |
| `ipVersion` | `IpVersion` | `IpVersion.BOTH` | IPv4 / IPv6 | Protocoles Internet utilisés. |
| `networkInterface` | `String` | `""` | Interface réseau | Nom ou adresse d'interface à utiliser, par exemple tun0 pour un VPN. Vide = toutes. |
| `seedingOutgoingConnections` | `Boolean` | `true` | Connexion sortante pour le partage | Les torrents en partage contactent eux-mêmes des pairs (peut entraîner des coûts sur données mobiles). |
| `connectionsLimit` | `Int` | `500` | Connexions max. (toutes) | Nombre total de pairs connectés en même temps. |
| `connectionsPerTorrent` | `Int` | `200` | Connexions max. par torrent | — |
| `uploadSlots` | `Int` | `20` | Envois simultanés max. (tous) | Nombre de pairs à qui on envoie en même temps. |
| `uploadSlotsPerTorrent` | `Int` | `8` | Envois simultanés max. par torrent | — |
| `connectionsPerSecond` | `Int` | `30` | Nouvelles connexions par seconde | Vitesse à laquelle on contacte de nouveaux pairs. |
| `peerConnectTimeout` | `Int` | `10` | Délai de connexion | Temps laissé à un pair pour répondre avant de l'abandonner. |
| `torrentConnectBoost` | `Int` | `200` | Pairs contactés au démarrage | Nombre de pairs contactés d'un coup quand un torrent démarre, pour trouver vite ceux qui répondent. Mesuré avec 200 pairs hors ligne et 1 vrai : premières données en 1 s à 200, contre 3,4 s en moyenne à 30. Le mieux : autant que le maximum de connexions par torrent. |
| `peerTimeout` | `Int` | `120` | Délai d'inactivité d'un pair | — |
| `requestTimeout` | `Int` | `30` | Délai d'une requête de pièce | — |
| `multipleConnectionsPerIp` | `Boolean` | `false` | Plusieurs connexions par IP | Autorise plusieurs pairs derrière une même adresse (même box). |
| `blockPrivilegedPorts` | `Boolean` | `false` | Ignorer les ports < 1024 | Évite de contacter des pairs sur des ports système. |
| `outgoingPortMin` | `Int` | `0` | Ports sortants : premier port | Pour un pare-feu qui n'autorise que certains ports en sortie. 0 = ports choisis par le système. |
| `outgoingPortCount` | `Int` | `0` | Ports sortants : nombre de ports | Taille de la plage à partir du premier port. Trop petite, elle limite le nombre de pairs contactés. |
| `peerDscp` | `Int` | `1` | Marquage DSCP du trafic | Priorité indiquée aux routeurs qui en tiennent compte (QoS). 1 = arrière-plan ; 0 = aucun marquage. |
| `socketSendBufferKiB` | `Int` | `0` | Tampon d'envoi des sockets | 0 = valeur du système. |
| `socketRecvBufferKiB` | `Int` | `0` | Tampon de réception des sockets | 0 = valeur du système. |
| `listenQueueSize` | `Int` | `30` | File des connexions entrantes | Connexions en attente d'acceptation. |
| `natpmpGateway` | `String` | `""` | NAT-PMP : adresse de la box | Vide = passerelle par défaut. Pris en compte en coupant puis rallumant NAT-PMP. |
| `natpmpLeaseSeconds` | `Int` | `3600` | NAT-PMP et PCP : durée du bail | Durée de l'ouverture du port, renouvelée automatiquement. |
| `upnpLeaseSeconds` | `Int` | `3600` | UPnP : durée du bail | 0 = permanent, pour les box qui refusent une durée. Sinon, pas moins de 300 s. |
| `upnpIgnoreNonRouters` | `Boolean` | `false` | UPnP : ignorer les appareils hors du sous-réseau | Évite d'ouvrir un port sur la box de quelqu'un d'autre (réseau partagé). |
| **Découverte de pairs** | | | | |
| `dht` | `Boolean` | `true` | DHT | Trouve des pairs sans tracker. Augmente un peu l'usage de la batterie. |
| `dhtIndexer` | `Boolean` | `false` | Index DHT local | Explore la DHT en continu et retient le nom et le contenu des torrents rencontrés, pour les retrouver dans la recherche sans aucun site. Utilise du réseau et un peu de batterie. |
| `dhtIndexerOnMobile` | `Boolean` | `false` | Index DHT aussi en données mobiles | Activé par défaut : l'index DHT continue en 4G/5G, donc plus de torrents trouvés. Il consomme du forfait (souvent plusieurs centaines de Mo par jour) et de la batterie ; désactivé, il ne se remplit que sur Wi-Fi. |
| `dhtPassiveHarvest` | `Boolean` | `true` | Index DHT : retenir les torrents demandés par les autres | Les torrents que d'autres utilisateurs cherchent ou annoncent en passant par ton téléphone entrent aussi dans l'index. Aucune requête en plus. |
| `dhtCrawlBoost` | `Boolean` | `true` | Index DHT plus rapide sur secteur | En Wi-Fi et branché au chargeur, l'index interroge plus de nœuds par seconde (10 au lieu de 4) et lit plus de torrents à la fois (8 au lieu de 2). |
| `dhtUploadRateLimitKiB` | `Int` | `64` | Débit maximal de la DHT | Plafond d'envoi de la DHT (recherches de pairs, index). libtorrent met 8 Kio/s par défaut ; en données mobiles ou sur une connexion faible, 8 Kio/s au plus. |
| `dhtBootstrapNodes` | `List<String>` | `DHT_ROUTERS` | Nœuds d'amorçage DHT | hôte:port séparés par des virgules. |
| `dhtExtendedRoutingTable` | `Boolean` | `true` | Table DHT étendue | Garde plus de nœuds : recherches plus rapides. |
| `dhtMaxPeersReply` | `Int` | `100` | Pairs par réponse DHT | — |
| `dhtSearchBranching` | `Int` | `10` | Parallélisme des recherches DHT | — |
| `dhtAggressiveLookups` | `Boolean` | `true` | Recherches DHT agressives | Interroge plus de nœuds à la fois. |
| `dhtReadOnly` | `Boolean` | `false` | DHT en lecture seule (BEP 43) | Cherche et s'annonce comme d'habitude, mais ne répond plus aux autres nœuds : moins de trafic et de batterie, les mêmes pairs trouvés. |
| `dhtReadOnlyOnMobile` | `Boolean` | `true` | DHT en lecture seule en données mobiles | Seulement en 4G/5G. Derrière l'adresse partagée de l'opérateur (CGNAT), les autres nœuds ne peuvent pas nous joindre : en lecture seule (BEP 43), on ne leur fait pas perdre de temps. Nos propres recherches de pairs ne changent pas, aucun pair n'est perdu. |
| `webtorrent` | `Boolean` | `true` | WebTorrent (pairs des navigateurs) | Échange aussi avec les essaims WebTorrent des navigateurs (WebRTC), par les trackers wss://. |
| `addWebTorrentTrackers` | `Boolean` | `true` | Trackers WebTorrent publics | Ajoute aux torrents publics les trackers WebTorrent en service (liste vérifiée chaque jour) pour rencontrer les pairs des navigateurs. Jamais aux torrents privés. |
| `webtorrentOffers` | `Int` | `10` | WebTorrent : offres par annonce | Connexions WebRTC proposées à chaque annonce à un tracker WebTorrent. |
| `webtorrentTimeoutSeconds` | `Int` | `120` | WebTorrent : délai de connexion | — |
| `webtorrentStunServer` | `String` | `"stun.l.google.com:19302"` | WebTorrent : serveur STUN | hôte:port. Sert à traverser les box (NAT) pour les connexions WebRTC. |
| `maxWebSeedConnections` | `Int` | `3` | Web seeds par torrent | Serveurs HTTP utilisés en même temps pour un torrent. |
| `maxConcurrentHttpAnnounces` | `Int` | `50` | Annonces HTTP simultanées | — |
| `stopTrackerTimeout` | `Int` | `2` | Délai d'annonce d'arrêt | Temps laissé aux trackers pour prendre note de l'arrêt d'un torrent. |
| `pex` | `Boolean` | `true` | PEX | Les pairs s'échangent leurs listes de pairs. |
| `lsd` | `Boolean` | `true` | LSD (découverte locale) | Trouve les pairs du même réseau local, sans passer par Internet. |
| `announceToAllTrackers` | `Boolean` | `true` | Annoncer à tous les trackers | Contacte tous les trackers en même temps au lieu d'un seul. |
| `announceToAllTiers` | `Boolean` | `true` | Annoncer à tous les niveaux | — |
| `preferUdpTrackers` | `Boolean` | `true` | Trackers UDP en priorité | Plus légers que HTTP. |
| `numWant` | `Int` | `200` | Pairs demandés à chaque tracker | — |
| `addFallbackTrackers` | `Boolean` | `true` | Trackers publics | Ajoute à chaque torrent public, dès son ajout, tous les trackers publics en service (toutes les listes publiques, vérifiées chaque jour par notre robot, puis par le téléphone). Jamais aux torrents privés. |
| `fallbackTrackersUrl` | `String` | `Trackers.LIST_URL` | Liste de trackers personnelle (URL) | Une liste de plus, en HTTPS, lue une fois par jour et ajoutée aux torrents publics comme les autres. |
| `publicTrackersHttp` | `Boolean` | `true` | Trackers publics HTTP et HTTPS | En plus des trackers UDP. Un serveur qui répond aussi en UDP n'est contacté qu'en UDP (mêmes pairs, quatre fois moins de données). |
| `publicTrackersI2p` | `Boolean` | `true` | Trackers publics I2P | Quand I2P est en marche. Sans « torrents mixtes », seulement sur les torrents I2P. |
| `publicTrackersIpv6` | `Boolean` | `true` | Trackers publics IPv6 | Les trackers joignables seulement en IPv6, quand le téléphone a une adresse IPv6. |
| `publicTrackersYggdrasil` | `Boolean` | `true` | Trackers publics Yggdrasil | Quand une appli Yggdrasil donne au téléphone une adresse 200::/7. |
| `publicTrackersRest` | `Boolean` | `true` | Mise au repos des trackers inutiles | Un tracker public qui ne connaît personne pour un torrent après 3 annonces se repose 24 h pour ce torrent seulement, et revient tout de suite si le torrent manque de pairs. Jamais un tracker qui connaît le torrent, jamais pour un torrent que tu partages seul. Aucun pair perdu. |
| `harvestTrackers` | `Boolean` | `true` | Récolte de trackers | Les trackers trouvés dans les torrents et les magnets publics sont testés par le téléphone, puis ajoutés aux autres torrents s'ils fonctionnent honnêtement. |
| `publicTrackersOnCreate` | `Boolean` | `true` | Trackers publics dans les torrents créés | Un torrent public créé ici contient tous les trackers publics en service, un par niveau. |
| `boostBelowPeers` | `Int` | `15` | Relancer sous ce nombre de pairs | Un torrent qui a moins de pairs est réannoncé partout. |
| `boostIntervalMinutes` | `Int` | `5` | Intervalle entre deux relances | — |
| `reannounceOnIpChange` | `Boolean` | `true` | Réannoncer quand l'adresse IP change | Utile en passant du Wi-Fi aux données mobiles. |
| `validateHttpsTrackers` | `Boolean` | `true` | Valider le certificat des trackers HTTPS | Le certificat des trackers et web seeds HTTPS est vérifié avec le magasin du système. |
| `ssrfMitigation` | `Boolean` | `true` | Protection SSRF | Empêche un tracker de faire contacter des adresses du réseau local. |
| **Débits** | | | | |
| `downloadLimit` | `Int` | `0` | Réception max. | 0 = illimité. |
| `uploadLimit` | `Int` | `0` | Envoi max. | 0 = illimité. |
| `autoUploadLimit` | `Boolean` | `true` | Limite d'envoi automatique | Quand le partage sature votre ligne montante (ADSL, 4G), tout ralentit, même vos téléchargements. Le délai vers des nœuds DHT le montre : l'envoi est alors réduit juste assez pour que la ligne respire, puis remonté peu à peu. Ne descend jamais sous 16 Kio/s. S'ajoute à votre propre limite. |
| `rateLimitIpOverhead` | `Boolean` | `false` | Compter le surcoût du protocole | Les limites incluent les en-têtes TCP/IP. |
| `limitLanPeers` | `Boolean` | `false` | Limiter aussi le réseau local | Par défaut, les échanges avec les appareils de votre propre réseau (même box, même Wi-Fi) ne sont pas bridés. Activez pour que les limites de vitesse s'appliquent à eux aussi. |
| `altSpeed` | `Boolean` | `false` | Vitesse réduite (tortue) | Applique les limites réduites ci-dessous tout de suite. |
| `altDownloadLimit` | `Int` | `1024 * 1024` | Vitesse réduite : réception | 0 = illimité. |
| `altUploadLimit` | `Int` | `256 * 1024` | Vitesse réduite : envoi | 0 = illimité. |
| `schedule` | `RateSchedule` | `RateSchedule()` | Planificateur | Active la vitesse réduite sur une plage horaire (écran Outils pour les jours et heures). |
| `choker` | `Choker` | `Choker.RATE_BASED` | Algorithme d'envoi (téléchargement) | Par débit : récompense les pairs qui nous envoient vite. |
| `seedChoker` | `SeedChoker` | `SeedChoker.FASTEST_UPLOAD` | Algorithme d'envoi (partage) | — |
| **Téléchargement et file d'attente** | | | | |
| `queueing` | `Boolean` | `true` | File d'attente | Limite le nombre de torrents actifs en même temps. |
| `activeDownloads` | `Int` | `5` | Téléchargements actifs max. | — |
| `activeSeeds` | `Int` | `4` | Partages actifs max. | — |
| `activeLimit` | `Int` | `13` | Torrents actifs max. | — |
| `ignoreSlowTorrents` | `Boolean` | `true` | Ne pas compter les torrents lents | Un torrent lent ne bloque pas la file. |
| `slowDownRate` | `Int` | `4 * 1024` | Seuil de lenteur en réception | — |
| `slowUpRate` | `Int` | `4 * 1024` | Seuil de lenteur en envoi | — |
| `prioritizePartialPieces` | `Boolean` | `true` | Finir les pièces entamées d'abord | Rend les fichiers rares utilisables plus vite. |
| `pieceExtentAffinity` | `Boolean` | `true` | Pièces voisines groupées | Moins d'accès disque dispersés. |
| `strictEndGame` | `Boolean` | `true` | Fin de partie stricte | Demande les dernières pièces à plusieurs pairs pour finir plus vite. |
| `wholePiecesThreshold` | `Int` | `20` | Seuil de pièces entières | Un pair qui envoie une pièce plus vite que ce délai la reçoit en entier. |
| `maxOutRequestQueue` | `Int` | `1500` | File de requêtes par pair | Plus grand = meilleur débit sur les liaisons rapides. |
| `autoSequential` | `Boolean` | `true` | Séquentiel automatique | Passe en séquentiel quand l'essaim est très bien fourni. |
| `firstLastPiecesFirst` | `Boolean` | `true` | Premiers et derniers morceaux d'abord | Télécharge d'abord le début et la fin de chaque fichier voulu (environ 1 %) : aperçu d'une vidéo et lecture du sommaire d'une archive bien plus tôt. Le reste suit l'ordre « le plus rare d'abord ». |
| `maxPeerlistSize` | `Int` | `8000` | Pairs mémorisés par torrent | — |
| `peerTurnover` | `Int` | `4` | Rotation des pairs | Part des pairs remplacés à chaque intervalle quand le torrent n'atteint pas son débit, pour en essayer de plus rapides. |
| `peerTurnoverCutoff` | `Int` | `90` | Rotation : seuil | Pas de rotation au-dessus de ce pourcentage du débit maximal. |
| `peerTurnoverIntervalSeconds` | `Int` | `300` | Rotation : intervalle | — |
| `suggestPieces` | `Boolean` | `false` | Suggérer des pièces aux pairs | Propose aux pairs les pièces déjà en mémoire : moins de lectures disque en partage. |
| `predictivePieceAnnounceMs` | `Int` | `0` | Annonce anticipée des pièces | Annonce une pièce un peu avant la fin de son écriture. 0 = désactivé. |
| **Disque et mémoire** | | | | |
| `diskIo` | `DiskIo` | `DiskIo.PREAD` | Accès au disque | pread multi-fils : lectures, écritures et vérifications en parallèle (le plus rapide). Mono-fil : solution de secours si un stockage pose problème. Pris en compte au prochain démarrage du moteur. |
| `aioThreads` | `Int` | `4` | Threads disque | Utilisés par l'accès pread multi-fils. |
| `hashingThreads` | `Int` | `0` | Threads de vérification | 0 = automatique : un par cœur du processeur (8 au plus). La vérification d'un torrent va presque d'autant plus vite. Mesuré sur 4 cœurs : 555 Mo/s avec 1, 1 834 Mo/s avec 4. |
| `maxQueuedDiskMiB` | `Int` | `4` | File d'écriture max. | — |
| `checkingMemBlocks` | `Int` | `256` | Mémoire de vérification | En blocs de 16 Kio. |
| `sendBufferKiB` | `Int` | `1024` | Tampon d'envoi | — |
| `sendBufferLowKiB` | `Int` | `64` | Seuil bas du tampon d'envoi | — |
| `sendBufferFactor` | `Int` | `150` | Facteur du tampon d'envoi | — |
| `filePoolSize` | `Int` | `100` | Fichiers ouverts max. | — |
| `preallocate` | `Boolean` | `false` | Préallouer les fichiers | Réserve tout de suite la taille complète des nouveaux fichiers : moins de fragmentation, et un disque plein se voit dès l'ajout. |
| `closeFileIntervalSeconds` | `Int` | `0` | Fermeture périodique des fichiers | Ferme le fichier ouvert depuis le plus longtemps toutes les N secondes. 0 = jamais. |
| `resumeSaveIntervalMinutes` | `Int` | `5` | Sauvegarde de la reprise | Fréquence d'enregistrement de l'avancement des torrents modifiés. |
| `recheckOnCompletion` | `Boolean` | `false` | Revérifier à la fin du téléchargement | Relit tout le torrent une fois terminé pour confirmer qu'il est intact. |
| `checkFreeSpace` | `Boolean` | `true` | Surveiller l'espace libre | Prévient avant d'ajouter un torrent qui ne tient pas, et met les téléchargements en pause sous le seuil (le partage continue). |
| `minFreeSpaceMiB` | `Int` | `512` | Espace libre minimal | — |
| **Partage** | | | | |
| `shareRatioLimit` | `Float` | `0f` | Ratio cible | Arrête de partager les torrents de la file à ce ratio. 0 = jamais. |
| `seedTimeLimitMinutes` | `Int` | `0` | Durée de partage max. | 0 = sans limite. |
| **Sécurité et confidentialité** | | | | |
| `encryption` | `Encryption` | `Encryption.PREFERRED` | Chiffrement | Obligatoire : moins de pairs, mais trafic plus difficile à brider ou inspecter. |
| `anonymousMode` | `Boolean` | `false` | Mode anonyme | Masque le nom et la version du client. À laisser coupé avec les trackers privés : ils refusent souvent un client sans nom. |
| `proxyType` | `ProxyType` | `ProxyType.NONE` | Proxy | Fait passer le trafic par un serveur intermédiaire. I2P : réseau anonyme via un routeur I2P (SAM). |
| `proxyHost` | `String` | `""` | Proxy : adresse | — |
| `proxyPort` | `Int` | `0` | Proxy : port | — |
| `proxyUser` | `String` | `""` | Proxy : identifiant | — |
| `proxyPassword` | `String` | `""` | Proxy : mot de passe | — |
| `proxyPeers` | `Boolean` | `true` | Proxy pour les pairs | — |
| `proxyTrackers` | `Boolean` | `true` | Proxy pour les trackers | — |
| `proxyHostnames` | `Boolean` | `true` | Résoudre les noms via le proxy | Évite les fuites DNS. |
| `applyIpFilterToTrackers` | `Boolean` | `true` | Filtre IP aussi pour les trackers | — |
| `banOverDownloaders` | `Boolean` | `true` | Bannir les pairs qui téléchargent sans fin | Un pair qui a reçu plus d'une fois et demie le torrent entier tout en annonçant moins de la moitié ment ou jette les données : banni 3 h. Un pair qui t'a envoyé quoi que ce soit n'est jamais touché. |
| `ipFilterEnabled` | `Boolean` | `false` | Filtre IP | Bloque les adresses de la liste chargée (écran Outils). |
| `ipFilterUrl` | `String` | `""` | Filtre IP : adresse de la liste | HTTPS. Formats eMule .dat, PeerGuardian .p2p ou CIDR, éventuellement compressés en gzip. |
| `i2pBuiltIn` | `Boolean` | `false` | Routeur I2P intégré | Fait tourner un routeur I2P (i2pd) dans l'appli : torrents I2P sans autre appli. Le premier démarrage prend quelques minutes, le temps de rejoindre le réseau. |
| `i2pMixed` | `Boolean` | `true` | I2P : torrents mixtes | Un torrent présent sur I2P et sur Internet prend ses sources des deux côtés : plus de sources, mais ton adresse est visible côté Internet. |
| `i2pDht` | `Boolean` | `true` | I2P : DHT | La DHT d'i2psnark (le client BitTorrent d'I2P) : des pairs I2P même sans tracker I2P. Demande un routeur SAM 3.3 sur ce téléphone (le routeur intégré l'est). |
| `i2pBandwidthKBps` | `Int` | `512` | I2P : débit du routeur | Built-in router bandwidth (KB/s), share of it for other users' tunnels, transit on or off. |
| `i2pSharePercent` | `Int` | `50` | I2P : part pour les autres | Part du débit qui relaie les tunnels des autres utilisateurs d'I2P. |
| `i2pTransit` | `Boolean` | `true` | I2P : relayer pour les autres | Le réseau I2P vit de ces relais. Coupé : moins de données et de batterie, mais tunnels un peu moins bons. |
| `i2pInboundQuantity` | `Int` | `3` | I2P : tunnels entrants | Plus de tunnels = plus de débit, un peu plus de charge. |
| `i2pOutboundQuantity` | `Int` | `3` | I2P : tunnels sortants | — |
| `i2pInboundLength` | `Int` | `3` | I2P : sauts des tunnels entrants | Plus de sauts = plus d'anonymat, moins de débit. Pris en compte à la reconnexion au routeur. |
| `i2pOutboundLength` | `Int` | `3` | I2P : sauts des tunnels sortants | — |
| **Avancé** | | | | |
| `alertQueueSize` | `Int` | `5000` | File d'alertes du moteur | — |
| `rawOverrides` | `Map<String, String>` | `emptyMap()` | — | Any libtorrent setting by name, for example `"unchoke_interval" to "10"`. |
| `organize` | `BtOrganizeSettings` | `BtOrganizeSettings()` | — | Lot 3a: incomplete folder, exclusions, suffix, copies of the .torrent, rules, presets, watched folders, end actions (Réglages › BitTorrent › Organisation). |
| `automation` | `BtAutomationSettings` | `BtAutomationSettings()` | — | Lot 3b: trackers, rates, planning, automation and security (Réglages › BitTorrent › Automatisation, Débits avancés, Sécurité). |

## Fichiers terminés (`FilesSettings`, 12 réglages)

Où : Réglages › Fichiers ; champ `files` de UserSettings. Code : `app/src/main/kotlin/fr/lillite/partage/Prefs.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `cleanNames` | `Boolean` | `true` | CF-49: dots and underscores become spaces, site adverts go away. |
| `nameRules` | `List<NameRule>` | `emptyList()` | CF-49: the user's own replacements, after the built-in ones. |
| `organize` | `Boolean` | `true` | CF-50: films, series and music go to their folders (Kodi, Plex and Jellyfin layouts). |
| `moviesFolder` | `String` | `"Films"` | — |
| `seriesFolder` | `String` | `"Séries"` | — |
| `musicFolder` | `String` | `"Musique"` | — |
| `extract` | `Boolean` | `true` | CF-34: archives are unpacked next to themselves (kept: they are still shared). |
| `deleteArchive` | `Boolean` | `false` | Delete the archive once unpacked (it is then no longer shared). |
| `trashDays` | `Int` | `7` | CF-47: days a deleted file stays in the trash (0: deleted at once, after the « Annuler » delay). |
| `warnDangerous` | `Boolean` | `true` | CF-52: warn before opening a program, a script or a disguised file. |
| `virusTotal` | `Boolean` | `false` | CF-52: VirusTotal check by fingerprint (the user's key; off by default: it talks to an outside service). |
| `virusTotalAuto` | `Boolean` | `true` | Check every finished program or archive automatically (otherwise: on demand). |

## Onglet BitTorrent (affichage, notifications, graphiques) (`BtTabSettings`, 18 réglages)

Où : Onglet Torrents › Outils › Affichage de la liste ; champ `btTab` de UserSettings. Code : `app/src/main/kotlin/fr/lillite/partage/Prefs.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `density` | `String` | `"COMFORTABLE"` | LA-14: « COMFORTABLE » (the historical rows), « COMPACT » (two lines) or « DETAILED » (piece bar, folder, trackers). |
| `showRates` | `Boolean` | `true` | LA-14: what the rows show. |
| `showPeers` | `Boolean` | `true` | — |
| `showRatio` | `Boolean` | `true` | — |
| `showEta` | `Boolean` | `true` | — |
| `showLabels` | `Boolean` | `true` | — |
| `showQueue` | `Boolean` | `true` | — |
| `showSize` | `Boolean` | `true` | — |
| `stateColors` | `Boolean` | `true` | LA-16: progress bars and states coloured by state. |
| `networkBadge` | `Boolean` | `true` | LA-17: the Public / I2P / I2P + public badge on rows and results. |
| `swipeToPause` | `Boolean` | `true` | LA-18: swipe a row sideways to pause or resume. |
| `sizeUnits` | `String` | `"CLASSIC"` | LA-21: « CLASSIC » (Ko, Mo by 1 024, as before), « IEC » (Kio, Mio) or « SI » (ko, Mo by 1 000). |
| `bitRates` | `Boolean` | `false` | LA-21: rates in bits per second (kbit/s, Mbit/s). |
| `refreshSeconds` | `Int` | `1` | LA-21: refresh of the list and of the tab's screens, in seconds (1 to 10). |
| `notifyFinished` | `Boolean` | `true` | LA-4: a notification when a torrent finishes. |
| `notifyError` | `Boolean` | `true` | LA-4: a notification when a torrent stops on an error (disk, file, tracker refusal). |
| `notifyDiskFull` | `Boolean` | `true` | LA-4: a notification when downloads stop because the storage is full. |
| `keepGraphs` | `Boolean` | `true` | LA-8: the graphs are saved and survive a restart (30 days); off, they only cover the current run and the saved file is deleted. |

## Apparence et affichage (`DisplaySettings`, 15 réglages)

Où : Réglages › Apparence et affichage ; champ `display` de UserSettings. Code : `app/src/main/kotlin/fr/lillite/partage/Display.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `textScale` | `Int` | `100` | AF-2: text size in percent, on top of the size chosen in Android (70 to 160). |
| `textIndependent` | `Boolean` | `false` | AF-3: the text size no longer follows the size chosen in Android. |
| `uiScale` | `Int` | `100` | AF-4: size of the whole interface in percent: margins, icons, buttons and text (70 to 130). |
| `buttons` | `String` | `"normal"` | AF-7: "small", "normal" or "large" buttons (touch area 40, 48 or 56 dp). |
| `rows` | `String` | `"normal"` | AF-8: "tight", "normal" or "airy" list rows. |
| `barLabels` | `String` | `"always"` | AF-9: labels of the bottom bar: "always", "selected" (the open page only) or "never". |
| `hideSummaries` | `Boolean` | `false` | AF-10: the explanations under each setting are hidden (the help button stays). |
| `pureBlack` | `Boolean` | `false` | AF-11: pure black background and surfaces in dark mode (AMOLED screens). |
| `accent` | `Int` | `0` | AF-12 to AF-14: accent colour (ARGB); 0: none, the colours of the phone or of the app are used. |
| `paletteStyle` | `String` | `"tonal"` | AF-15: palette built from the accent colour, see [Display.STYLES]. |
| `contrast` | `String` | `"system"` | AF-16: contrast of the computed colours: "system", "standard", "medium", "high" or "reduced". |
| `colorSpec` | `String` | `"2025"` | AF-17: generation of the Material colour rules: "2021", "2025" or "2026". |
| `corners` | `String` | `"normal"` | AF-18: corners: "square", "normal" or "round". |
| `font` | `String` | `"system"` | AF-19: font: "system", "sans", "serif" or "mono". |
| `bold` | `Boolean` | `false` | AF-20: every text style one step bolder. |

## Organisation des torrents (dossiers, règles, actions de fin) (`BtOrganizeSettings`, 22 réglages)

Où : Réglages › BitTorrent › Organisation ; champ `organize` de BtSettings. Code : `net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtOrganizeSettings.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `incompleteFolder` | `String` | `""` | LC-2: downloads in progress go to this folder, and move to their final folder once complete (empty = straight to the final folder). |
| `excludePatterns` | `List<String>` | `emptyList()` | LC-4: files whose path matches one of these patterns (« *.exe », « sample/ », « *.txt »…) are not downloaded. |
| `partSuffix` | `Boolean` | `false` | LC-5: files not yet complete carry the « .!pp » suffix, removed as soon as each one is complete. |
| `copyTorrentOnAdd` | `String` | `""` | LC-6: a copy of each added .torrent is written to this folder (empty = no copy). |
| `copyTorrentOnFinish` | `String` | `""` | LC-6: a copy of the .torrent of each finished download is written to this folder (empty = no copy). |
| `mediaScan` | `Boolean` | `true` | LC-7: finished files are announced to the gallery and music players (Android media scanner). |
| `finishAction` | `EndAction` | `EndAction.NOTHING` | LC-8: what happens to a torrent once its download is complete (a rule or the torrent can choose otherwise). |
| `allDone` | `AllDone.Mode` | `AllDone.Mode.NOTHING` | LC-10: what happens once every download is done. |
| `allDoneIncludesSeeding` | `Boolean` | `false` | LC-10: « done » also waits for the end of sharing. |
| `stopCondition` | `StopCondition` | `StopCondition.NONE` | LC-11: when a newly added torrent stops by itself (the add screen can choose otherwise). |
| `inactiveSeedMinutes` | `Int` | `0` | LC-20: a complete torrent with no upload for this many minutes reaches its sharing limit (0 = never). |
| `limitAction` | `EndAction` | `EndAction.PAUSE` | LC-20: what happens when a sharing limit (ratio, time, inactivity) is reached. |
| `watchFolders` | `List<String>` | `emptyList()` | LC-1: folders watched for new .torrent and .magnet files. |
| `watchDelete` | `Boolean` | `false` | LC-1: a watched file is deleted once added (otherwise it is renamed « .added »). |
| `watchSeconds` | `Int` | `30` | LC-1: seconds between two looks at the watched folders (15 to 3 600). |
| `categoryFolders` | `Map<String, String>` | `emptyMap()` | LC-3: final folder of each category (category name to folder; « Films/HD » is a sub-category). |
| `moveOnCategoryChange` | `Boolean` | `true` | LC-3: changing the category of a torrent moves its files to that category's folder. |
| `rules` | `List<BtRule>` | `emptyList()` | LC-9: rules applied at the add, in order. |
| `presets` | `List<BtAddPreset>` | `emptyList()` | LC-13: named sets of add choices, offered on the add screen. |
| `fakeWarnings` | `Boolean` | `true` | LC-12: the add screen warns about names and files typical of fakes (executable in a video, password archive…). |
| `magnetExactSource` | `Boolean` | `true` | LC-14: a magnet's « xs= » link to its .torrent is fetched (HTTPS only, 10 Mo at most, never for a private torrent). |
| `magnetWebSeeds` | `Boolean` | `true` | LC-14: a magnet's « as= » links are added as web seeds (never for a private torrent). |

## Préréglages d'ajout de torrents (`BtAddPreset`, 13 réglages)

Où : Réglages › BitTorrent › Organisation › Préréglages. Code : `net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtOrganizeSettings.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `name` | `String` | `(obligatoire)` | Name shown on the add screen. |
| `folder` | `String` | `""` | Download folder (empty = the general one). |
| `category` | `String` | `""` | Category given to the torrent. |
| `tags` | `Set<String>` | `emptySet()` | Tags given to the torrent. |
| `sequential` | `Boolean` | `false` | Download in order. |
| `startPaused` | `Boolean` | `false` | Added paused. |
| `firstLast` | `Boolean?` | `null` | First and last pieces first (null = the general setting). |
| `downloadLimitKib` | `Int` | `0` | Download limit in Kio/s (0 = none of its own). |
| `uploadLimitKib` | `Int` | `0` | Upload limit in Kio/s (0 = none of its own). |
| `ratioTarget` | `Float?` | `null` | Ratio to reach (null = the general setting). |
| `seedMinutes` | `Int?` | `null` | Minutes of sharing once complete (null = the general setting). |
| `stopCondition` | `StopCondition?` | `null` | When the torrent stops by itself (null = the general setting). |
| `endAction` | `EndAction?` | `null` | What happens once complete (null = the general setting). |

## Règles d'ajout de torrents (`BtRule`, 12 réglages)

Où : Réglages › BitTorrent › Organisation › Règles. Code : `net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtOrganize.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `name` | `String` | `(obligatoire)` | Name shown in the list of rules. |
| `trackerContains` | `String` | `""` | Condition: a tracker of the torrent has this text in its host name (empty = any). |
| `nameContains` | `String` | `""` | Condition: the torrent's name has this text (empty = any). |
| `tag` | `String` | `""` | Condition: the torrent has this tag (empty = any). |
| `category` | `String` | `""` | Condition: the torrent is in this category (empty = any). |
| `setCategory` | `String` | `""` | Action: puts the torrent in this category. |
| `addTags` | `Set<String>` | `emptySet()` | Action: adds these tags. |
| `folder` | `String` | `""` | Action: downloads into this folder. |
| `downloadLimitKib` | `Int` | `0` | Action: download limit of the torrent in Kio/s (0 = none of its own). |
| `uploadLimitKib` | `Int` | `0` | Action: upload limit of the torrent in Kio/s (0 = none of its own). |
| `endAction` | `EndAction?` | `null` | Action: what happens once complete (null = the general setting). |
| `enabled` | `Boolean` | `true` | The rule is applied. |

## Automatisation, débits avancés et sécurité BitTorrent (`BtAutomationSettings`, 26 réglages)

Où : Réglages › BitTorrent › Automatisation, Débits avancés, Sécurité ; champ `automation` de BtSettings. Code : `net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtAutomationSettings.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `userTrackers` | `List<String>` | `emptyList()` | LD-4: trackers of the user's own, added to every public torrent with the catalogue's. |
| `pruneDeadTrackers` | `Boolean` | `false` | LD-5: trackers the app added that the daily catalogue now refuses are taken off (never a torrent's own). |
| `trackerRules` | `List<TrackerRule>` | `emptyList()` | LD-6: settings per tracker host, applied at the add. |
| `supersededWarnings` | `Boolean` | `true` | LD-7: a warning when a tracker or a feed says that a torrent was replaced by a newer one. |
| `rateGroups` | `List<RateGroup>` | `emptyList()` | LD-9, LD-10: limits shared by a category, a tag or a named group of torrents. |
| `utpDownloadLimit` | `Int` | `0` | LD-11: limits of the µTP connections only, bytes/s (0 = none). |
| `utpUploadLimit` | `Int` | `0` | — |
| `autoUpload` | `AutoUploadBounds` | `AutoUploadBounds()` | LD-12: floor, ceiling and tolerance of the upload limit from latency. |
| `network` | `NetworkLimits` | `NetworkLimits()` | LD-14, LD-15, LD-17, LD-18: limits by network, roaming, calls, Wi-Fi or charger only. |
| `quota` | `MobileQuota` | `MobileQuota()` | LD-16: monthly mobile data budget (0 = none). |
| `grid` | `WeekGrid` | `WeekGrid()` | LD-19: the week hour by hour. |
| `autoRemove` | `AutoRemove` | `AutoRemove()` | LD-20: torrents removed by themselves (off). |
| `smartSeeding` | `Boolean` | `true` | LD-21: the seeds with the fewest complete sources go first in the queue. |
| `stallMinutes` | `Int` | `15` | LD-22: a download with no peer for this many minutes is announced again, then restarted (0 = never). |
| `recheckDays` | `Int` | `0` | LD-23: complete torrents checked again every this many days, on the charger (0 = never). |
| `leechBan` | `Boolean` | `false` | LD-26: peers that only take (known clients, faked progress) are banned for 3 hours (off). |
| `clientBans` | `List<String>` | `emptyList()` | LD-27: clients banned by name, regular expressions. |
| `countryFilter` | `CountryFilter` | `CountryFilter()` | LD-28: peers kept out by country. |
| `blocklistUrls` | `List<String>` | `emptyList()` | LD-29: several block list addresses (P2P, DAT, CIDR; gzip accepted), merged. |
| `blocklistRefreshHours` | `Int` | `24` | LD-29: hours between two downloads of the block lists. |
| `vpnKillSwitch` | `Boolean` | `true` | LD-30: everything pauses when the chosen network interface (a VPN) goes away, and resumes when it is back. |
| `vpnNatPmp` | `Boolean` | `false` | LD-31: the listening port is asked of the VPN gateway by NAT-PMP (Proton VPN's way). |
| `vpnGateway` | `String` | `"10.2.0.1"` | LD-31: the VPN gateway (10.2.0.1 for Proton VPN). |
| `vpnForwardedPort` | `Int` | `0` | LD-31: the port another VPN forwards, typed from its site (0 = none). |
| `extract` | `Boolean?` | `null` | LD-25: archives of finished torrents are unpacked; null = the general choice (Réglages › Fichiers). |
| `extractCategories` | `Set<String>` | `emptySet()` | LD-25: only torrents of these categories are unpacked (a sub-category is covered); empty = all. |

## Préréglages d'ajout de liens ed2k (`AddPreset`, 5 réglages)

Où : Réglages › eMule › Préréglages d'ajout. Code : `app/src/main/kotlin/fr/lillite/partage/Prefs.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `name` | `String` | `(obligatoire)` | — |
| `category` | `Int?` | `null` | — |
| `priority` | `String?` | `null` | — |
| `paused` | `Boolean` | `false` | — |
| `sequential` | `Boolean` | `false` | — |

## Règles de nettoyage des noms (`NameRule`, 3 réglages)

Où : Réglages › Fichiers › Noms. Code : `app/src/main/kotlin/fr/lillite/partage/Prefs.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `find` | `String` | `(obligatoire)` | — |
| `replace` | `String` | `""` | — |
| `regex` | `Boolean` | `false` | — |

## Indexeurs Torznab ou flux de recherche ajoutés (`Indexer`, 5 réglages)

Où : Réglages › Recherche › Indexeurs. Code : `app/src/main/kotlin/fr/lillite/partage/Prefs.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `name` | `String` | `(obligatoire)` | — |
| `url` | `String` | `(obligatoire)` | — |
| `apiKey` | `String` | `(obligatoire)` | — |
| `enabled` | `Boolean` | `true` | — |
| `kind` | `String` | `"torznab"` | "torznab", or "rss" for a search feed whose address contains {q}. |

## Réglages imbriqués : `SavedFilter` (`SavedFilter`, 12 réglages)

Où : champ de type `SavedFilter` d'un réglage ci-dessus. Code : `app/src/main/kotlin/fr/lillite/partage/wishes/SavedFilter.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `name` | `String` | `(obligatoire)` | — |
| `minMb` | `String` | `""` | — |
| `maxMb` | `String` | `""` | — |
| `ext` | `String` | `""` | — |
| `minSources` | `String` | `""` | — |
| `minComplete` | `String` | `""` | — |
| `codec` | `String` | `""` | — |
| `minBitrate` | `String` | `""` | — |
| `minMinutes` | `String` | `""` | — |
| `kinds` | `Set<String>` | `emptySet()` | — |
| `minRes` | `Int` | `0` | — |
| `lang` | `String` | `""` | — |

## Réglages imbriqués : `RateSchedule` (`RateSchedule`, 4 réglages)

Où : champ de type `RateSchedule` d'un réglage ci-dessus. Code : `net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtTools.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `enabled` | `Boolean` | `false` | — |
| `fromMinute` | `Int` | `8 * 60` | — |
| `toMinute` | `Int` | `20 * 60` | — |
| `days` | `Set<Int>` | `(1..7).toSet()` | ISO days, 1 = Monday … 7 = Sunday. |

## Réglages imbriqués : `TrackerRule` (`TrackerRule`, 8 réglages)

Où : champ de type `TrackerRule` d'un réglage ci-dessus. Code : `net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtTrackerTools.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `host` | `String` | `(obligatoire)` | Host of the tracker, « tracker.example.org » (a sub-domain matches too). |
| `downloadLimit` | `Int` | `0` | — |
| `uploadLimit` | `Int` | `0` | — |
| `ratio` | `Float?` | `null` | — |
| `seedMinutes` | `Int?` | `null` | — |
| `category` | `String` | `""` | — |
| `tags` | `Set<String>` | `emptySet()` | — |
| `endAction` | `EndAction?` | `null` | — |

## Réglages imbriqués : `RateGroup` (`RateGroup`, 6 réglages)

Où : champ de type `RateGroup` d'un réglage ci-dessus. Code : `net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtRates.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `name` | `String` | `(obligatoire)` | — |
| `category` | `String` | `""` | Torrents of this category (« Films » covers « Films/HD »), empty = not by category. |
| `tag` | `String` | `""` | Torrents with this tag, empty = not by tag. |
| `members` | `Set<String>` | `emptySet()` | Torrents put in this group by hand (LD-10). |
| `downloadLimit` | `Int` | `0` | — |
| `uploadLimit` | `Int` | `0` | — |

## Réglages imbriqués : `AutoUploadBounds` (`AutoUploadBounds`, 3 réglages)

Où : champ de type `AutoUploadBounds` d'un réglage ci-dessus. Code : `net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtRates.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `floorKiB` | `Int` | `16` | Never below, KiB/s (16 = the value of OPT-3). |
| `ceilingKiB` | `Int` | `0` | Never above, KiB/s, 0 = no ceiling. |
| `highDeltaMs` | `Int` | `150` | Extra delay (ms) that means the uplink queue fills (150 = the value of OPT-3). |

## Réglages imbriqués : `NetworkLimits` (`NetworkLimits`, 11 réglages)

Où : champ de type `NetworkLimits` d'un réglage ci-dessus. Code : `net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtRates.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `mobileDownload` | `Int` | `0` | LD-14: limits on mobile data, in bytes/s (0 = the general ones). |
| `mobileUpload` | `Int` | `0` | — |
| `uploadOnlyOnWifi` | `Boolean` | `false` | LD-15: sharing only on Wi-Fi, only on the charger. |
| `uploadOnlyCharging` | `Boolean` | `false` | — |
| `roaming` | `Roaming` | `Roaming.LIMIT` | LD-17: what roaming does. |
| `roamingDownload` | `Int` | `64 * 1024` | — |
| `roamingUpload` | `Int` | `16 * 1024` | — |
| `duringCall` | `CallMode` | `CallMode.NOTHING` | LD-18: during a call or while another app plays sound. |
| `callUpload` | `Int` | `16 * 1024` | — |
| `callDownload` | `Int` | `128 * 1024` | — |
| `duringMedia` | `Boolean` | `false` | LD-18: sound played by another app (a video, music) counts as a call. |

## Réglages imbriqués : `MobileQuota` (`MobileQuota`, 3 réglages)

Où : champ de type `MobileQuota` d'un réglage ci-dessus. Code : `net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtRates.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `bytes` | `Long` | `0` | Bytes per month, 0 = no quota. |
| `startDay` | `Int` | `1` | Day of the month the count starts again (1 to 28). |
| `warnPercent` | `Int` | `80` | Share (percent) at which a warning is shown. |

## Réglages imbriqués : `WeekGrid` (`WeekGrid`, 4 réglages)

Où : champ de type `WeekGrid` d'un réglage ci-dessus. Code : `net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtAutomation.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `enabled` | `Boolean` | `false` | — |
| `cells` | `String` | `"F".repeat(HOURS)` | 168 letters: F full, R reduced, U upload only, D download only, P pause. |
| `reducedDownload` | `Int` | `512 * 1024` | Limits of [GridAction.REDUCED], bytes/s (0 = none). |
| `reducedUpload` | `Int` | `128 * 1024` | — |

## Réglages imbriqués : `AutoRemove` (`AutoRemove`, 7 réglages)

Où : champ de type `AutoRemove` d'un réglage ci-dessus. Code : `net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtAutomation.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `enabled` | `Boolean` | `false` | — |
| `ratio` | `Float` | `0f` | Removed once this ratio is reached (0 = not by ratio). |
| `ageDays` | `Int` | `0` | Removed this many days after completion (0 = not by age). |
| `minFreeMiB` | `Long` | `0` | Removed, oldest complete first, while the free space is under this (MiB, 0 = not by space). |
| `withFiles` | `Boolean` | `false` | The files go with the torrent. |
| `keepCategories` | `Set<String>` | `emptySet()` | Never removed: torrents of these categories (a sub-category is covered). |
| `includePrivate` | `Boolean` | `false` | Private torrents too (their tracker often asks for a seeding time: off by default). |

## Réglages imbriqués : `CountryFilter` (`CountryFilter`, 2 réglages)

Où : champ de type `CountryFilter` d'un réglage ci-dessus. Code : `net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtSecurity.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `mode` | `Mode` | `Mode.OFF` | — |
| `countries` | `Set<String>` | `emptySet()` | ISO 3166 codes, upper case (« FR », « US »). |

## Profils BitTorrent (`BtSettings.preset`)

Valeurs que chaque profil change par rapport aux défauts ci-dessus (« — » : valeur par défaut).
Le profil « Données mobiles » reprend « Vitesse maximale » sauf le nombre de connexions : derrière
l'adresse partagée d'un opérateur (CGNAT), chaque pair occupe un des quelques centaines de ports que
l'opérateur attribue au téléphone, partagés avec eMule et les autres applis.

| Réglage | `MAX_SPEED` | `BALANCED` | `BATTERY` | `MOBILE_DATA` | `POOR_LINK` |
|---|---|---|---|---|---|
| `activeDownloads` | `20` | — | `3` | `20` | `1` |
| `activeLimit` | `200` | — | `6` | `200` | `3` |
| `activeSeeds` | `50` | — | `2` | `50` | `1` |
| `aioThreads` | `8` | — | `2` | `8` | `2` |
| `boostBelowPeers` | `50` | — | — | `50` | — |
| `checkingMemBlocks` | `2048` | — | `128` | `2048` | `128` |
| `connectionsLimit` | `2000` | — | `150` | `MOBILE_CONNECTIONS` (= 500) | `50` |
| `connectionsPerSecond` | `100` | — | `10` | `100` | `8` |
| `connectionsPerTorrent` | `500` | — | `60` | `MOBILE_CONNECTIONS_PER_TORRENT` (= 200) | `30` |
| `dhtAggressiveLookups` | — | — | `false` | — | — |
| `dhtIndexer` | `true` | — | — | `true` | — |
| `dhtIndexerOnMobile` | `true` | — | — | `true` | — |
| `dhtSearchBranching` | `16` | — | `5` | `16` | `5` |
| `filePoolSize` | `500` | — | `40` | `500` | `40` |
| `hashingThreads` | `0` | — | `1` | `0` | `1` |
| `maxOutRequestQueue` | `2000` | — | `500` | `2000` | `300` |
| `maxPeerlistSize` | `50000` | — | `3000` | `50000` | `2000` |
| `maxQueuedDiskMiB` | `64` | — | `2` | `64` | `2` |
| `multipleConnectionsPerIp` | `true` | — | — | `true` | — |
| `numWant` | `400` | — | `100` | `400` | `50` |
| `peerConnectTimeout` | — | — | — | — | `20` |
| `peerTimeout` | — | — | — | — | `240` |
| `requestTimeout` | — | — | — | — | `60` |
| `sendBufferKiB` | `4096` | — | `512` | `4096` | `256` |
| `torrentConnectBoost` | `500` | — | `30` | `MOBILE_CONNECTIONS_PER_TORRENT` (= 200) | `30` |
| `uploadSlots` | `50` | — | `8` | `50` | `4` |
| `uploadSlotsPerTorrent` | `16` | — | `4` | `16` | `2` |

Total : 603 réglages documentés.
