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
  VirusTotal sont scellés par le coffre Android ; le mot de passe du proxy et la clé d'un indexeur Torznab
  ajouté à la main sont dans `UserSettings`, scellés eux aussi dans le JSON enregistré (`SealedFields`).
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
- Le nombre de réglages de chaque classe et le total sont affichés par le contrôle (journal et résumé du
  robot « Origines et confidentialité de la doc »), jamais écrits ici : deux pull requests qui ajoutaient
  chacune un réglage se heurtaient sur ces nombres.

## Réglages généraux (`UserSettings`)

Où : Réglages (écran principal) et ses sous-pages. Code : `app/src/main/kotlin/fr/lillite/partage/Prefs.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `wifiOnly` | `Boolean` | `false` | — |
| `poorLink` | `Boolean` | `false` | — |
| `theme` | `String` | `"system"` | "system", "light" or "dark". |
| `dynamicColor` | `Boolean` | `true` | Material You colours from the wallpaper (Android 12 and later). |
| `display` | `DisplaySettings` | `DisplaySettings()` | Text size, interface scale, compact mode, accent colour and the rest of Réglages › Apparence (cahier AF). |
| `webPages` | `WebPageSettings` | `WebPageSettings()` | Dark web pages, forced zoom, text size and the exceptions per site (AF-31 to AF-34, Apparence › Pages web). |
| `keepAwake` | `Boolean` | `true` | Keep the processor (and Wi-Fi) awake while something transfers, screen off. Off: Android may put the phone to sleep and transfers slow down or stop until it wakes, but the battery lasts longer. |
| `cpuLimit` | `fr.lillite.partage.core.cpu.CpuLimitSettings` | `fr.lillite.partage.core.cpu.CpuLimitSettings()` | PF-I1: limit of the processor. By default automatic: nothing while the phone is cold, gentle steps when Android reports heat. Laid over the other settings, never written into them. |
| `privateLockScreen` | `Boolean` | `false` | Lock screen: messages and file names hidden in notifications (CF-71). |
| `appLock` | `String` | `"OFF"` | App lock (CF-78): « OFF », « APP » or « MESSAGES » (LockMode); off by default. |
| `appLockDelayS` | `Int` | `30` | Seconds away before the lock is asked again (0: each time). |
| `secureScreen` | `Int` | `0` | Protected screen (CF-79): 0 off, 1 preview hidden in the recent apps, 2 screenshots blocked too. |
| `encryptPrivate` | `Boolean` | `true` | Private data written encrypted with the Keystore's key (CF-80): conversations, friends, histories, wishes. |
| `vpnKillSwitch` | `Boolean` | `false` | One kill switch (CF-83): VPN down, BitTorrent, eMule and the sites' search stop together. Off: only for VPN users. |
| **Automation, backup (CF-63 to CF-68, CF-86 to CF-90)** | | | |
| `profiles` | `List<fr.lillite.partage.core.automation.SettingsProfile>` | `emptyList()` | Profiles: named parts of the settings applied by the network rules and the « si… alors… » rules (CF-66, CF-86). |
| `networkRules` | `List<fr.lillite.partage.core.automation.NetworkRule>` | `emptyList()` | A profile per known Wi-Fi, public Wi-Fi, mobile data (CF-66). Empty: nothing changes by itself. |
| `autoRules` | `List<fr.lillite.partage.core.automation.AutoRule>` | `emptyList()` | « Si… alors… » rules (CF-86). |
| `stopWhenDone` | `Int` | `0` | Stop the app when everything is done (CF-88): 0 never, 1 every download finished, 2 finished and ratio reached. |
| `stopRatio` | `Float` | `2f` | — |
| `backupEveryDays` | `Int` | `0` | Scheduled backup (CF-64): every 1 (daily) or 7 (weekly) days, 0 off; into [backupFolder] (a folder chosen in Android's picker), keeping the [backupKeep] newest. |
| `backupFolder` | `String` | `""` | — |
| `backupKeep` | `Int` | `5` | — |
| `lastBackupAt` | `Long` | `0` | — |
| `externalCommands` | `Boolean` | `false` | Tasker / Automate commands (CF-87), off by default; each command must carry the code shown in the settings. |
| `remoteDevices` | `List<RemoteDevice>` | `emptyList()` | Other Partage P2P driven from this one (CF-89): name and address of their web interface. |
| `chargingOnly` | `Boolean` | `false` | Pause every transfer while the phone is not charging. |
| `lowBatteryPercent` | `Int` | `0` | Pause every transfer below this battery level when not charging; 0 (« Jamais », the default) turns the rule off. |
| `importMinFreeGb` | `Int` | `1` | RS-99, RS-111: an import of a list stops leaving at least this many GB free (or [importFreePercent] % of the storage, whichever is bigger). |
| `importFreePercent` | `Int` | `5` | RS-99, RS-111: an import of a list stops leaving at least this share of the storage free. |
| `listUpdateDays` | `Int` | `30` | RS-103: the lists of the catalogue imported once are looked at again every this many days, on Wi-Fi and charging (never when 0). |
| `indexMaxTorrents` | `Int` | `0` | RS-109: torrents the index keeps, beyond 5 millions too, within the free space (0: the automatic size of RS-70). |
| `enrichPerDay` | `Int` | `20_000` | RS-104: imported torrents enriched each day (their metadata, their sources), on Wi-Fi only; 0: never. Each one asked shows the phone's address as interested in it, hence the cap. |
| `archiveHarvest` | `Boolean` | `true` | RS-101: Internet Archive harvested day after day (on Wi-Fi and charging only), on by default like the other sources. |
| `archiveCollections` | `List<String>` | `fr.lillite.partage.core.index.ArchiveHarvest.DEFAULT_COLLECTIONS` | RS-101: the Internet Archive collections harvested. |
| `instanceDaily` | `Boolean` | `true` | RS-102: the user's own instance, once set, gives its new torrents every day (Wi-Fi and charging). |
| `ipv6Firewall` | `Boolean` | `true` | Ask the box to let incoming IPv6 connections through to our ports (UPnP IGD 2, PCP). |
| `openWithoutBox` | `Boolean` | `true` | TM-11: eMule and BitTorrent open their TCP port through the operator when no box can (mobile data, two boxes). |
| `wifiAndMobile` | `Boolean` | `false` | VT-T15: BitTorrent downloads through the Wi-Fi and the mobile data at the same time. Off: it uses the mobile plan. |
| `mobileBesideDayGo` | `Int` | `5` | VT-T15: mobile data [wifiAndMobile] may use in a day, in GB; 0: no limit. |
| `mobileBesideMonthGo` | `Int` | `50` | VT-T15: mobile data [wifiAndMobile] may use in a month, in GB; 0: no limit. |
| `autoPortTest` | `Boolean` | `true` | CX-59: « Tester mes ports » runs by itself once per network (2 min after arriving, at most once an hour). |
| `startOnBoot` | `Boolean` | `true` | Start the transfer service when the phone boots: transfers go on after a restart. |
| `webUi` | `Boolean` | `false` | Remote control page for a computer on the same network. |
| `webUiPort` | `Int` | `8080` | — |
| `webUiPassword` | `String` | `""` | — |
| `webUiGuestPassword` | `String` | `""` | Guest account of the web interface: read only (empty: none). |
| `webUiTotp` | `Boolean` | `false` | Web interface (CF-84): one-time code of an authenticator app asked after the password (secret kept sealed). |
| `webUiLoginAlert` | `Boolean` | `true` | Web interface (CF-84): a notification on the phone at each sign-in, and after failed attempts. |
| `webUiHttps` | `Boolean` | `false` | LE-3: HTTPS on the web interface's port (certificate made in the Keystore, or imported); off: HTTP as before. |
| `webUiHttpsRedirect` | `Boolean` | `true` | LE-4: with HTTPS, a browser that comes in plain HTTP is sent to HTTPS on the same port. |
| `webUiAllowed` | `String` | `WEB_UI_LOCAL_NETWORKS` | LE-6: the networks allowed to reach the web interface (CIDR, one per line); others are cut before anything is read. |
| `webUiTrusted` | `String` | `""` | LE-7: networks signed in without a password, read and write but never the administration (empty: none). |
| `webUiHosts` | `String` | `WEB_UI_HOST_NAMES` | LE-6: names the browser or client may use besides IP addresses, localhost and « .local », one per line, « *.lan » for a whole suffix; by default the private suffixes of home networks and Tailscale. |
| `webUiMdns` | `Boolean` | `true` | LE-12: the web interface announced on the local network (mDNS « Partage P2P »). |
| `webUiQbtApi` | `Boolean` | `true` | LE-14: the qBittorrent-compatible API under /api/v2 (Sonarr, Radarr, nzb360, LunaSea…). |
| **LE-46..LE-51: notifications by Telegram and e-mail, all off until the user sets one up** | | | |
| `remoteNotifyKinds` | `Set<String>` | `REMOTE_NOTIFY_KINDS` | LE-46: what is told (NotifyKind keys): all kinds, but nothing is sent before a channel is on. |
| `remoteNotifyNames` | `Boolean` | `false` | LE-51: torrent names in the messages (off: only « Téléchargement terminé »). |
| `remoteNotifyDiskMiB` | `Int` | `1024` | LE-46: free space (MiB) under which « disque presque plein » is told. |
| `telegramOn` | `Boolean` | `false` | LE-47: Telegram on; the bot token is sealed apart (notify-secrets.bin), never here. |
| `telegramChat` | `Long` | `0` | LE-47: the conversation the bot writes to and obeys (0 = none chosen). |
| `telegramCommands` | `Boolean` | `false` | LE-48: the bot's commands (/liste, /pause…), only from [telegramChat]. |
| `mailOn` | `Boolean` | `false` | LE-49: e-mail on; the application password is sealed apart. |
| `smtpHost` | `String` | `""` | — |
| `smtpPort` | `Int` | `587` | — |
| `smtpTls` | `Boolean` | `false` | LE-49: TLS from the first byte (465); false = STARTTLS (587). |
| `smtpUser` | `String` | `""` | — |
| `mailFrom` | `String` | `""` | — |
| `mailTo` | `String` | `""` | One address, or several separated by commas. |
| `bt` | `BtSettings?` | `null` | Every BitTorrent engine setting; null until first launch picks the profile that suits the phone. |
| `bittorrent` | `Boolean` | `true` | — |
| `ed2k` | `Boolean` | `true` | — |
| `kad` | `Boolean` | `true` | — |
| `emule` | `EmuleSettings` | `EmuleSettings()` | — |
| `internetArchive` | `Boolean` | `true` | — |
| `fluxLiveMode` | `String` | `"continu"` | DG-31: how the Flux reads the sites of its « En direct » sources (public sites, PeerTube, Internet Archive, and account sites when turned on): « continu » in the background too, at a polite rhythm; « ecran » only while the live screen is open; « coupe » never. |
| `fluxLiveMinutes` | `Int` | `15` | DG-31: minutes between two readings of one site in the background (never below the site's own rhythm: 15 min public, 30 min with account). |
| `fluxEnrich` | `Boolean` | `true` | RS-43: the Flux's public torrents get their sources counted as the search's results are (same pace, same trackers, the DHT part with countSearchSourcesDht), and those a feed gives as a magnet only get their size and files from peers (BEP 9). Never a private torrent. On: its bench (rs43, 24 Dec.) took the complete entries from 0 % to 36 % (median of two rounds). |
| `peertube` | `Boolean` | `true` | PeerTube videos through Sepia Search (the shared index of PeerTube servers), downloaded by their torrent. |
| `indexers` | `List<Indexer>` | `emptyList()` | — |
| `disabledSources` | `Set<String>` | `emptySet()` | Built-in public catalogues the user switched off, by name. |
| `btFolder` | `String` | `""` | Where BitTorrent downloads go by default; empty: the phone's public Download folder. |
| `emuleFolder` | `String` | `""` | Where eMule downloads go; empty: Download/eMule. eMule shares everything in its folder, so it gets its own sub-folder: the rest of Download is not shared. |
| `favoriteFolders` | `List<String>` | `emptyList()` | Folders the browser shows first (absolute paths). |
| `recentFolders` | `List<String>` | `emptyList()` | — |
| `detailedLog` | `Boolean` | `false` | Detailed log: every libtorrent alert and HTTP request too (bigger files). |
| `diagnosticParts` | `Set<String>` | `fr.lillite.partage.core.DiagnosticFile.DEFAULT_IDS` | Parts ticked in the diagnostic file, by id (JD-9); every part by default. |
| `diagnosticClean` | `Boolean` | `true` | The diagnostic file goes through the report cleaner: IP, names, hashes, nicknames, messages, folders (JD-10). |
| `diagnosticGzip` | `Boolean` | `false` | The diagnostic file is saved and shared compressed, .txt.gz (JD-12). |
| `diagnosticPeriod` | `String` | `"tout"` | Period of the diagnostic file, by id (JD-34, JD-41): « tout », « heure », « jour » or « lancement »; a precise period is not kept. |
| `diagnosticSplit` | `Long` | `fr.lillite.partage.core.DiagnosticFile.SPLIT_DEFAULT` | The diagnostic file is split in pieces of at most this many bytes (JD-42); 0 = never split. |
| **Search** | | | |
| `searchEmule` | `Boolean` | `true` | Network selector of the search screen (Tout = both), remembered between searches. |
| `searchBittorrent` | `Boolean` | `true` | — |
| `searchI2p` | `Boolean` | `true` | LD-41: the search sites on I2P (« .i2p » addresses) are asked, through the I2P router. |
| `i2pHttpProxy` | `String` | `""` | LD-41: HTTP proxy of the I2P router for the « .i2p » sites, « hôte:port »; empty = automatic (the built-in router, or port 4444 of the I2P app given as BitTorrent's I2P proxy). |
| `emuleSearchMode` | `String` | `"all"` | eMule search: "all" (server, global, Kad), "server", "global" or "kad". |
| `blockedWords` | `List<String>` | `emptyList()` | Results whose name holds one of these words are never shown (ED-25). |
| `hideFakes` | `Boolean` | `false` | Hide fakes and suspects instead of showing them in red. |
| `liveSearch` | `Boolean` | `true` | The open search keeps asking its sources for files published since, at a careful rhythm. |
| `countSearchSources` | `Boolean` | `true` | RS-26, RS-27: the public BitTorrent results without sources get theirs from the public trackers (the DHT below). |
| `countSearchSourcesDht` | `Boolean` | `false` | RS-26: the results no public tracker knows are also asked to the DHT (off: +1 point at the bench). |
| `showOrigins` | `Boolean` | `true` | Each result shows the sites and networks that gave it (« Trouvé sur »). |
| `searchHistoryOff` | `Boolean` | `false` | The searches typed are not kept (history off); what was kept stays until cleared. |
| `findRecentOff` | `Boolean` | `false` | OA-33: the universal search keeps no recent searches; what was kept stays until cleared. |
| `openedPagesOff` | `Boolean` | `false` | OA-71: the pages and settings opened last are not kept; what was kept stays until cleared. |
| `mediaDbsOff` | `Set<String>` | `emptySet()` | Media databases (works search) the user switched off; the others are asked when they have their key. |
| `imdbFiles` | `Boolean` | `false` | IMDb's own files, kept on the phone: an option, off by default, fetched on Wi-Fi only. |
| `workTitles` | `Int` | `12` | Titles of a work searched together by « Chercher les fichiers », the chosen one included (OE-7, OE-42): each source is asked them one after the other; private trackers 3 at most. |
| `carefulTitles` | `Int` | `3` | Titles of a work sent to each site with an account (private trackers, OE-45), the main one included: 1 to 6. The next title only when the ones before found nothing, 5 s apart at least. |
| `furtherQueries` | `Int` | `3` | Further requests each public source gets at one push of « Chercher encore plus » (RS-196): 1 to 10; none for the sites with an account. |
| `imdbAkas` | `Boolean` | `false` | IMDb's titles in every language (OE-25): an option, off by default, needs IMDb's files, Wi-Fi only. |
| `animeOffline` | `Boolean` | `false` | The anime offline database (OE-36): an option, off by default, fetched on Wi-Fi only. |
| `workLanguages` | `List<String>` | `emptyList()` | OE-49: languages a work's titles are ticked in by default on its card, in order (language keys of [fr.lillite.partage.core.TitleLanguages]); empty = every language, as before. |
| `exactDefault` | `Boolean` | `false` | OE-53: the « Exacte » chip is on when the search screen opens (off by default: a choice at each search). |
| `exactKind` | `String` | `"PHRASE"` | OE-54, OE-55, OE-65: how exact (an [fr.lillite.partage.core.ExactSearch.code]: mode, case, accents). |
| `savedSearchHours` | `Int` | `6` | Saved searches with an alert are checked this often, in hours. |
| `searchSort` | `String` | `"RELEVANCE"` | Order of the result list (CF-37): a [fr.lillite.partage.core.search.ResultSort] name. |
| `hideOwned` | `Boolean` | `false` | Results already here (shared, downloading, downloaded, deleted since) are hidden (CF-38). |
| `wishHours` | `Int` | `6` | Wishes and followed series are searched this often, in hours (CF-43, CF-44). |
| `savedFilters` | `List<fr.lillite.partage.wishes.SavedFilter>` | `emptyList()` | Search filters saved under a name (CF-40). |
| `startOnOpen` | `Boolean` | `true` | Start the networks as soon as the app is opened (screen shown), not only at the first search or download. On by default: without it the Home screen stayed on « démarrage en cours… » until the user did something. |
| `parallelStart` | `Boolean` | `true` | BitTorrent and eMule start at the same time instead of one after the other (CX-15). On by default; off brings back the old order, kept as a fallback. |
| **Socle** | | | |
| `clipboardLinks` | `Boolean` | `true` | A magnet or ed2k link copied elsewhere is offered when the app comes back (CF-31). |
| `startTab` | `String` | `"home"` | Tab shown when the app opens (CF-57): one of [Tabs.ALL]. The Accueil since the cahier OA (OA-12). |
| `tabOrder` | `List<String>` | `Tabs.ALL` | Order of the bottom tabs (CF-57); missing ones are added at the end. |
| `barVersion` | `Int` | `0` | 1 once [tabOrder] went through [Tabs.migrate] (the « Flux » page and « Plus »), 2 once through [Tabs.organize] (cahier OA), each done once only. |
| `barSize` | `Int` | `Tabs.DEFAULT_BAR` | OA-10: how many pages of [tabOrder] the bottom bar shows (1 to [Tabs.BAR]) before « Plus ». |
| `railAll` | `Boolean` | `false` | OA-15: on a wide screen, the side rail shows every page instead of the bar's pages and « Plus ». |
| `allSettings` | `Boolean` | `false` | OA-41: every setting is shown (« Tous ») ; otherwise only the essential ones, the others folded under « Afficher les N réglages avancés » (a changed one always shown). Off for a new installation, on for the phones that had the app before ([levelsVersion]). |
| `levelsVersion` | `Int` | `0` | OA-41: 1 once [allSettings] was set for a phone that had the app before the levels, done once only. |
| `onboardingDone` | `Boolean` | `false` | The first-launch assistant was completed or skipped (CF-55). |
| `emuleFirstDownloadTip` | `Boolean` | `false` | EM-25: the « eMule files sometimes start slowly » bubble was shown (once, at the first eMule download). |
| `newsSeen` | `List<String>` | `emptyList()` | Titles of the « Nouveautés » sections already shown (CF-60). |
| `tourSeen` | `Set<String>` | `emptySet()` | OA-76: the guided tours already shown (the one of the reorganisation: « oa »). |
| **Notifications et Android** | | | |
| `transferNotifications` | `Boolean` | `true` | One notification per running download, with progress, Pause and Open (CF-32). |
| `liveUpdates` | `Boolean` | `true` | Android 16 and later: downloads as live updates in the status bar and on the lock screen (CF-69). |
| `quietHours` | `Boolean` | `false` | Quiet hours (CF-70): notifications silent between [quietFrom] and [quietTo] (minutes of the day), a summary after. |
| `quietFrom` | `Int` | `23 * 60` | — |
| `quietTo` | `Int` | `7 * 60` | — |
| `autoUpdateCheck` | `Boolean` | `true` | Look for a new version on GitHub once a day (mise à jour intégrée). Sends nothing about the user. |
| `preReleases` | `Boolean` | `true` | Offer test versions (pre-releases) too. Off on a new installation of a final version (RL-36, [freshSettings]). |
| `testVersionsUntilStable` | `Boolean` | `false` | RL-36: a final version installed before it is published still gets the next test versions, until the first stable one is out. |
| `autoDownloadUpdate` | `Boolean` | `true` | Download a new version as soon as it is found (installation still asks, unless Android allows it silently). |
| `files` | `FilesSettings` | `FilesSettings()` | What happens to finished files (lot F). |
| `player` | `fr.lillite.partage.core.media.PlayerSettings` | `fr.lillite.partage.core.media.PlayerSettings()` | The built-in player (cahier LG, Réglages › Lecteur), shared by BitTorrent, eMule and « Mes fichiers ». |
| `btTab` | `BtTabSettings` | `BtTabSettings()` | The BitTorrent tab: list layout, units, notifications (lot 1a, LA-4, LA-14 to LA-21). |
| `defaultsRev` | `Int` | `0` | 1 once the defaults of 9 Dec. 2026 (« tout à fond ») were applied to settings saved before ([maxed]); 2 once the DHT routers added that day were given to them. |
| `everywhereBefore` | `Set<String>` | `emptySet()` | RS-41: the sources « Chercher partout » turned on, that were off before (to put back when it goes off). |
| `everywherePending` | `Boolean` | `false` | RS-41: a new install, whose BitTorrent settings are not made yet: « Chercher partout » is on once they are. |

## eMule (eD2k et Kad) (`EmuleSettings`)

Où : Réglages › eMule ; champ `emule` de UserSettings. Code : `app/src/main/kotlin/fr/lillite/partage/Prefs.kt`.

« Genre » : un réglage technique revient à sa valeur conseillée avec le bouton « Réglages recommandés »
(Réglages › eMule) ; un réglage personnel n'est jamais changé par ce bouton ; un réglage interne est tenu
par l'appli. Valeur conseillée : celle du profil automatique du téléphone (défaut ci-dessous sur un
téléphone récent ; profil Équilibré sous 3 Go de mémoire ou 4 cœurs). Catalogue : `app/src/main/kotlin/fr/lillite/partage/EmuleSettingsCatalog.kt`.

| Réglage | Type | Défaut | Genre | Libellé dans l'appli | Aide affichée ou commentaire du code |
|---|---|---|---|---|---|
| `onMobile` | `Boolean` | `true` | personnel | eMule en données mobiles | eMule tourne aussi en 4G/5G. En données mobiles l'opérateur partage presque toujours ton adresse avec d'autres abonnés (CGNAT) : tu auras une ID basse, ce n'est pas grave, tu télécharges quand même. Consomme du forfait. |
| **Connection** | | | | | |
| `tcpPort` | `Int` | `0` | personnel | Port TCP | La porte par laquelle les autres clients et les serveurs te contactent. Choisie au hasard au premier démarrage puis gardée, pour qu'une redirection faite sur ta box reste valable. |
| `udpPort` | `Int` | `0` | personnel | Port UDP | Sert à Kad, aux sources UDP et à la recherche globale. 0 : le port TCP + 10. |
| `portMapping` | `Boolean` | `true` | technique | Ouvrir les ports sur la box | L'appli demande à ta box (UPnP, NAT-PMP ou PCP) de laisser entrer les autres clients : c'est ce qui donne l'ID haute, donc plus de sources. Sans effet en données mobiles (CGNAT). |
| `mapPcp` | `Boolean` | `true` | technique | Méthode PCP | Le langage le plus récent pour demander un port à la box (RFC 6887). À couper seulement si ta box se comporte mal avec. |
| `mapNatPmp` | `Boolean` | `true` | technique | Méthode NAT-PMP | Le langage des box Apple et de nombreux routeurs (RFC 6886). Un « oui » NAT-PMP est vérifié par UPnP quand la box le permet. |
| `mapUpnp` | `Boolean` | `true` | technique | Méthode UPnP | Le langage le plus répandu (UPnP IGD). Sert aussi à vérifier que la box a vraiment créé la règle. |
| `portLeaseMinutes` | `Int` | `120` | technique | Durée du bail des ports | Combien de temps la box garde un port ouvert sans nouvelle demande. L'appli le redemande à mi-parcours, et la box le referme seule si le téléphone s'en va. |
| `portCheck` | `Boolean` | `true` | technique | Vérifier les ports toutes les 10 min | L'appli demande à la box si elle garde bien les ports ouverts (une petite requête locale par port) et les rouvre si elle les a oubliés, par exemple après un redémarrage. |
| `portConflictMove` | `Boolean` | `true` | technique | Changer de port en cas de conflit | Si la box redirige déjà le port vers un autre appareil, l'appli prend le port public libre suivant (jusqu'à 10) et l'annonce aux serveurs et à Kad. Une ancienne règle de ce téléphone est simplement remplacée. |
| `portBusyNext` | `Boolean` | `true` | technique | Changer de port s'il est pris sur le téléphone | Si une autre appli écoute déjà sur le port TCP ou UDP d'eMule, eMule prend le port libre suivant (jusqu'à 10), l'annonce et le garde. Jamais pour les ports d'un VPN. |
| `serverKeepAlive` | `Boolean` | `true` | technique | Maintien en vie du lien serveur | Le système vérifie de lui-même que le lien avec le serveur est vivant (au bout de longues minutes de silence). Le contrôle du serveur chaque minute, toujours actif, voit un lien coupé en 90 s au plus et eMule passe au serveur suivant. |
| `socketBufferKb` | `Int` | `0` | technique | Tampons des connexions | Mémoire d'envoi et de réception de chaque connexion. « Système » laisse Android l'ajuster tout seul, ce qui est le plus rapide dans presque tous les cas ; une taille fixe peut aider sur une box très lointaine. |
| `networkMode` | `Int` | `0` | personnel | Réseau utilisé | Sur quels réseaux eMule tourne : Wi-Fi et données mobiles (si autorisées au-dessus), Wi-Fi seulement, ou données mobiles seulement. |
| `maxConnections` | `Int` | `2_000` | technique | Connexions max. | Nombre de connexions ouvertes en même temps, vers les sources, les serveurs et Kad. Plus il y en a, plus de sources travaillent à la fois. Seul vrai garde-fou : la mémoire du téléphone et le routeur de l'opérateur. Aucune source n'est perdue au-delà : elle attend son tour. |
| `newConnectionsPer5s` | `Int` | `100` | technique | Nouvelles connexions par 5 s | Vitesse à laquelle eMule ouvre de nouvelles connexions. Trop d'un coup peut saturer une vieille box ; 100 convient aux box et téléphones récents (eMule : 20). |
| `halfOpen` | `Int` | `100` | technique | Connexions semi-ouvertes max. | Connexions en cours d'ouverture à la fois (le client d'en face n'a pas encore répondu). |
| `connectTimeout` | `Int` | `30` | technique | Délai d'ouverture d'une connexion | Secondes d'attente avant d'abandonner un client qui ne répond pas. |
| `idleTimeout` | `Int` | `40` | technique | Délai d'inactivité | Secondes de silence avant de fermer une connexion qui ne sert plus. |
| `servers` | `Boolean` | `true` | technique | Connexion aux serveurs | Se connecter aux serveurs eD2k : ils donnent des sources et des résultats de recherche. Désactivé, eMule n'utilise que Kad. |
| `autoConnect` | `Boolean` | `true` | technique | Connexion automatique | Se connecter à un serveur au démarrage et après une coupure, sans rien toucher. |
| `favoritesOnly` | `Boolean` | `false` | personnel | Serveurs favoris seulement | N'utiliser que les serveurs marqués comme favoris (statiques). Utile seulement si tu as choisi tes serveurs toi-même. |
| `secondaryWifi` | `Int` | `3` | technique | Serveurs secondaires en Wi-Fi | Connexions en plus du serveur principal : plus de sources et des rappels d'ID basse par chacun. De 0 à 30, ou tous. Choix par serveur : onglet Serveurs. |
| `secondaryMobile` | `Int` | `3` | technique | Serveurs secondaires en données mobiles | Pareil en données mobiles, de 0 à 30 ou tous. Chaque connexion garde la radio un peu plus éveillée. |
| `globalSearch` | `Boolean` | `true` | technique | Recherche globale UDP | Chaque recherche interroge tous les serveurs connus, pas seulement celui où tu es connecté : beaucoup plus de résultats. |
| `udpSources` | `Boolean` | `true` | technique | Sources UDP sur tous les serveurs | Demande régulièrement les sources de tes fichiers à tous les serveurs de la liste, pas seulement au tien. |
| `updateListOnStart` | `Boolean` | `true` | technique | Mise à jour de la liste au démarrage | Télécharge une liste de serveurs à jour depuis les annuaires, au plus toutes les 6 heures. La liste livrée avec l'appli sert en attendant. |
| `listUrls` | `List<String>` | `fr.lillite.partage.ed2k.ServerList.DEFAULT_URLS` | personnel | Annuaires de serveurs (server.met) | Adresses d'où la liste des serveurs est mise à jour. Les adresses que tu ajoutes ou retires sont gardées. |
| `offeredListUrls` | `List<String>` | `emptyList()` | interne | Annuaires déjà proposés | Adresses par défaut déjà ajoutées à cette installation (une adresse que tu as retirée n'est pas remise). |
| `lastListUpdate` | `Long` | `0` | interne | Dernière mise à jour de la liste | Date de la dernière mise à jour de la liste des serveurs. |
| `addAnnouncedServers` | `Boolean` | `true` | technique | Ajouter les serveurs annoncés | Les serveurs connectés donnent l'adresse de leurs voisins ; ils rejoignent ta liste. |
| `addClientServers` | `Boolean` | `false` | technique | Ajouter les serveurs des autres clients | Les clients qui te demandent un fichier disent sur quel serveur ils sont. Ce serveur rejoint ta liste, mis à l'écart tant qu'il n'est pas vérifié, 20 par heure au plus. Éteint par défaut : beaucoup de faux serveurs circulent ainsi, qui peuvent espionner tes recherches ou renvoyer de faux fichiers. |
| `maxServerFails` | `Int` | `5` | technique | Retirer un serveur mort après | Un serveur qui ne répond plus ce nombre de fois de suite est retiré (0 : jamais). Tes serveurs statiques et ceux que tu as ajoutés restent. |
| `blockedServers` | `List<String>` | `emptyList()` | personnel | Serveurs bloqués | Serveurs que tu ne veux jamais contacter (nom ou adresse, * pour n'importe quoi). |
| `showServerMessages` | `Boolean` | `true` | technique | Afficher les messages des serveurs | Message de bienvenue et avertissements des serveurs, dans l'onglet Serveurs. |
| `wifiFavorites` | `Set<String>` | `emptySet()` | personnel | Serveurs préférés en Wi-Fi | Serveurs essayés en premier en Wi-Fi (choisis dans la liste des serveurs). |
| `mobileFavorites` | `Set<String>` | `emptySet()` | personnel | Serveurs préférés en données mobiles | Serveurs essayés en premier en données mobiles. |
| `showRiskyServers` | `Boolean` | `true` | personnel | Montrer les serveurs moins sûrs | Les serveurs moins sûrs (faux serveurs connus, adresses saisies ou bloquées par le filtre IP) restent visibles dans l'onglet Serveurs ; l'appli ne s'y connecte jamais seule. |
| `protectSharesOnRisky` | `Boolean` | `true` | personnel | Ne pas publier mes partages sur les serveurs moins sûrs | Même connecté à un serveur moins sûr que tu n'as pas choisi, la liste de tes fichiers partagés ne lui est jamais envoyée. |
| `statusOfRiskyServers` | `Boolean` | `false` | personnel | Demander le statut des serveurs moins sûrs | Demande aussi aux serveurs moins sûrs leur nombre d'utilisateurs et de fichiers ; chaque demande leur donne ton adresse IP. |
| `serversTable` | `Boolean` | `true` | personnel | Serveurs en tableau | L'onglet Serveurs montre un tableau triable (utilisateurs, fichiers, ping…) ; coupé, la liste de fiches. |
| **Sharing and upload** | | | | | |
| `shareFolders` | `List<String>` | `emptyList()` | personnel | Dossiers partagés | Dossiers partagés en plus de tes téléchargements terminés (choisis avec le sélecteur d'Android ; l'appli n'y écrit rien). |
| `shareSubfolders` | `Boolean` | `true` | personnel | Sous-dossiers | Partager aussi le contenu des sous-dossiers des dossiers partagés. |
| `shareHeld` | `List<String>` | `emptyList()` | personnel | Documents personnels gardés privés | Dossiers partagés dont les documents personnels (papiers, mots de passe, photos…) ne sont pas partagés. Se choisit en ajoutant un dossier. |
| `shareWhole` | `List<String>` | `emptyList()` | personnel | Dossiers partagés en entier | Dossiers dont tu as choisi de partager aussi les documents personnels. |
| `shareExclude` | `List<String>` | `emptyList()` | personnel | Fichiers exclus | Modèles de noms jamais partagés (* et ?), en plus des fichiers temporaires toujours exclus. |
| `shareIncomplete` | `Boolean` | `true` | personnel | Partager les fichiers en cours | Les parties déjà vérifiées d'un téléchargement sont envoyées aux autres, comme eMule : cela aide les fichiers rares à circuler. |
| `hashOnlyCharging` | `Boolean` | `false` | personnel | Hacher seulement sur chargeur | Le calcul des empreintes lit chaque nouveau fichier partagé en entier ; activé, il attend que le téléphone soit branché. |
| `recheckSharedDays` | `Int` | `30` | personnel | Revérifier les fichiers partagés | Jours entre deux vérifications du contenu d'un fichier partagé, un fichier à la fois et seulement sur chargeur. Un fichier abîmé est retiré du partage. 0 = jamais. |
| `uploadEnabled` | `Boolean` | `true` | technique | Envoi activé | Les autres peuvent télécharger chez toi. Envoyer te donne des crédits eMule : tu passes devant dans leurs files, donc tu télécharges plus vite. |
| `uploadOnMobile` | `Boolean` | `true` | personnel | Envoi en données mobiles | Envoyer aussi en 4G/5G : plus de crédits, mais du forfait consommé. |
| `uploadLimitWifi` | `Int` | `AUTO_LIMIT` | technique | Limite d'envoi en Wi-Fi | Débit d'envoi maximal en Wi-Fi. Automatique : 80 % de la capacité mesurée de ta ligne, pour que ta connexion reste fluide. |
| `lineDownKb` | `Int` | `0` | personnel | Capacité de la ligne en réception | Débit de ta ligne, si tu le connais. 0 : celui mesuré par le test de débit. |
| `lineUpKb` | `Int` | `0` | personnel | Capacité de la ligne en envoi | Débit d'envoi de ta ligne. 0 : celui mesuré. |
| `uploadLimitMobile` | `Int` | `0` | personnel | Limite d'envoi en données mobiles | Débit d'envoi maximal en 4G/5G, pour ménager ton forfait. |
| `downloadLimitWifi` | `Int` | `0` | personnel | Limite de réception en Wi-Fi | Débit de réception maximal en Wi-Fi. |
| `downloadLimitMobile` | `Int` | `0` | personnel | Limite de réception en données mobiles | Débit de réception maximal en 4G/5G, pour ménager ton forfait. |
| `crossLimits` | `Boolean` | `false` | technique | Limites croisées (1:3, 1:4) | Règle d'eMule : avec un petit débit d'envoi, la réception est limitée à 3 ou 4 fois l'envoi. Coupé : ta réception n'est jamais freinée. |
| `schedule` | `List<String>` | `emptyList()` | personnel | Planificateur | Tes règles horaires (débits, pause) : jour, heure et ce qui change. |
| `speedSense` | `Int` | `1` | technique | Envoi adaptatif | Baisse l'envoi quand la ligne sature (latence), pour que le reste de la maison garde une connexion fluide. |
| `pingTolerance` | `Int` | `80` | technique | Tolérance de latence | Latence en plus de celle au calme que l'envoi adaptatif accepte. |
| `flags` | `Boolean` | `true` | technique | Drapeaux | Le drapeau du pays devant chaque client et serveur, d'après une base locale (rien n'est envoyé). |
| `pingHost` | `String` | `"1.1.1.1"` | technique | Hôte mesuré par l'envoi adaptatif | Adresse dont la latence est suivie, au-delà de ta box. |
| `uploadSlots` | `Int` | `0` | technique | Slots d'envoi | Clients servis en même temps. Automatique : la règle d'eMule, un slot de plus tant que chacun reçoit bien. |
| `maxQueue` | `Int` | `5_000` | technique | Taille de la file d'attente | Clients qui peuvent attendre leur tour chez toi. |
| `uploadCompression` | `Boolean` | `true` | technique | Compression | Envoie compressé quand le fichier s'y prête (textes, documents), jamais les vidéos ni les archives. |
| `compressionLevel` | `Int` | `6` | technique | Niveau de compression | 1 : rapide, moins de batterie ; 9 : le plus compact. 6 est un bon compromis. |
| `credits` | `Boolean` | `true` | technique | Crédits | Ceux qui t'ont envoyé des données passent devant dans ta file : le système d'équité d'eMule. |
| **Mods** | | | | | |
| `powerShare` | `Set<String>` | `emptySet()` | personnel | Fichiers en PowerShare | Fichiers que tu as choisis pour être servis avant la file (dans Partagés). |
| **Upload mods** | | | | | |
| `releaseFiles` | `Set<String>` | `emptySet()` | personnel | Fichiers en Release Bonus | Fichiers que tu viens de publier : leurs demandeurs comptent double temps d'attente. |
| `powerShareMaxCopies` | `Int` | `0` | technique | Arrêter le PowerShare après | Le PowerShare d'un fichier s'arrête après ce nombre de copies complètes envoyées (0 : jamais). |
| `spreadCredits` | `Boolean` | `true` | technique | Slot pour les nouveaux venus | Toutes les 20 minutes, un slot va à quelqu'un qui n'a encore rien échangé avec toi : les crédits ne bloquent pas les débutants. |
| `payBackFirst` | `Boolean` | `false` | technique | Rembourser d'abord (PayBackFirst) | Ceux qui t'ont envoyé plus que tu ne leur as rendu passent avant les autres. |
| `fairPlay` | `Boolean` | `true` | technique | Fair Play | Un même fichier ne prend pas plus de la moitié des slots : les autres fichiers avancent aussi. |
| `recycleSlowSlots` | `Boolean` | `true` | technique | Recycler les slots lents | Un client qui reçoit moins de 1 Ko/s pendant une minute rend son slot à un plus rapide, en gardant sa place dans la file. |
| `enforceRatio` | `Int` | `0` | technique | Imposer un ratio (Enforce Ratio) | Ta réception est tenue à ce multiple de ton envoi (0 : jamais). Freine ton téléchargement, d'où l'arrêt par défaut. |
| `powerShareSlots` | `Int` | `1` | technique | Slots PowerShare | Slots que les fichiers en PowerShare peuvent prendre. |
| `sotn` | `Boolean` | `false` | technique | Share Only The Need (SOTN) | Montre à chacun seulement les parties que les autres ont le moins : le fichier se diffuse plus vite. Utile surtout pour publier. |
| `hideOvershares` | `Int` | `0` | technique | Cacher les parties trop envoyées | Une partie déjà envoyée ce nombre de fois n'est plus proposée (0 : coupé). Utile surtout pour publier. |
| `pushSmallFiles` | `Boolean` | `false` | technique | Pousser les petits fichiers | Les clients qui veulent un fichier de moins de 9,28 Mo passent devant. |
| `pushRareFiles` | `Boolean` | `false` | technique | Pousser les fichiers rares | Les clients d'un fichier que peu d'autres attendent passent devant. |
| `maxOffered` | `Int` | `2_000` | technique | Fichiers publiés par serveur | Nombre de tes fichiers annoncés à chaque serveur ; les serveurs refusent les listes trop longues. |
| **Identity and security** | | | | | |
| `ipFilter` | `Boolean` | `true` | technique | Filtre IP | Bloque les adresses des listes anti-espions (clients et sources). |
| `ipFilterLevel` | `Int` | `127` | technique | Niveau du filtre | Les plages de niveau inférieur sont bloquées (eMule : 127). |
| `ipFilterUrl` | `String` | `fr.lillite.partage.ed2k.IpFilter.DEFAULT_URL` | personnel | Adresse de la liste | D'où la liste du filtre IP est téléchargée. |
| `ipFilterAutoUpdate` | `Boolean` | `true` | technique | Mise à jour chaque semaine | Télécharge la liste du filtre IP tous les 7 jours. |
| `ipFilterLastUpdate` | `Long` | `0` | interne | Dernière mise à jour du filtre | Date du dernier téléchargement de la liste. |
| `filterServers` | `Boolean` | `true` | technique | Filtrer aussi les serveurs | Les serveurs dont l'adresse est dans la liste ne sont jamais contactés. |
| `secureIdent` | `Boolean` | `true` | technique | Identification sécurisée | Prouve par signature qui est qui : personne ne peut voler les crédits que les autres t'ont donnés. |
| `obfuscation` | `Int` | `2` | technique | Obfuscation du protocole | Chiffre les échanges pour que le fournisseur d'accès ne les reconnaisse pas. « Demandée » : chiffré avec ceux qui savent, en clair avec les autres, aucune source perdue. |
| `aich` | `Boolean` | `true` | technique | AICH (réparation des parties corrompues) | Seuls les petits blocs abîmés sont retéléchargés au lieu de la partie entière. |
| `corruptBanHours` | `Int` | `3` | technique | Bannir l'envoyeur de données corrompues | Heures pendant lesquelles un client qui a envoyé des données fausses est ignoré (0 : jamais). |
| `antiLeech` | `Boolean` | `true` | technique | Détecter les leechers | Refuse l'envoi aux mods de profiteurs connus et aux faux clients. Tu peux toujours télécharger chez eux. |
| `antiLeechHours` | `Int` | `2` | technique | Durée du refus d'envoi | Heures pendant lesquelles un profiteur détecté n'est pas servi. |
| `antiLeechNames` | `List<String>` | `emptyList()` | personnel | Noms et mods à bannir en plus | Tes noms ou mods à refuser, en plus de la liste intégrée. |
| `antiLeechCreditThieves` | `Boolean` | `true` | technique | Vol de crédits | Plus d'envoi au client dont la clé d'identité contredit celle qu'on connaît. |
| `antiLeechAggressive` | `Boolean` | `true` | technique | Clients agressifs | Plus d'envoi à qui redemande un slot plus de 5 fois en 10 minutes. |
| `antiLeechNickThief` | `Boolean` | `true` | technique | Voleurs de pseudo | Plus d'envoi à qui prend ton pseudo. |
| `antiLeechFakeMods` | `Boolean` | `true` | technique | Faux mods | Plus d'envoi aux clients au nom truqué ou qui changent de mod à chaque connexion. |
| `antiLeechSxAbuse` | `Boolean` | `true` | technique | Abus de l'échange de sources | Plus d'envoi à qui demande des sources bien plus souvent qu'eMule. |
| `antiLeechSdc` | `Boolean` | `false` | technique | Listes strictes SDC | Listes anti-profiteurs des mods chinois, plus strictes : elles visent aussi des mods normaux ailleurs, d'où l'arrêt par défaut. |
| `antiLeechListUrl` | `String` | `""` | personnel | Liste anti-leecher en ligne | Adresse d'une liste de noms à refuser, mise à jour chaque semaine (vide : aucune). |
| `antiLeechOnline` | `List<String>` | `emptyList()` | interne | Liste anti-leecher téléchargée | Contenu de la liste en ligne au dernier téléchargement. |
| `antiLeechListUpdated` | `Long` | `0` | interne | Dernière mise à jour de la liste anti-leecher | Date du dernier téléchargement. |
| `ipWhitelist` | `List<String>` | `emptyList()` | personnel | Liste blanche | Adresses jamais filtrées. |
| `ipStaticBlock` | `List<String>` | `emptyList()` | personnel | Filtre IP fixe | Adresses toujours bloquées, en plus de la liste. |
| `vpnGuardCountries` | `Set<String>` | `emptySet()` | personnel | VPN Guard | eMule s'arrête tant que ton adresse publique est dans un de ces pays (ex. le tien : le VPN est tombé). |
| `randomPort` | `Boolean` | `false` | personnel | Port au hasard à chaque démarrage | Un nouveau port à chaque lancement. Déconseillé si tu as redirigé un port sur ta box ou ton VPN. |
| `lanCast` | `Boolean` | `false` | personnel | LanCast (même Wi-Fi) | Les autres téléphones avec Partage P2P sur ton Wi-Fi deviennent des sources. Coupé par défaut : cela annonce l'appli sur ton réseau local. |
| `directoryShareIndex` | `Boolean` | `false` | personnel | Partager mon index avec l'annuaire | Les autres membres de l'annuaire peuvent chercher dans ton index local. Coupé par défaut. |
| `directoryShareEd2kIndex` | `Boolean` | `false` | personnel | Partager mon index eMule public avec l'annuaire | Les membres qui le demandent reçoivent les fichiers vus par la moisson, jamais ceux de tes recherches. Coupé par défaut. |
| `proxy` | `String` | `""` | personnel | Proxy SOCKS5 | Les connexions eMule sortantes passent par ce proxy (hôte:port ; vide : aucun). |
| `proxyUser` | `String` | `""` | personnel | Identifiant du proxy | Si le proxy en demande un. |
| `proxyPassword` | `String` | `""` | personnel | Mot de passe du proxy | Gardé sur le téléphone seulement. |
| **Community** | | | | | |
| `showShared` | `Int` | `1` | personnel | Qui peut voir mes fichiers partagés | Qui peut afficher la liste de tes fichiers partagés. |
| `messages` | `Boolean` | `true` | personnel | Messages | Les autres clients peuvent t'écrire. |
| `messagesFriendsOnly` | `Boolean` | `true` | personnel | Amis seulement | Seuls tes amis peuvent t'écrire. |
| `chatCaptcha` | `Boolean` | `true` | personnel | Captcha | Un inconnu recopie quelques lettres avant que son premier message t'arrive. |
| **IRC (eMule's chat window), off by default** | | | | | |
| `ircEnabled` | `Boolean` | `false` | personnel | Chat IRC | Un onglet IRC dans eMule. Coupé par défaut. |
| `ircServer` | `String` | `fr.lillite.partage.ed2k.IrcConfig.DEFAULT_SERVER` | personnel | Serveur IRC | Serveur du chat IRC. |
| `ircPort` | `Int` | `6667` | personnel | Port IRC | Port du serveur IRC (souvent 6697 en TLS, 6667 sans). |
| `ircTls` | `Boolean` | `false` | personnel | Connexion chiffrée (TLS) | Chiffre la connexion au serveur IRC. |
| `ircNick` | `String` | `""` | personnel | Pseudo IRC | Vide : ton pseudo eMule. |
| `ircChannels` | `List<String>` | `listOf("#emule")` | personnel | Salons rejoints à la connexion | Salons ouverts à chaque connexion. |
| `ircShowJoins` | `Boolean` | `false` | personnel | Arrivées et départs | Affiche qui entre et sort des salons. |
| **Partage P2P directory (voluntary; each field is the user's choice)** | | | | | |
| `directoryEnabled` | `Boolean` | `false` | personnel | Annuaire Partage P2P | Ta fiche dans l'annuaire des utilisateurs de l'appli (inscription volontaire). |
| `directoryPseudo` | `String` | `""` | personnel | Pseudo dans l'annuaire | Le nom de ta fiche. |
| `directoryShowFiles` | `Boolean` | `true` | personnel | Nombre de fichiers sur ma fiche | Ta fiche montre combien de fichiers tu partages. |
| `directoryShowCountry` | `Boolean` | `false` | personnel | Pays sur ma fiche | Ta fiche montre ton pays. |
| `directoryOpenList` | `Boolean` | `false` | personnel | Liste de fichiers ouverte | Les membres voient ta liste de fichiers sans te la demander. |
| `spamFilter` | `Boolean` | `true` | personnel | Filtre anti-spam | Un inconnu à qui tu n'as pas répondu ne peut pas envoyer de lien, de mot de spam, ni plus de 3 messages par minute. |
| `spamWords` | `List<String>` | `emptyList()` | personnel | Mots de spam en plus | Tes mots à filtrer, en plus de la liste intégrée. |
| **Instant messaging** | | | | | |
| `readReceipts` | `Boolean` | `true` | personnel | Accusés de lecture | Tes correspondants Partage P2P voient « lu » quand tu ouvres leur message. |
| `spamLearning` | `Boolean` | `true` | personnel | Filtre qui apprend | Chaque « C'est un spam » et « Pas un spam » lui apprend tes goûts. Rien ne quitte le téléphone. |
| `spamTraps` | `Boolean` | `true` | personnel | Pièges des spammeurs | Lettres déguisées, caractères invisibles, liens raccourcis, même texte envoyé par plusieurs inconnus. |
| `spamDays` | `Int` | `30` | personnel | Garder le dossier Spam | Jours pendant lesquels un message retenu est gardé. |
| `sharedSpamList` | `Boolean` | `false` | personnel | Liste de spammeurs partagée | Tes signalements sont publiés dans l'annuaire, et ceux des autres membres te protègent. Coupé par défaut. |
| `spamDigest` | `Boolean` | `false` | personnel | Résumé du dossier Spam | Une notification par jour au plus s'il a reçu de nouveaux messages. |
| `away` | `Boolean` | `false` | personnel | Message d'absence | Une réponse automatique, une fois par correspondant et par jour. |
| `awayText` | `String` | `"Je ne suis pas disponible pour le moment, je te réponds dès que possible."` | personnel | Texte d'absence | Le texte envoyé quand le message d'absence est actif. |
| `autoAttachments` | `Boolean` | `true` | personnel | Pièces jointes automatiques | Les fichiers envoyés par un ami ou une personne de confiance se téléchargent seuls. |
| `probeFriends` | `Boolean` | `true` | personnel | Savoir quels amis sont en ligne | Contacte tes amis toutes les 10 minutes pour afficher qui est connecté. |
| `quickReplies` | `List<String>` | `listOf("D'accord", "Merci !", "Je regarde ça", "Plus tard")` | personnel | Réponses rapides | Réponses proposées au-dessus du champ de message. |
| `directoryBio` | `String` | `""` | personnel | Présentation dans l'annuaire | Quelques mots sur toi, sur ta fiche. |
| `directoryInterests` | `List<String>` | `emptyList()` | personnel | Centres d'intérêt | Sur ta fiche de l'annuaire. |
| `directoryRooms` | `List<String>` | `emptyList()` | personnel | Salons de discussion | Salons de l'annuaire que tu as rejoints. |
| `directoryHidden` | `List<String>` | `emptyList()` | personnel | Membres cachés | Membres de l'annuaire que tu as masqués. |
| `spamReports` | `List<String>` | `emptyList()` | personnel | Spammeurs signalés | Ceux que tu as signalés. |
| `addPresets` | `List<AddPreset>` | `emptyList()` | personnel | Préréglages d'ajout | Tes préréglages pour les liens ed2k : catégorie, priorité, pause. |
| **Notifications** | | | | | |
| `notifyFinished` | `Boolean` | `true` | personnel | Téléchargement terminé | Une notification à chaque fichier eMule fini. |
| `notifyHighIdLost` | `Boolean` | `true` | personnel | ID haute perdue | Prévient quand tu passes en ID basse (port fermé ou VPN changé). |
| `notifyServerLost` | `Boolean` | `false` | personnel | Serveur perdu | Prévient quand la connexion au serveur tombe. |
| `notifyDiskLow` | `Boolean` | `true` | personnel | Espace presque plein | Prévient quand il reste peu de place pour les téléchargements. |
| `vpnOnly` | `Boolean` | `false` | personnel | Lier eMule au VPN | Toutes les connexions eMule passent par le VPN ; s'il tombe, eMule s'arrête aussitôt (aucune fuite). |
| `vpnInterface` | `String` | `""` | personnel | Interface du VPN | Nom de l'interface du VPN ; vide : le VPN actif, quel que soit son nom. |
| `vpnForward` | `Int` | `0` | personnel | Redirection de port du VPN | Comment ton VPN ouvre un port vers toi. |
| `vpnGateway` | `String` | `"10.2.0.1"` | personnel | Passerelle NAT-PMP du VPN | Adresse de la passerelle dans le VPN. |
| `vpnFixedTcp` | `Int` | `0` | personnel | Port redirigé (TCP) | Le port que ton VPN redirige vers ce téléphone. |
| `vpnFixedUdp` | `Int` | `0` | personnel | Port redirigé (UDP) | 0 : le même que TCP. |
| `vpnForwardFor` | `Int` | `0` | personnel | Réseau qui reçoit le port du VPN | Le VPN ne donne souvent qu'un port : eMule, BitTorrent ou le routeur I2P écoute dessus, les autres gardent leurs ports. |
| **Between Partage P2P apps** | | | | | |
| `linkIpv6` | `Boolean` | `true` | personnel | Par IPv6 | Se connecter en IPv6 aux autres utilisateurs de l'appli quand les deux en ont une : pas de CGNAT en IPv6. |
| `linkNatTraversal` | `Boolean` | `true` | personnel | Traversée de NAT (UDP) | Deux utilisateurs de l'appli en ID basse se joignent quand même, en perçant leur NAT ensemble. |
| `linkNatPort` | `Int` | `0` | personnel | Port UDP de la traversée | 0 : port TCP + 3. |
| `stunServers` | `List<String>` | `emptyList()` | personnel | Serveurs STUN | Serveurs qui disent à l'appli son adresse publique ; vide : ceux intégrés. |
| **Kad** | | | | | |
| `kadPublish` | `Boolean` | `true` | personnel | Publier mes fichiers dans Kad | Tes fichiers sont trouvables par Kad : mots-clés, sources, notes. |
| `kadServeBuddy` | `Boolean` | `true` | personnel | Servir de buddy aux ID basses | Quand ton port est ouvert, un client derrière un pare-feu peut passer par toi pour être rappelé. |
| `kadMaxResults` | `Int` | `0` | technique | Réponses max. par recherche Kad | 0 : toutes les réponses sont gardées (eMule s'arrête à 300). |
| `kadParallel` | `Int` | `5` | technique | Recherches Kad simultanées | Recherches Kad menées en même temps. |
| `kadPerSubnet` | `Int` | `2` | technique | Contacts max. par sous-réseau /24 | Protège la table Kad contre l'empoisonnement (eMule : 2). |
| `kadNodesUrls` | `List<String>` | `fr.lillite.partage.ed2k.Ed2kEngine.DEFAULT_NODES_URLS` | personnel | Amorçage : nodes.dat | Adresses d'où l'appli prend des contacts Kad pour démarrer. La liste livrée avec l'appli sert en attendant. |
| `kadHarvest` | `Boolean` | `false` | personnel | Moisson Kad du Flux | Une recherche Kad de mot fréquent toutes les 20 s au plus, pour remplir le Flux en direct (jamais plus de 3 par minute vers un même nœud, la limite d'eMule). |
| `serverHarvest` | `Boolean` | `true` | personnel | Moisson des serveurs du Flux | Une recherche de mot fréquent par minute au plus sur le serveur connecté, et une recherche UDP aux serveurs toutes les 3 min ; arrêtée jusqu'au prochain lancement au premier refus d'un serveur. |
| `harvestMobile` | `Boolean` | `true` | personnel | Moisson aussi en données mobiles | Coupé : la moisson Kad et serveurs attend le Wi-Fi. |
| `harvestVariedWords` | `Boolean` | `false` | personnel | Mots de moisson variés | Les mots cherchés viennent aussi de l'index DHT, du Flux et des œuvres cherchées ; ceux qui apportent des fichiers nouveaux reviennent plus tôt. |
| `harvestServerRound` | `Boolean` | `false` | personnel | Un mot par serveur | La recherche UDP de moisson demande un mot différent à chaque serveur. Chaque serveur reçoit toujours une recherche toutes les 3 min au plus. |
| `harvestServerMore` | `Boolean` | `false` | personnel | Pages suivantes du serveur | La recherche de moisson sur le serveur connecté demande la page suivante de ses réponses, quatre au plus, au lieu d'un nouveau mot. Même rythme : une recherche par minute au plus. |
| `harvestLanguageTour` | `Boolean` | `true` | personnel | Toutes les langues dans la moisson | Un mot de moisson sur trois vient de la table des langues (35 langues, chacune à son tour). Même rythme de recherche. |
| `harvestLanguageBrake` | `Boolean` | `true` | personnel | Freiner la langue dominante | Les mots fréquents d'une langue qui dépasse 40 % de tes réponses comptent moins, pour que la moisson ne cherche pas surtout dans ta langue. |
| `harvestServers` | `List<String>` | `emptyList()` | personnel | Serveurs moissonnés | Tous par défaut. Sinon, seuls les serveurs cochés reçoivent les recherches de moisson ; tes recherches ne changent pas. |
| `offeredNodesUrls` | `List<String>` | `emptyList()` | interne | Adresses nodes.dat déjà proposées | Adresses par défaut déjà ajoutées à cette installation. |
| `localIndex` | `Boolean` | `true` | technique | Index Kad local | Garde sur le téléphone les réponses des recherches eMule et les fichiers de la moisson du Flux (serveurs, Kad) : une recherche les retrouve ensuite, même hors ligne. Jusqu'à 10 % de la place libre. |
| **Downloads and sources** | | | | | |
| `maxActiveDownloads` | `Int` | `0` | technique | Téléchargements simultanés | 0 : tous en même temps, comme eMule. |
| `addPaused` | `Boolean` | `false` | personnel | Ajouter en pause | Les nouveaux téléchargements attendent que tu les lances. |
| `startNextInCategory` | `Boolean` | `true` | technique | Suivant de la même catégorie | Quand un téléchargement finit, le prochain en file de sa catégorie démarre d'abord. |
| `autoPriority` | `Boolean` | `true` | technique | Priorité automatique | Haute quand le fichier a peu de sources, basse quand il en a beaucoup. |
| `firstLastFirst` | `Boolean` | `true` | technique | Première et dernière parties d'abord | L'aperçu des vidéos et des archives marche plus tôt. |
| `ics` | `Boolean` | `true` | technique | Sélection intelligente des parties (ICS) | Finit les parties une à une, les plus rares d'abord : le fichier se complète plus sûrement. |
| `a4afMode` | `Int` | `0` | technique | Sources partagées entre fichiers (A4AF) | Une source qui a plusieurs de tes fichiers sert celui qui en a le plus besoin. |
| `maxSourcesPerFile` | `Int` | `0` | technique | Sources max. par fichier | 0 : illimité. Une source refusée peut être la seule à avoir un fichier rare. |
| `maxSourcesTotal` | `Int` | `0` | technique | Sources max. en tout | 0 : illimité. |
| `autoHardLimit` | `Boolean` | `true` | technique | Limite automatique | Avec un total limité seulement : partage la limite entre les téléchargements. |
| `sourceExchange` | `Boolean` | `true` | technique | Échange de sources | Demande aux autres clients les sources qu'ils connaissent, et répond aux leurs : beaucoup plus de sources. |
| `lanSources` | `Boolean` | `false` | technique | Sources du réseau local | Accepte les adresses privées reçues par échange ; utile seulement avec d'autres clients chez toi. |
| `dropNoNeededMinutes` | `Int` | `0` | technique | Abandon des sources inutiles | Minutes sans partie utile avant de lâcher une source (0 : jamais, une source rare peut en avoir plus tard). |
| `dropFullQueue` | `Boolean` | `false` | technique | Abandonner si leur file est pleine | Déconseillé : une source rare peut rouvrir sa file plus tard. |
| `dropRankAbove` | `Int` | `0` | technique | Abandonner au-delà du rang | 0 : jamais. |
| `saveSources` | `Boolean` | `true` | technique | Garder les sources entre deux lancements | Les fichiers rares repartent sans attendre. |
| `savedSourcesPerFile` | `Int` | `5_000` | technique | Sources gardées par fichier | Sources les plus récentes gardées entre deux lancements. |
| `finishedFolder` | `String` | `""` | personnel | Copier aussi les fichiers terminés dans… | Dossier choisi avec le sélecteur ; vide : Téléchargements/eMule de l'appli. |
| **Rates** | | | | | |
| `uploadLimitRoaming` | `Int` | `5` | personnel | Limite d'envoi en itinérance | Débit d'envoi à l'étranger, pour éviter les frais. |
| `downloadLimitRoaming` | `Int` | `100` | personnel | Limite de réception en itinérance | Débit de réception à l'étranger. |
| `altRates` | `Boolean` | `false` | personnel | Débits alternatifs | Une part des débits normaux, à basculer d'un appui sur la notification. |
| `altPercent` | `Int` | `50` | personnel | Part des débits alternatifs | Pourcentage des limites quand les débits alternatifs sont actifs. |
| **Mobile data and battery** | | | | | |
| `mobileQuotaMb` | `Int` | `0` | personnel | Quota de données mobiles | eMule se met en pause au-delà de ce volume par mois (0 : aucun quota). |
| `heatPause` | `Boolean` | `true` | technique | Pause si le téléphone chauffe | eMule s'arrête quand Android dit que le téléphone chauffe trop, et repart une fois refroidi. |
| **Files and storage** | | | | | |
| `reserveSpace` | `Boolean` | `false` | technique | Réserver l'espace à l'ajout | Toute la taille est prise sur le disque dès l'ajout : pas de disque plein en cours de route, mais la place est prise tout de suite. |
| `minFreeMb` | `Int` | `2_048` | technique | Espace libre minimal | Les téléchargements se mettent en pause en dessous, et repartent seuls. |
| `partMetMinutes` | `Int` | `5` | technique | Sauvegarde des .part.met | L'état des téléchargements est enregistré à cet intervalle, avec une copie de secours. |
| **Advanced** | | | | | |
| `diskBufferMb` | `Int` | `32` | technique | Tampon d'écriture disque | Moins d'écritures, plus de mémoire. |
| `udpPacketSize` | `Int` | `1_300` | technique | Taille max. des paquets UDP | Baisse-la seulement si ta connexion a un petit MTU. |
| `serverSourcesMinutes` | `Int` | `20` | technique | Demande de sources aux serveurs | Intervalle par fichier (jamais moins de 14 : règle d'eMule, sinon les serveurs bannissent). |
| `clientSourcesMinutes` | `Int` | `40` | technique | Échange de sources avec un client | Intervalle par client (jamais moins de 40 : règle d'eMule). |
| `nickname` | `String` | `"Partage P2P"` | personnel | Pseudo affiché | Le nom que voient les autres clients. |
| `modShown` | `String` | `fr.lillite.partage.ed2k.ModName.DEFAULT` | personnel | Mod affiché aux autres clients | Nom du mod annoncé aux autres clients. |
| **Profile and display** | | | | | |
| `profile` | `String` | `"MAX_SPEED"` | technique | Profil | Le profil appliqué. Automatique : choisi pour ce téléphone et ce réseau. |
| `profileAuto` | `Boolean` | `true` | technique | Profil automatique | Le profil suit le téléphone et le réseau tant que tu ne choisis rien toi-même. |
| `profileAutoChecked` | `Boolean` | `false` | interne | Profil automatique vérifié | Une ancienne installation a été examinée une fois. |
| `expert` | `Boolean` | `false` | personnel | Mode expert | Montre tous les réglages ; sinon seulement l'essentiel. |
| `limitsRev` | `Int` | `0` | interne | Révision des limites | Migrations des valeurs par défaut déjà appliquées. |

## BitTorrent (moteur libtorrent) (`BtSettings`)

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
| `connectBurstPerSecond` | `Int` | `200` | Nouvelles connexions par seconde au démarrage | Vitesse utilisée quand un téléchargement démarre ou manque de pairs, puis retour à la vitesse ordinaire. Tant que cette valeur n'est pas changée, elle suit une vitesse ordinaire baissée. Mesuré avec 400 sources et 1 000 pairs muets, en 30 s : 780 Mio reçus à 100/s, 988 Mio à 500/s. |
| `unansweredPerTorrent` | `Int` | `200` | Pairs appelés en plus des connexions, par torrent | Pairs appelés qui n'ont pas encore répondu et ne prennent pas la place des vrais pairs. 0 = ils comptent dans le maximum par torrent. Tant que cette valeur n'est pas changée, elle baisse avec les autres limites de connexions. |
| `protectBox` | `Boolean` | `true` | Protéger la box | Appelle moins de pairs dès que la box ne suit plus, pour que tous les appareils de la maison gardent Internet. La limite de chaque box est retenue. Demande la DHT pour s'en rendre compte. |
| `peerConnectTimeout` | `Int` | `CONNECT_SECONDS` | Délai de connexion | Temps laissé à un pair pour répondre avant de l'abandonner. Plus court est plus rapide : un pair muet occupe une place pendant tout ce temps. 6 s conseillées ; au-delà de 20 s, le téléchargement ralentit nettement. |
| `torrentConnectBoost` | `Int` | `200` | Pairs contactés au démarrage | Nombre de pairs contactés d'un coup quand un torrent démarre, pour trouver vite ceux qui répondent. Mesuré avec 200 pairs hors ligne et 1 vrai : premières données en 1 s à 200, contre 3,4 s en moyenne à 30. Le mieux : autant que le maximum de connexions par torrent, sans dépasser 255, la limite du moteur. |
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
| `maxFailcount` | `Int` | `3` | Échecs avant d'oublier un pair | Nombre de connexions ratées avant qu'un pair soit retiré de la liste. Plus haut : on garde plus longtemps les pairs difficiles à joindre. |
| `minReconnectSeconds` | `Int` | `30` | Attente avant de réessayer un pair | Temps avant de recontacter un pair qui n'a pas répondu. |
| `handshakeTimeout` | `Int` | `10` | Délai de la poignée de main | Temps laissé à un pair connecté pour se présenter (protocole BitTorrent). |
| `inactivityTimeout` | `Int` | `600` | Délai sans intérêt mutuel | Temps sans rien à échanger avant de libérer la place d'un pair. |
| `closeRedundantConnections` | `Boolean` | `true` | Fermer les connexions inutiles | Deux sources complètes n'ont rien à s'échanger : la place est rendue à un pair utile. |
| `smoothConnects` | `Boolean` | `true` | Connexions étalées | Les nouvelles connexions sont réparties dans le temps plutôt qu'en rafale, ce qui ménage la box. |
| `utpConnectTimeoutMs` | `Int` | `UTP_CONNECT_MS` | µTP : délai de réponse du premier paquet | Temps laissé à un pair µTP pour répondre à la première demande, avant d'essayer en TCP. Plus court est plus rapide. À la valeur d'origine, l'appli le raccourcit d'elle-même sur une connexion rapide (600 ms au moins). |
| `utpSynResends` | `Int` | `2` | µTP : renvois du premier paquet | Nombre de nouveaux envois de la première demande µTP avant d'abandonner. |
| `pausedPeerlistSize` | `Int` | `0` | Pairs gardés pour un torrent en pause | Taille de la liste de pairs d'un torrent en pause, prête à la reprise. 0 = un quart de la liste d'un torrent actif. |
| `maxRetryPortBind` | `Int` | `10` | Ports essayés si le port est pris | Si une autre appli écoute déjà sur le port choisi, autant de ports suivants sont essayés. |
| `listenSystemPortFallback` | `Boolean` | `true` | Port du système en dernier recours | Si tous ces ports sont pris, le système en donne un libre plutôt que de ne pas écouter du tout. |
| **Découverte de pairs** | | | | |
| `dht` | `Boolean` | `true` | DHT | Trouve des pairs sans tracker. Augmente un peu l'usage de la batterie. |
| `dhtIndexer` | `Boolean` | `false` | Index DHT local | Explore la DHT en continu et retient le nom et le contenu des torrents rencontrés, pour les retrouver dans la recherche sans aucun site. Utilise du réseau et un peu de batterie. |
| `dhtIndexerOnMobile` | `Boolean` | `false` | Index DHT aussi en données mobiles | Activé par défaut : l'index DHT continue en 4G/5G, donc plus de torrents trouvés. Il consomme du forfait (souvent plusieurs centaines de Mo par jour) et de la batterie ; désactivé, il ne se remplit que sur Wi-Fi. |
| `dhtPassiveHarvest` | `Boolean` | `true` | Index DHT : retenir les torrents demandés par les autres | Les torrents que d'autres utilisateurs cherchent ou annoncent en passant par ton téléphone entrent aussi dans l'index. Aucune requête en plus. |
| `dhtCrawlBoost` | `Boolean` | `true` | Index DHT plus rapide sur secteur | En Wi-Fi et branché au chargeur, l'index va le plus vite possible : jusqu'à 50 nœuds par seconde au lieu de 4, et jusqu'à 64 torrents lus à la fois au lieu de 2. Il ralentit si le téléphone chauffe. |
| `dhtScrape` | `Boolean` | `true` | Index DHT : nombre de sources | Demande à la DHT combien de sources ont les torrents de l'index (BEP 33) et les affiche dans les résultats. Au plus une demande toutes les 2 s pour les résultats affichés, toutes les 10 s pour les nouveaux torrents. |
| `dhtFullPowerForeground` | `Boolean` | `true` | Index DHT à pleine puissance quand l'appli est ouverte | Tant que l'appli est à l'écran, l'index va le plus vite possible (jusqu'à 50 nœuds par seconde, 64 torrents lus à la fois), même sans chargeur. Il ralentit si le téléphone chauffe. En arrière-plan, rythme normal. |
| `dhtFullPowerMobile` | `Boolean` | `true` | Pleine puissance aussi en données mobiles | La pleine puissance appli ouverte vaut aussi en 4G/5G. Elle peut consommer beaucoup de forfait : désactive-la si ton forfait est petit. |
| `dhtFastMetadata` | `Boolean` | `true` | Index DHT : lecture rapide des torrents | L'index lit lui-même la liste des fichiers auprès des pairs trouvés dans la DHT, sans passer par un torrent temporaire. Jamais avec un proxy, une interface imposée ou le chiffrement obligatoire. |
| `indexEverything` | `Boolean` | `true` | Index DHT : tout ce que l'appli voit passer | Les torrents publics vus ailleurs dans l'appli entrent aussi dans l'index : résultats des sites publics, flux publics, tes propres torrents publics (cherchables ici, jamais donnés aux autres), index partagés par les autres utilisateurs. Jamais un torrent privé ni un site privé. |
| `trackerFullScrape` | `Boolean` | `true` | Index DHT : liste complète des trackers publics | Une fois par jour au plus, et seulement en Wi-Fi, demande aux trackers publics qui l'acceptent la liste de tous leurs torrents (scrape complet). Un tracker qui refuse n'est plus jamais redemandé. |
| `dhtNames` | `Boolean` | `true` | Index DHT : garder le nom quand la liste des fichiers manque | Un torrent dont la liste des fichiers ne peut pas être lue reste trouvable par le nom que donne la DHT ou le site (marqué « nom seulement » quand sa taille non plus n'est pas connue), puis complété dès que sa liste arrive. Il n'est jamais donné aux autres utilisateurs. |
| `dhtUploadRateLimitKiB` | `Int` | `64` | Débit maximal de la DHT | Plafond d'envoi de la DHT (recherches de pairs, index). libtorrent met 8 Kio/s par défaut ; en données mobiles ou sur une connexion faible, 8 Kio/s au plus. |
| `dhtBootstrapNodes` | `List<String>` | `DHT_ROUTERS` | Nœuds d'amorçage DHT | hôte:port séparés par des virgules. Un nœud muet (catalogue de la veille, ou introuvable au démarrage précédent) reste dans la liste mais est sauté au démarrage, marqué dans l'onglet DHT ; les nœuds vivants du catalogue s'ajoutent à une liste de nœuds publics. |
| `dhtExtendedRoutingTable` | `Boolean` | `true` | Table DHT étendue | Garde plus de nœuds : recherches plus rapides. |
| `dhtMaxPeersReply` | `Int` | `100` | Pairs par réponse DHT | — |
| `dhtSearchBranching` | `Int` | `10` | Parallélisme des recherches DHT | — |
| `dhtAggressiveLookups` | `Boolean` | `true` | Recherches DHT agressives | Interroge plus de nœuds à la fois. |
| `dhtReadOnly` | `Boolean` | `false` | DHT en lecture seule (BEP 43) | Cherche et s'annonce comme d'habitude, mais ne répond plus aux autres nœuds : moins de trafic et de batterie, les mêmes pairs trouvés. |
| `dhtReadOnlyOnMobile` | `Boolean` | `true` | DHT en lecture seule en données mobiles | Seulement en 4G/5G. Derrière l'adresse partagée de l'opérateur (CGNAT), les autres nœuds ne peuvent pas nous joindre : en lecture seule (BEP 43), on ne leur fait pas perdre de temps. Nos propres recherches de pairs ne changent pas, aucun pair n'est perdu. |
| `webtorrent` | `Boolean` | `true` | WebTorrent (pairs des navigateurs) | Échange aussi avec les essaims WebTorrent des navigateurs (WebRTC), par les trackers wss://. Coupé en mode anonyme et derrière un proxy des pairs ou des trackers : une connexion WebRTC montrerait l'adresse du téléphone. |
| `addWebTorrentTrackers` | `Boolean` | `true` | Trackers WebTorrent publics | Ajoute aux torrents publics les trackers WebTorrent en service (liste vérifiée chaque jour) pour rencontrer les pairs des navigateurs. Jamais aux torrents privés, aux torrents I2P ni en mode anonyme. |
| **Fin CX-42** | | | | |
| `webtorrentOffers` | `Int` | `10` | — | WebRTC offers per WebTorrent tracker announce. |
| **Découverte de pairs** | | | | |
| `webtorrentTimeoutSeconds` | `Int` | `120` | WebTorrent : délai de connexion | — |
| `webtorrentStunServer` | `String` | `"stun.l.google.com:19302"` | WebTorrent : serveur STUN | hôte:port. Sert à traverser les box (NAT) pour les connexions WebRTC. |
| `webtorrentStunFallbacks` | `List<String>` | `fr.lillite.partage.core.net.StunFallback.DEFAULT` | WebTorrent : serveurs STUN de repli | hôte:port séparés par des virgules. Tant que le serveur STUN ci-dessus ne répond pas (contrôle toutes les 30 min et à chaque changement de réseau), l'appli prend le premier de ces serveurs qui répond, puis revient au vôtre dès qu'il répond. Vide : jamais de repli. |
| `maxWebSeedConnections` | `Int` | `3` | Web seeds par torrent | Serveurs HTTP utilisés en même temps pour un torrent. |
| **Fin CX-42** | | | | |
| `autoScrapeIntervalSeconds` | `Int` | `1800` | — | RS-47: libtorrent settings left unused before, now adjustable; their defaults stay libtorrent's (no bench showed a gain in changing them). Seconds between two scrapes of a queued torrent (the queue uses its swarm to choose), and the shortest a tracker is scraped again. |
| `autoScrapeMinIntervalSeconds` | `Int` | `300` | — | — |
| `lsdIntervalSeconds` | `Int` | `300` | — | RS-47: seconds between two local network announces (LSD, BEP 14) of a torrent. |
| `dhtPreferVerifiedNodeIds` | `Boolean` | `true` | — | RS-47: the DHT keeps the nodes whose id matches their address (BEP 42) first. |
| `dhtEnforceNodeId` | `Boolean` | `false` | — | RS-47: BEP 42 enforced: a node whose id does not match its address is not kept at all. |
| `dhtIgnoreDarkInternet` | `Boolean` | `true` | — | RS-47: nodes on addresses no one should use (« dark internet ») are left out of the DHT. |
| **Découverte de pairs** | | | | |
| `dhtMaxTorrents` | `Int` | `10_000` | DHT : torrents gardés pour les autres nœuds | Torrents dont la DHT garde les annonces pour les autres nœuds (libtorrent : 2 000). Ne change pas ce qu'entend l'index DHT (une annonce lui parvient avant d'être gardée) : donne de meilleures réponses aux autres nœuds, qui nous gardent alors dans leurs tables. La limite atteinte, les annonces de nouveaux torrents sont ignorées ; chaque pair s'efface 45 minutes après sa dernière annonce. Au-delà de 100 000 pairs gardés (environ 4 Mo, jusqu'au double avec la réserve des listes, moins sur un téléphone à peu de mémoire), l'appli freine d'elle-même la croissance en abaissant cette limite et la suivante, puis les rétablit. En données mobiles ou sur une connexion faible, 2 000 au plus : les nouvelles annonces sont refusées, celles déjà gardées s'effacent en 45 minutes au plus. |
| `dhtMaxPeers` | `Int` | `500` | DHT : pairs gardés par torrent | Pairs gardés pour chaque torrent annoncé chez nous, IPv4 et IPv6 chacun (libtorrent : 500). Environ 40 octets par pair. Une réponse DHT en donne au plus « Pairs par réponse DHT ». En données mobiles ou sur une connexion faible, 500 au plus. |
| `dhtMaxDhtItems` | `Int` | `2_000` | DHT : éléments gardés (BEP 44) | Éléments que la DHT garde pour les autres nœuds (libtorrent : 700), limite appliquée à la table des éléments fixes et à celle des modifiables chacune. Environ 1,2 à 1,3 Ko par élément : quelque 5 Mo à 2 000 quand les deux sont pleines. En données mobiles ou sur une connexion faible, 700 au plus : seuls les nouveaux éléments sont refusés. |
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
| **LD-40 (DHT Vuze/BiglyBT) : seconde DHT, celle de BiglyBT et Vuze, à côté de celle de libtorrent.** | | | | |
| `vuzeDht` | `Boolean` | `true` | — | Looks up and announces the public torrents on the Vuze/BiglyBT DHT too (LD-40): peers that only BiglyBT and Vuze users announce there. Never a private or I2P torrent; off by itself with a proxy or the anonymous mode (its UDP would leave beside them), bound to the chosen interface. |
| **Découverte de pairs** | | | | |
| `vuzeDhtIpv6` | `Boolean` | `true` | DHT Vuze en IPv6 | Rejoint aussi le réseau IPv6 de la DHT Vuze (si le téléphone a une adresse IPv6). |
| **LF-10 : torrents mutables (BEP 46)** | | | | |
| `mutableCheckMinutes` | `Int` | `30` | — | Minutes between two readings of each BEP 46 link followed (BEP 44 items live about two hours in the DHT). |
| `mutableKeepAlive` | `Boolean` | `true` | — | LF-27: the signed item of each link followed is put again in the DHT every hour, so that it outlives an absent publisher. |
| **LF-15 : fusion d'essaims (BiglyBT)** | | | | |
| `swarmMerge` | `Boolean` | `true` | — | Two torrents of the list holding the same file share the pieces already checked (each piece checked again by libtorrent). |
| `swarmMergeAllCopies` | `Boolean` | `false` | — | Fills the copies of the file a torrent does not download too (priority « skip »), so that every copy is complete. |
| `swarmMergeSameName` | `Boolean` | `false` | — | Same name as well as same size (v2 files always match by their file root). |
| `swarmMergeTolerance` | `Int` | `0` | — | Bytes two sizes may differ by and still be taken for the same file (0: exactly the same size). |
| **LF-14 : annuaire des torrents** | | | | |
| `torrentDirectory` | `Boolean` | `false` | — | The user's public torrents (never private ones) are published in the DHT for the members who follow them (opt-in). |
| **LF-16 : cross-seed** | | | | |
| `crossSeed` | `Boolean` | `true` | — | For each finished torrent, the sources are searched once for torrents with the same files. |
| `crossSeedAuto` | `Boolean` | `true` | — | A torrent found with the same files is added for seeding (after a full check) without asking. |
| **LF-18 (chat BiglyBT) : salons de discussion d'azmsgsync sur la DHT Vuze.** | | | | |
| `vuzeChat` | `Boolean` | `true` | — | BiglyBT's chat rooms on the Vuze DHT (LF-18): a room per public torrent and BiglyBT's general rooms, joined only when opened. Never for a private or I2P torrent; off with the Vuze DHT. |
| **LH-7 à LH-10 : la recherche décentralisée de Tribler, sans site.** | | | | |
| `tribler` | `Boolean` | `true` | — | Searches Tribler's network too (Content Discovery, IPv8): each search goes to 20 Tribler peers, who see its words, not who we are beyond our address. Off by itself with a proxy or the anonymous mode (its UDP would leave beside them), bound to BitTorrent's chosen interface. |
| `triblerAnswer` | `Boolean` | `true` | — | Answers the searches of Tribler peers, from the torrents learned on Tribler only (never ours). |
| **Découverte de pairs** | | | | |
| `triblerStoreSize` | `Int` | `20_000` | Torrents Tribler gardés | Gardés sur le téléphone, même après un redémarrage, et retrouvés à la recherche suivante. |
| `triblerMaxPeers` | `Int` | `100` | Pairs Tribler | Utilisateurs de Tribler gardés en contact (100 conseillé : plus de torrents connus et de réponses, mesuré) ; chaque recherche part vers 20 d'entre eux. |
| `triblerPort` | `Int` | `0` | Port UDP de Tribler | 0 : tiré une fois au hasard, puis gardé. |
| `triblerTunnels` | `Boolean` | `true` | Tunnels anonymes de Tribler | Pour les torrents marqués anonymes : ils passent par des relais du réseau Tribler, qui cachent votre adresse. Aucun circuit n'est construit tant qu'aucun torrent n'en a besoin. |
| `triblerHops` | `Int` | `1` | Relais d'un torrent anonyme | 1 comme Tribler ; chaque relais en plus cache mieux mais divise la vitesse. |
| `triblerAnonymousByDefault` | `Boolean` | `false` | Nouveaux torrents anonymes | Chaque nouveau torrent passe par les tunnels, sauf avis contraire à l'ajout. Jamais un torrent privé. |
| `triblerRelay` | `Boolean` | `false` | Relayer pour les autres | Transporte les circuits chiffrés d'autres utilisateurs de Tribler (vous ne voyez ni leur contenu ni leur destination). Consomme du débit et de la batterie. |
| `triblerExit` | `Boolean` | `false` | Nœud de sortie pour les autres | Le trafic d'autres utilisateurs sort sur Internet depuis VOTRE adresse : c'est vous que l'on voit. À n'activer qu'en connaissance de cause. |
| `triblerRelayWifiCharging` | `Boolean` | `true` | Relais seulement en Wi-Fi et en charge | Relais et sortie s'arrêtent en données mobiles ou sur batterie. |
| `triblerRelayCeilingKiB` | `Int` | `512` | Plafond du relais | Débit moyen sur une minute porté pour les autres ; au-delà, aucun nouveau circuit pendant 5 min. 0 : sans plafond. |
| `triblerSearchThroughTunnels` | `Boolean` | `true` | Recherches Tribler par un circuit | Quand les tunnels ont un circuit, une recherche Tribler part par lui, avec une clé tirée pour elle : les pairs voient ses mots, pas votre adresse. |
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
| `anonymousMode` | `Boolean` | `false` | Mode anonyme | Masque le nom et la version du client et coupe WebTorrent (WebRTC). À laisser coupé avec les trackers privés : ils refusent souvent un client sans nom. |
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
| **Fin LH-13 à LH-18** | | | | |
| `i2pCatalogue` | `Boolean` | `true` | — | IP-1/IP-3: the catalogue of I2P torrents (full scrape of I2P's open trackers, hashes heard on the I2P DHT, their file lists read over I2P), searchable as « Catalogue I2P ». Wi-Fi only, unless the DHT index may run on mobile data too. |
| **Sécurité et confidentialité** | | | | |
| `i2pBandwidthKBps` | `Int` | `512` | I2P : débit du routeur | Built-in router bandwidth (KB/s), share of it for other users' tunnels, transit on or off. |
| `i2pSharePercent` | `Int` | `50` | I2P : part pour les autres | Part du débit qui relaie les tunnels des autres utilisateurs d'I2P. |
| `i2pTransit` | `Boolean` | `true` | I2P : relayer pour les autres | Le réseau I2P vit de ces relais. Coupé : moins de données et de batterie, mais tunnels un peu moins bons. |
| `i2pInboundQuantity` | `Int` | `3` | I2P : tunnels entrants | Plus de tunnels = plus de débit, un peu plus de charge. |
| `i2pOutboundQuantity` | `Int` | `3` | I2P : tunnels sortants | — |
| `i2pInboundLength` | `Int` | `3` | I2P : sauts des tunnels entrants | Plus de sauts = plus d'anonymat, moins de débit (3 conseillé, 0 = sans anonymat). Pris en compte à la reconnexion au routeur. |
| `i2pOutboundLength` | `Int` | `3` | I2P : sauts des tunnels sortants | 0 = aucun relais, donc sans anonymat (3 conseillé). |
| **Avancé** | | | | |
| `alertQueueSize` | `Int` | `5000` | File d'alertes du moteur | — |
| **Fin LH-13 à LH-18** | | | | |
| `activeRev` | `Int` | `0` | — | [ActiveLimits.ACTIVE_REV] once the active limits were moved to this phone's measured safe value (RS-92, [withMeasuredActive]). |
| `connectRev` | `Int` | `0` | — | [CONNECT_REV] once the connection delays saved before were moved (OPT-13, [withFasterConnects]). |
| `triblerPeersRev` | `Int` | `0` | — | 1 once the Tribler peers saved at the old default were moved to the measured one (BD-5, [withMeasuredTribler]). |
| `rawOverrides` | `Map<String, String>` | `emptyMap()` | — | Any libtorrent setting by name, for example `"unchoke_interval" to "10"`. |
| `organize` | `BtOrganizeSettings` | `BtOrganizeSettings()` | — | Lot 3a: incomplete folder, exclusions, suffix, copies of the .torrent, rules, presets, watched folders, end actions (Réglages › BitTorrent › Organisation). |
| `automation` | `BtAutomationSettings` | `BtAutomationSettings()` | — | Lot 3b: trackers, rates, planning, automation and security (Réglages › BitTorrent › Automatisation, Débits avancés, Sécurité). |

## Fichiers terminés (`FilesSettings`)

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
| `deleteArchive` | `Boolean` | `false` | Delete the archive once unpacked (it is then no longer shared); a torrent's archive follows the next two. |
| `archivePublic` | `ArchiveAfter?` | `null` | CF-91: the archive of a public torrent once unpacked; null: as [deleteArchive], waiting for its torrent. |
| `archivePrivate` | `ArchiveAfter` | `ArchiveAfter.WITH_TORRENT` | CF-91: the archive of a private torrent once unpacked; sharing goes on by default (ratio). |
| `trashDays` | `Int` | `7` | CF-47: days a deleted file stays in the trash (0: deleted at once, after the « Annuler » delay). |
| `warnDangerous` | `Boolean` | `true` | CF-52: warn before opening a program, a script or a disguised file. |
| `virusTotal` | `Boolean` | `false` | CF-52: VirusTotal check by fingerprint (the user's key; off by default: it talks to an outside service). |
| `virusTotalAuto` | `Boolean` | `true` | Check every finished program or archive automatically (otherwise: on demand). |

## Onglet BitTorrent (affichage, notifications, graphiques) (`BtTabSettings`)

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

## Apparence et affichage (`DisplaySettings`)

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

## Pages web ouvertes dans l'appli (`WebPageSettings`)

Où : Réglages › Apparence et affichage › Pages web ; champ `webPages` de UserSettings. Code : `app/src/main/kotlin/fr/lillite/partage/WebPages.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `dark` | `String` | `"app"` | AF-31: dark web pages: "app" (dark when the app is), "always" or "never". |
| `forceZoom` | `Boolean` | `true` | AF-32: two-finger zoom also on the sites that forbid it. |
| `textPercent` | `Int` | `100` | AF-33: text size of the web pages in percent, on top of the phone's (50 to 200). |
| `lightSites` | `Set<String>` | `emptySet()` | AF-34: sites kept in their own light colours, whatever [dark] says. |
| `ownZoomSites` | `Set<String>` | `emptySet()` | AF-34: sites whose zoom is never forced. |

## Organisation des torrents (dossiers, règles, actions de fin) (`BtOrganizeSettings`)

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

## Préréglages d'ajout de torrents (`BtAddPreset`)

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

## Règles d'ajout de torrents (`BtRule`)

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

## Automatisation, débits avancés et sécurité BitTorrent (`BtAutomationSettings`)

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

## Préréglages d'ajout de liens ed2k (`AddPreset`)

Où : Réglages › eMule › Préréglages d'ajout. Code : `app/src/main/kotlin/fr/lillite/partage/Prefs.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `name` | `String` | `(obligatoire)` | — |
| `category` | `Int?` | `null` | — |
| `priority` | `String?` | `null` | — |
| `paused` | `Boolean` | `false` | — |
| `sequential` | `Boolean` | `false` | — |

## Règles de nettoyage des noms (`NameRule`)

Où : Réglages › Fichiers › Noms. Code : `app/src/main/kotlin/fr/lillite/partage/Prefs.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `find` | `String` | `(obligatoire)` | — |
| `replace` | `String` | `""` | — |
| `regex` | `Boolean` | `false` | — |

## Indexeurs Torznab ou flux de recherche ajoutés (`Indexer`)

Où : Réglages › Recherche › Indexeurs. Code : `app/src/main/kotlin/fr/lillite/partage/Prefs.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `name` | `String` | `(obligatoire)` | — |
| `url` | `String` | `(obligatoire)` | — |
| `apiKey` | `String` | `(obligatoire)` | — |
| `enabled` | `Boolean` | `true` | — |
| `kind` | `String` | `"torznab"` | "torznab", or "rss" for a search feed whose address contains {q}. |

## Réglages imbriqués : `CpuLimitSettings` (`CpuLimitSettings`)

Où : champ de type `CpuLimitSettings` d'un réglage ci-dessus. Code : `core/src/main/kotlin/fr/lillite/partage/core/cpu/CpuLimit.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `mode` | `CpuLimitMode` | `CpuLimitMode.AUTO` | Off, automatic (the heat decides, default), always held at the target, or held at the target only while hot. |
| `targetPercent` | `Int` | `30` | Target share of the whole processor (all cores) for [CpuLimitMode.ALWAYS] and [CpuLimitMode.AUTO_CAPPED], 10 to 100 %. |

## Réglages imbriqués : `SettingsProfile` (`SettingsProfile`)

Où : champ de type `SettingsProfile` d'un réglage ci-dessus. Code : `core/src/main/kotlin/fr/lillite/partage/core/automation/Automation.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `id` | `String` | `(obligatoire)` | — |
| `name` | `String` | `(obligatoire)` | — |
| `settings` | `String` | `"{}"` | — |

## Réglages imbriqués : `NetworkRule` (`NetworkRule`)

Où : champ de type `NetworkRule` d'un réglage ci-dessus. Code : `core/src/main/kotlin/fr/lillite/partage/core/automation/Automation.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `match` | `String` | `(obligatoire)` | « wifi:<ssid> » a known Wi-Fi, « wifi-public » any other Wi-Fi, « mobile » mobile data, « ethernet ». |
| `profile` | `String` | `""` | The profile applied (id), or empty for none. |
| `requireVpn` | `Boolean` | `false` | Public Wi-Fi: nothing runs without a VPN. |

## Réglages imbriqués : `AutoRule` (`AutoRule`)

Où : champ de type `AutoRule` d'un réglage ci-dessus. Code : `core/src/main/kotlin/fr/lillite/partage/core/automation/Automation.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `id` | `String` | `(obligatoire)` | — |
| `name` | `String` | `""` | — |
| `enabled` | `Boolean` | `true` | — |
| `trigger` | `String` | `(obligatoire)` | CHARGER_ON, CHARGER_OFF, BATTERY_BELOW, BATTERY_ABOVE, DOWNLOAD_DONE, ALL_DONE, NETWORK_WIFI, NETWORK_MOBILE, VPN_DOWN, TIME. |
| `value` | `Int` | `0` | Threshold (battery %), minute of the day (TIME), or 0. |
| `filter` | `String` | `""` | Text filter for DOWNLOAD_DONE (name contains, empty = any). |
| `action` | `String` | `(obligatoire)` | SPEED_MAX, SPEED_TURTLE, PAUSE_ALL, RESUME_ALL, PROFILE, MOVE_AND_SHARE, NOTIFY, STOP_APP. |
| `target` | `String` | `""` | Profile id (PROFILE) or folder (MOVE_AND_SHARE, a SAF tree address). |

## Réglages imbriqués : `RemoteDevice` (`RemoteDevice`)

Où : champ de type `RemoteDevice` d'un réglage ci-dessus. Code : `app/src/main/kotlin/fr/lillite/partage/Prefs.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `name` | `String` | `(obligatoire)` | — |
| `url` | `String` | `(obligatoire)` | — |

## Réglages imbriqués : `SavedFilter` (`SavedFilter`)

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

## Réglages imbriqués : `PlayerSettings` (`PlayerSettings`)

Où : champ de type `PlayerSettings` d'un réglage ci-dessus. Code : `core/src/main/kotlin/fr/lillite/partage/core/media/PlayerSettings.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `defaultPlayer` | `DefaultPlayer` | `DefaultPlayer.BUILT_IN` | LG-7: which player opens a media file: [DefaultPlayer.BUILT_IN], [DefaultPlayer.VLC] or [DefaultPlayer.ASK]. |
| `decoding` | `Decoding` | `Decoding.AUTO` | Decoding: hardware decoders first, software ones as a fallback ([Decoding.AUTO]), or one kind only. |
| `bufferSeconds` | `Int` | `120` | Seconds of media buffered ahead (15 to 300); more is smoother on a slow torrent. |
| `audioLanguages` | `List<String>` | `emptyList()` | LG-3: preferred audio languages, BCP 47 tags by order; empty = the app's language then English. |
| `subtitleLanguages` | `List<String>` | `emptyList()` | LG-3: preferred subtitle languages; empty = the app's language then English. |
| `subtitlesOn` | `Boolean` | `true` | LG-3: subtitles shown by default when a track in a preferred language exists. |
| `subtitlesNearby` | `Boolean` | `true` | LG-4: subtitle files next to the film (same name, Subs folder) loaded by themselves. |
| `subtitleScale` | `Int` | `100` | LG-4: size of the subtitles in percent of the system's caption size (50 to 300). |
| `subtitleColor` | `Long` | `0xFFFFFFFF` | LG-4: colour of the subtitle text, ARGB. |
| `subtitleBackground` | `Boolean` | `false` | LG-4: a dark box behind the subtitle text. |
| `subtitleBottom` | `Int` | `8` | LG-4: height of the subtitles above the bottom, in percent of the picture (0 to 40). |
| `subtitleSystemStyle` | `Boolean` | `false` | LG-11: the system's caption settings (size, colours) are followed instead of the ones above. |
| `resume` | `Boolean` | `true` | LG-5: the position is kept per file and offered at the next opening. |
| `resumeWithoutAsking` | `Boolean` | `true` | LG-5: resume without asking (otherwise a « Reprendre à … » button is shown). |
| `playNext` | `Boolean` | `true` | LG-5: the next file of the same torrent or folder starts at the end. |
| `seekSeconds` | `Int` | `10` | LG-1: seconds of the back and forward buttons and of a double tap (5 to 60). |
| `gestures` | `Boolean` | `true` | LG-6: swipe gestures (seek, volume, brightness), double tap and pinch to zoom. |
| `aspect` | `Aspect` | `Aspect.FIT` | LG-6: picture format at opening. |
| `rotation` | `Rotation` | `Rotation.FOLLOW_VIDEO` | LG-6: rotation of the screen while a video plays. |
| `pictureInPicture` | `Boolean` | `true` | LG-1: picture in picture when leaving the app during a video. |
| `backgroundAudio` | `Boolean` | `true` | LG-1: audio keeps playing screen off or app left, with its notification. |
| `speedPercent` | `Int` | `100` | LG-1: speed of a new playback in percent (25 to 400). |
| `keepScreenOn` | `Boolean` | `true` | LG-1: the screen stays on while a video plays. |
| `scrubPicture` | `Boolean` | `true` | LG-30: the picture follows the finger during a swipe or on the progress bar. |
| `prepareNext` | `Boolean` | `true` | LG-34: the start of the next file is made ready before the current one ends (with [playNext]). |
| `voiceBoost` | `VoiceBoost` | `VoiceBoost.OFF` | LG-35: voices raised above music and noise. |
| `skipSilence` | `Boolean` | `false` | LG-36: silences longer than half a second are shortened. |

## Réglages imbriqués : `RateSchedule` (`RateSchedule`)

Où : champ de type `RateSchedule` d'un réglage ci-dessus. Code : `net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtTools.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `enabled` | `Boolean` | `false` | — |
| `fromMinute` | `Int` | `8 * 60` | — |
| `toMinute` | `Int` | `20 * 60` | — |
| `days` | `Set<Int>` | `(1..7).toSet()` | ISO days, 1 = Monday … 7 = Sunday. |

## Réglages imbriqués : `TrackerRule` (`TrackerRule`)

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

## Réglages imbriqués : `RateGroup` (`RateGroup`)

Où : champ de type `RateGroup` d'un réglage ci-dessus. Code : `net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtRates.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `name` | `String` | `(obligatoire)` | — |
| `category` | `String` | `""` | Torrents of this category (« Films » covers « Films/HD »), empty = not by category. |
| `tag` | `String` | `""` | Torrents with this tag, empty = not by tag. |
| `members` | `Set<String>` | `emptySet()` | Torrents put in this group by hand (LD-10). |
| `downloadLimit` | `Int` | `0` | — |
| `uploadLimit` | `Int` | `0` | — |

## Réglages imbriqués : `AutoUploadBounds` (`AutoUploadBounds`)

Où : champ de type `AutoUploadBounds` d'un réglage ci-dessus. Code : `net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtRates.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `floorKiB` | `Int` | `16` | Never below, KiB/s (16 = the value of OPT-3). |
| `ceilingKiB` | `Int` | `0` | Never above, KiB/s, 0 = no ceiling. |
| `highDeltaMs` | `Int` | `150` | Extra delay (ms) that means the uplink queue fills (150 = the value of OPT-3). |

## Réglages imbriqués : `NetworkLimits` (`NetworkLimits`)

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

## Réglages imbriqués : `MobileQuota` (`MobileQuota`)

Où : champ de type `MobileQuota` d'un réglage ci-dessus. Code : `net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtRates.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `bytes` | `Long` | `0` | Bytes per month, 0 = no quota. |
| `startDay` | `Int` | `1` | Day of the month the count starts again (1 to 28). |
| `warnPercent` | `Int` | `80` | Share (percent) at which a warning is shown. |

## Réglages imbriqués : `WeekGrid` (`WeekGrid`)

Où : champ de type `WeekGrid` d'un réglage ci-dessus. Code : `net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtAutomation.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `enabled` | `Boolean` | `false` | — |
| `cells` | `String` | `"F".repeat(HOURS)` | 168 letters: F full, R reduced, U upload only, D download only, P pause. |
| `reducedDownload` | `Int` | `512 * 1024` | Limits of [GridAction.REDUCED], bytes/s (0 = none). |
| `reducedUpload` | `Int` | `128 * 1024` | — |

## Réglages imbriqués : `AutoRemove` (`AutoRemove`)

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

## Réglages imbriqués : `CountryFilter` (`CountryFilter`)

Où : champ de type `CountryFilter` d'un réglage ci-dessus. Code : `net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/BtSecurity.kt`.

| Réglage | Type | Défaut | Description (commentaire du code) |
|---|---|---|---|
| `mode` | `Mode` | `Mode.OFF` | — |
| `countries` | `Set<String>` | `emptySet()` | ISO 3166 codes, upper case (« FR », « US »). |

## Profils BitTorrent (`BtSettings.preset`)

RS-92 : sur le téléphone, « Vitesse maximale », « Données mobiles » et « Équilibré » relèvent
`activeDownloads`, `activeSeeds` et `activeLimit` à la valeur sûre mesurée pour sa mémoire
(`ActiveLimits.default`, jamais en dessous des valeurs ci-dessous). Le tableau donne les valeurs écrites.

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
| `connectBurstPerSecond` | `500` | — | `10` | `100` | `8` |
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
| `unansweredPerTorrent` | `1000` | — | `0` | `0` | `0` |
| `uploadSlots` | `50` | — | `8` | `50` | `4` |
| `uploadSlotsPerTorrent` | `16` | — | `4` | `16` | `2` |
| `utpConnectTimeoutMs` | — | — | — | — | `3000` |
