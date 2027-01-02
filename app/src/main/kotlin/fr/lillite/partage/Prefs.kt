package fr.lillite.partage

import android.content.Context
import androidx.core.content.edit
import fr.lillite.partage.bittorrent.BtProfile
import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.core.files.decodeKeepingTheRest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class Indexer(
    val name: String,
    val url: String,
    val apiKey: String,
    val enabled: Boolean = true,
    /** "torznab", or "rss" for a search feed whose address contains {q}. */
    val kind: String = "torznab",
)

/**
 * RS-18: the indexers of an imported instance not in [have] yet (same address), each a Torznab
 * source named « indexer (Prowlarr) », with the instance's key, switched on.
 */
fun importedIndexers(have: List<Indexer>, found: List<fr.lillite.partage.search.IndexerImport.Found>, label: String, apiKey: String): List<Indexer> {
    val urls = have.mapTo(HashSet()) { it.url }
    return found.filter { urls.add(it.torznabUrl) }.map { Indexer("${it.name} ($label)", it.torznabUrl, apiKey) }
}

/** Another Partage P2P whose web interface this one opens (CF-89). */
@Serializable
data class RemoteDevice(val name: String, val url: String)

/** Upload limit value meaning « 80 % de la capacité de la ligne » (cahier : débits). */
const val AUTO_LIMIT = -1

/** eMule settings (Réglages › eMule); defaults are the ones of the specification. */
/** One named way of adding ed2k links (CF-35). [priority]: an Ed2kPriority name, null = automatic. */
@Serializable
data class AddPreset(
    val name: String,
    val category: Int? = null,
    val priority: String? = null,
    val paused: Boolean = false,
    val sequential: Boolean = false,
)

@Serializable
data class EmuleSettings(
    /** eMule on mobile data (on: everything at full by default, maintainer's rule of 9 Dec. 2026; CGNAT often gives a low ID). */
    val onMobile: Boolean = true,
    // ---- Connection (step 10) ----
    /** TCP port; 0 until the first start picks one at random (10000–60000). */
    val tcpPort: Int = 0,
    /** UDP port (Kad, UDP sources, global search); 0 = TCP + 10. */
    val udpPort: Int = 0,
    /** Open the ports on the home router (UPnP, NAT-PMP, PCP). */
    val portMapping: Boolean = true,
    /** CX-31: each method of opening, on its own (all on). */
    val mapPcp: Boolean = true,
    val mapNatPmp: Boolean = true,
    val mapUpnp: Boolean = true,
    /** CX-31: lease asked of the box, minutes (renewed at half). */
    val portLeaseMinutes: Int = 120,
    /** CX-33: check every 10 min that the box still forwards the ports, and open again what it lost. */
    val portCheck: Boolean = true,
    /** CX-34: a public port already forwarded to another device on the box: the next free one is taken. */
    val portConflictMove: Boolean = true,
    /** CX-41: a listening port already taken on the phone by another app: the next free one is used and kept. */
    val portBusyNext: Boolean = true,
    /** CX-41: TCP keep-alive on the server link (with the server ping every minute, a dead link is seen in 90 s). */
    val serverKeepAlive: Boolean = true,
    /** CX-41: buffers of eMule's TCP links, KiB; 0 = the system's (Android tunes them by itself: the best measured). */
    val socketBufferKb: Int = 0,
    /** Networks eMule runs on: 0 Wi-Fi and (if allowed) mobile data, 1 Wi-Fi only, 2 mobile data only. */
    val networkMode: Int = 0,
    val maxConnections: Int = 2_000,
    val newConnectionsPer5s: Int = 100,
    val halfOpen: Int = 100,
    /** Seconds: to open a connection, and of silence before a client is dropped. */
    val connectTimeout: Int = 30,
    val idleTimeout: Int = 40,
    /** Servers at all; off = Kad only. */
    val servers: Boolean = true,
    val autoConnect: Boolean = true,
    val favoritesOnly: Boolean = false,
    val secondaryWifi: Int = 3,
    val secondaryMobile: Int = 3,
    val globalSearch: Boolean = true,
    val udpSources: Boolean = true,
    val updateListOnStart: Boolean = true,
    val listUrls: List<String> = fr.lillite.partage.ed2k.ServerList.DEFAULT_URLS,
    /** Default list addresses already offered to this install (see [withSources]). */
    val offeredListUrls: List<String> = emptyList(),
    /** Unix time (ms) of the last list update, shown on the Servers screen. */
    val lastListUpdate: Long = 0,
    val addAnnouncedServers: Boolean = true,
    /**
     * AE-9: servers named by clients that ask us for a file join the list (eMule's "from
     * clients"). Off, as in eMule: many fake servers travel this way. When on, they wait in
     * quarantine until checked, 20 an hour at most.
     */
    val addClientServers: Boolean = false,
    /** Dead servers are removed after this many failures in a row (0 = never). */
    val maxServerFails: Int = 5,
    /** Server names or addresses the user blocks (a "*" matches anything). */
    val blockedServers: List<String> = emptyList(),
    val showServerMessages: Boolean = true,
    /** Servers tried first on Wi-Fi and on mobile data (by host:port). */
    val wifiFavorites: Set<String> = emptySet(),
    val mobileFavorites: Set<String> = emptySet(),
    /** SV-24: less safe servers (excluded, IP filter, catalogue) are shown on the Servers screen. */
    val showRiskyServers: Boolean = true,
    /** SV-15: our shared files are never published on a less safe server, even when connected to it. */
    val protectSharesOnRisky: Boolean = true,
    /** SV-16: less safe servers are asked for their status too (off: a status request gives them our address). */
    val statusOfRiskyServers: Boolean = false,
    /** SV-18: the Servers screen shows a table (off: the list of cards). */
    val serversTable: Boolean = true,
    // ---- Sharing and upload (step 3) ----
    /** Folders shared besides finished downloads: Storage Access Framework tree URIs. */
    val shareFolders: List<String> = emptyList(),
    val shareSubfolders: Boolean = true,
    /** CM-3: shared folders whose personal documents are held back, and those the user shares whole; in neither list: not asked yet. */
    val shareHeld: List<String> = emptyList(),
    val shareWhole: List<String> = emptyList(),
    /** Extra exclusion patterns (* and ?), on top of the built-in ones (.part, .tmp…). */
    val shareExclude: List<String> = emptyList(),
    /** Share the verified parts of files still downloading (eMule does, it helps rare files). */
    val shareIncomplete: Boolean = true,
    /** Hash new shared files only while charging (MD4 + AICH reads the whole file). */
    val hashOnlyCharging: Boolean = false,
    /** ED-98: days between two checks of a shared file's content, on the charger (0: never). */
    val recheckSharedDays: Int = 30,
    val uploadEnabled: Boolean = true,
    /** Upload on mobile data (eMule credits: who sends gets more). */
    val uploadOnMobile: Boolean = true,
    /** Upload limits in KiB/s; 0 = no limit. On Wi-Fi, [AUTO_LIMIT] = 80 % of the line's capacity. */
    val uploadLimitWifi: Int = AUTO_LIMIT,
    /** Line capacity in KiB/s, given by the user; 0 = the measured one (speed test on Wi-Fi). */
    val lineDownKb: Int = 0,
    val lineUpKb: Int = 0,
    val uploadLimitMobile: Int = 0,
    /** Download limits in KiB/s; 0 = no limit. */
    val downloadLimitWifi: Int = 0,
    val downloadLimitMobile: Int = 0,
    /** eMule's 1:3 / 1:4 rule: a small upload limit caps the download (off: the download is never held back). */
    val crossLimits: Boolean = false,
    /** Scheduler rules, one per line (Schedule.encode). */
    val schedule: List<String> = emptyList(),
    /** Adaptive upload: 0 off, 1 latency (USS), 2 whole device (NAFC). */
    val speedSense: Int = 1,
    /** Extra latency allowed over the quietest one, ms (USS). */
    val pingTolerance: Int = 80,
    /** Country flags of clients and servers (local DB-IP base, updated monthly on Wi-Fi). */
    val flags: Boolean = true,
    /** Host pinged by USS: past the router, so that the modem's queue shows. */
    val pingHost: String = "1.1.1.1",
    /** Upload slots; 0 = automatic (eMule's rule: open slots while each runs well). */
    val uploadSlots: Int = 0,
    val maxQueue: Int = 5_000,
    val uploadCompression: Boolean = true,
    val compressionLevel: Int = 6,
    /** eMule credits (clients.met): who sent us data moves up our queue. */
    val credits: Boolean = true,
    // ---- Mods (step 8) ----
    /** PowerShare: files (MD4) served before the queue, and how many slots they may take. */
    val powerShare: Set<String> = emptySet(),
    // ---- lot 3: upload mods ----
    /** Release Bonus: files we just released (MD4 hex); their downloaders count double waiting time. */
    val releaseFiles: Set<String> = emptySet(),
    val powerShareMaxCopies: Int = 0,
    val spreadCredits: Boolean = true,
    val payBackFirst: Boolean = false,
    val fairPlay: Boolean = true,
    val recycleSlowSlots: Boolean = true,
    /** Enforce Ratio: download held to N × what we send (0 = off; never on by default). */
    val enforceRatio: Int = 0,
    val powerShareSlots: Int = 1,
    val sotn: Boolean = false,
    /** Hide parts already sent this many times (0 = off). */
    val hideOvershares: Int = 0,
    val pushSmallFiles: Boolean = false,
    val pushRareFiles: Boolean = false,
    /** Most files offered to each server (big lists get refused). */
    val maxOffered: Int = 2_000,
    // ---- Identity and security (step 4) ----
    val ipFilter: Boolean = true,
    /** eMule's level: ranges below it are blocked (127 = eMule's default). */
    val ipFilterLevel: Int = 127,
    val ipFilterUrl: String = fr.lillite.partage.ed2k.IpFilter.DEFAULT_URL,
    /** Download the list again every week. */
    val ipFilterAutoUpdate: Boolean = true,
    /** Unix time (ms) of the last successful download of the list. */
    val ipFilterLastUpdate: Long = 0,
    /** Apply the IP filter to servers too. */
    val filterServers: Boolean = true,
    /** Secure identification (RSA): protects the credits others earn with us. */
    val secureIdent: Boolean = true,
    /** Protocol obfuscation: 0 off, 1 supported, 2 requested (eMule's default), 3 required. */
    val obfuscation: Int = 2,
    /** AICH: repair corrupt parts block by block, and answer other clients. */
    val aich: Boolean = true,
    /** Hours a client that sent corrupt data stays banned; 0 = no ban. */
    val corruptBanHours: Int = 3,
    /** Anti-leecher (step 8): known leecher mods and names, stolen credits, hammering clients. */
    val antiLeech: Boolean = true,
    val antiLeechHours: Int = 2,
    val antiLeechNames: List<String> = emptyList(),
    val antiLeechCreditThieves: Boolean = true,
    val antiLeechAggressive: Boolean = true,
    val antiLeechNickThief: Boolean = true,
    val antiLeechFakeMods: Boolean = true,
    val antiLeechSxAbuse: Boolean = true,
    /** Strict SDC leecher lists (Chinese mods' DLP): off by default, catches some normal mods. */
    val antiLeechSdc: Boolean = false,
    /** Online anti-leecher list (one name or mod per line), fetched weekly; empty = none. */
    val antiLeechListUrl: String = "",
    val antiLeechOnline: List<String> = emptyList(),
    val antiLeechListUpdated: Long = 0,
    /** White list (never filtered) and static filter (always blocked): IPs, CIDR or ranges. */
    val ipWhitelist: List<String> = emptyList(),
    val ipStaticBlock: List<String> = emptyList(),
    /** VPN Guard: eMule stops while our public address is in one of these countries (ISO codes). */
    val vpnGuardCountries: Set<String> = emptySet(),
    /** A new random port at each start (off by default: useless, even harmful, with a forwarded port). */
    val randomPort: Boolean = false,
    /** LanCast: other Partage phones on the same Wi-Fi become sources (off: it tells the LAN we run the app). */
    val lanCast: Boolean = false,
    /** Let other users of the app search our DHT index (needs the directory; off by default). */
    val directoryShareIndex: Boolean = false,
    /** RS-143: members of the directory may receive the public part of our eMule index (off by default). */
    val directoryShareEd2kIndex: Boolean = false,
    /** SOCKS5 proxy for outgoing eMule TCP: "host:port", empty for none. */
    val proxy: String = "",
    val proxyUser: String = "",
    val proxyPassword: String = "",
    // ---- Community (step 8) ----
    /** Who may list our shared files: 0 nobody, 1 friends, 2 everybody. */
    val showShared: Int = 1,
    val messages: Boolean = true,
    val messagesFriendsOnly: Boolean = true,
    /** Strangers copy a few letters before their first message reaches us (eMule's chat captcha). */
    val chatCaptcha: Boolean = true,
    // ---- IRC (eMule's chat window), off by default ----
    val ircEnabled: Boolean = false,
    val ircServer: String = fr.lillite.partage.ed2k.IrcConfig.DEFAULT_SERVER,
    val ircPort: Int = 6667,
    val ircTls: Boolean = false,
    val ircNick: String = "",
    val ircChannels: List<String> = listOf("#emule"),
    val ircShowJoins: Boolean = false,
    // ---- Partage P2P directory (voluntary; each field is the user's choice) ----
    val directoryEnabled: Boolean = false,
    val directoryPseudo: String = "",
    val directoryShowFiles: Boolean = true,
    val directoryShowCountry: Boolean = false,
    val directoryOpenList: Boolean = false,
    val spamFilter: Boolean = true,
    val spamWords: List<String> = emptyList(),
    // ---- Instant messaging (lot M) ----
    /** Tell other Partage P2P users when we read their messages. */
    val readReceipts: Boolean = true,
    /** The spam filter learns from "spam" / "not spam". */
    val spamLearning: Boolean = true,
    /** Disguised letters, short links, waves of one text… */
    val spamTraps: Boolean = true,
    /** Days a held message stays in the Spam folder, 0: kept until deleted. */
    val spamDays: Int = 30,
    /** Spammers reported by several directory members are held at once (shares our reports too). */
    val sharedSpamList: Boolean = false,
    /** One notification a day that sums up the held messages (none by default). */
    val spamDigest: Boolean = false,
    /** Automatic answer while away (off by default: it writes to people). */
    val away: Boolean = false,
    val awayText: String = "Je ne suis pas disponible pour le moment, je te réponds dès que possible.",
    /** Attachments from friends and trusted senders download on their own. */
    val autoAttachments: Boolean = true,
    /** Friends are tried every 10 min to know who is online. */
    val probeFriends: Boolean = true,
    /** Quick answers shown above the message field. */
    val quickReplies: List<String> = listOf("D'accord", "Merci !", "Je regarde ça", "Plus tard"),
    /** Short introduction and interests in the directory profile. */
    val directoryBio: String = "",
    val directoryInterests: List<String> = emptyList(),
    /** Discussion rooms joined (directory members only). */
    val directoryRooms: List<String> = emptyList(),
    /** Directory members hidden by the user (user hashes). */
    val directoryHidden: List<String> = emptyList(),
    /** Spammers the user reported (user hashes), shared only with [sharedSpamList]. */
    val spamReports: List<String> = emptyList(),
    /** Named add presets for ed2k links: category (and its folder), priority, paused, in order (CF-35). */
    val addPresets: List<AddPreset> = emptyList(),
    // ---- Notifications (step 8) ----
    val notifyFinished: Boolean = true,
    val notifyHighIdLost: Boolean = true,
    val notifyServerLost: Boolean = false,
    val notifyDiskLow: Boolean = true,
    /** Every eMule socket on the VPN's address; eMule stops when the VPN goes down. */
    val vpnOnly: Boolean = false,
    /** VPN interface to use (tun0, wg0…); empty = the active VPN, whatever its name. */
    val vpnInterface: String = "",
    /** VPN port forwarding (assistant): 0 none, 1 NAT-PMP (Proton…), 2 fixed port (AirVPN…). */
    val vpnForward: Int = 0,
    val vpnGateway: String = "10.2.0.1",
    val vpnFixedTcp: Int = 0,
    val vpnFixedUdp: Int = 0,
    /** CX-60: the network that gets the VPN's forwarded port (index of VpnPortFor: eMule, BitTorrent, I2P). */
    val vpnForwardFor: Int = 0,
    // ---- Between Partage P2P apps (step 9) ----
    /** Reach other Partage P2P users over IPv6 (no CGNAT there). */
    val linkIpv6: Boolean = true,
    /** UDP hole punching between two low ID Partage P2P users. */
    val linkNatTraversal: Boolean = true,
    /** UDP port of the NAT traversal; 0 = TCP port + 3. */
    val linkNatPort: Int = 0,
    /** STUN servers ("host:port"); empty = the built-in ones. */
    val stunServers: List<String> = emptyList(),
    // ---- Kad (step 5) ----
    /** Publish our files in Kad: keywords, sources, notes. */
    val kadPublish: Boolean = true,
    /** Be the buddy of a firewalled client when we are open. */
    val kadServeBuddy: Boolean = true,
    /** Kad answers kept per search (0 = all). */
    val kadMaxResults: Int = 0,
    val kadParallel: Int = 5,
    /** Contacts of one /24 per bucket of the Kad table (eMule: 2). */
    val kadPerSubnet: Int = 2,
    val kadNodesUrls: List<String> = fr.lillite.partage.ed2k.Ed2kEngine.DEFAULT_NODES_URLS,
    /**
     * RS-74: rotating keyword searches on Kad for the live feed (one every 20 s at most). Off by
     * default: the bench of PR 220 measured +7 % of distinct files over the server harvest alone,
     * under the 10 % gate (to turn back on once a bench shows 10 %).
     */
    val kadHarvest: Boolean = false,
    /** RS-76: gentle searches on the servers for the live feed (one a minute at most, stopped at the first refusal). */
    val serverHarvest: Boolean = true,
    /** RS-74, RS-76: the harvest goes on on mobile data too (full power by default, RS-55). */
    val harvestMobile: Boolean = true,
    /**
     * RS-139: harvest words also from the DHT index, the Flux and the works searched, the productive ones sooner.
     * Off by default: the lot19b bench of 31 Dec. measured 3 % more files with RS-139 and RS-140, under the 10 % the cahier asks.
     */
    val harvestVariedWords: Boolean = false,
    /** RS-140: the UDP harvest asks each server its own word (each server still gets one search every 3 min at most); off by default, as above. */
    val harvestServerRound: Boolean = false,
    /**
     * RS-146: a TCP harvest word whose server has more answers asks for its next pages (4 at most) at
     * the same pace, instead of a new word. Off by default: the lot19d bench of 1 Jan. measured under 1 %
     * more files (6 063 against 6 050), under the 10 % the cahier asks.
     */
    val harvestServerMore: Boolean = false,
    /**
     * RS-168: one harvest word in three from the language table (35 languages, each in turn), at the same
     * pace. On until the lot20 bench decides (RS-171).
     */
    val harvestLanguageTour: Boolean = true,
    /** RS-169: the frequent words of a language over 40 % of the user's answers weigh less. On until the lot20 bench decides (RS-171). */
    val harvestLanguageBrake: Boolean = true,
    /** RS-149: the servers the harvest may ask (« host:port »); empty = every server. */
    val harvestServers: List<String> = emptyList(),
    /** Default nodes.dat addresses already offered to this install (see [withSources]). */
    val offeredNodesUrls: List<String> = emptyList(),
    /** ED-17: keep every keyword answer for offline searches (local index). */
    val localIndex: Boolean = true,
    // ---- Downloads and sources (step 6) ----
    /** Downloads running at once (0 = all); the others wait in the queue. */
    val maxActiveDownloads: Int = 0,
    val addPaused: Boolean = false,
    val startNextInCategory: Boolean = true,
    /** eMule's automatic priority (high when rare, low when common) for new downloads. */
    val autoPriority: Boolean = true,
    val firstLastFirst: Boolean = true,
    /** Intelligent Chunk Selection (eMule mods): parts finished one by one, rare ones first. */
    val ics: Boolean = true,
    /** A4AF: 0 automatic, 1 to the rarest file, 2 manual. */
    val a4afMode: Int = 0,
    /** Sources per file and in all (0 = no limit: a rare file never loses a source). */
    val maxSourcesPerFile: Int = 0,
    val maxSourcesTotal: Int = 0,
    val autoHardLimit: Boolean = true,
    val sourceExchange: Boolean = true,
    val lanSources: Boolean = false,
    /** Dropping of useless sources: minutes without a needed part (0 = never), full queue, rank. */
    val dropNoNeededMinutes: Int = 0,
    val dropFullQueue: Boolean = false,
    val dropRankAbove: Int = 0,
    /** Source saver: sources kept between two runs. */
    val saveSources: Boolean = true,
    val savedSourcesPerFile: Int = 5_000,
    /** Copy finished files to this SAF folder too (empty = they stay in Téléchargements/eMule). */
    val finishedFolder: String = "",
    // ---- Rates (step 10) ----
    /** Limits while roaming abroad, KiB/s (0 = none). */
    val uploadLimitRoaming: Int = 5,
    val downloadLimitRoaming: Int = 100,
    /** Alternative rates: a share of the normal limits, toggled from the notification. */
    val altRates: Boolean = false,
    val altPercent: Int = 50,
    // ---- Mobile data and battery (step 10) ----
    /** eMule pauses past this much mobile data in a month, MiB (0 = no quota). */
    val mobileQuotaMb: Int = 0,
    /** Pause eMule while the phone is hot (Android's thermal state, severe and above). */
    val heatPause: Boolean = true,
    // ---- Files and storage (step 10) ----
    /** Reserve the whole size on disk when a download is added. */
    val reserveSpace: Boolean = false,
    /** Downloads pause below this free space, MiB. */
    val minFreeMb: Int = 2_048,
    /** .part.met saved this often, minutes (with a .bak copy). */
    val partMetMinutes: Int = 5,
    // ---- Advanced (step 10, expert only) ----
    val diskBufferMb: Int = 32,
    /** Largest UDP packet (NAT traversal), bytes. */
    val udpPacketSize: Int = 1_300,
    val serverSourcesMinutes: Int = 20,
    val clientSourcesMinutes: Int = 40,
    /** Name and mod other clients see. */
    val nickname: String = "Partage P2P",
    /** Anti-leech mods ban "Partage P2P" (ModName): older saved values are shown as ModName.DEFAULT. */
    val modShown: String = fr.lillite.partage.ed2k.ModName.DEFAULT,
    // ---- Profile and display (step 10, ED-78) ----
    /** Last profile applied (EmuleProfile name). */
    val profile: String = "MAX_SPEED",
    /**
     * EM-1: the profile is chosen by the app for this phone and this network (EmuleAuto). Turns
     * off by itself as soon as the user picks a profile or changes a setting a profile sets.
     */
    val profileAuto: Boolean = true,
    /** EM-4: whether an install from before EM-1 was looked at once (factory values → automatic). */
    val profileAutoChecked: Boolean = false,
    /** Expert mode: every setting; simple mode shows the lines marked (simple) in the specification. */
    val expert: Boolean = false,
    /** 1 once the limits of 9 Dec. 2026 were lifted (see [unlimited]). */
    val limitsRev: Int = 0,
) {
    /**
     * The maintainer's rule (9 Dec. 2026): no setting may make the user miss a file or a source. Settings
     * saved before it get no source, search or drop limits, and at least the new connection
     * values; later choices of the user are kept (limitsRev = 1).
     */
    fun unlimited(): EmuleSettings = (if (limitsRev >= 1) this else copy(
        maxSourcesPerFile = 0, maxSourcesTotal = 0, kadMaxResults = 0,
        dropNoNeededMinutes = 0, dropFullQueue = false, dropRankAbove = 0,
        savedSourcesPerFile = maxOf(savedSourcesPerFile, 500),
        maxConnections = maxOf(maxConnections, 2_000), newConnectionsPer5s = maxOf(newConnectionsPer5s, 100), halfOpen = maxOf(halfOpen, 100),
        limitsRev = 1,
    )).let { e ->
        // limitsRev 2 (maintainer's rule, 9 Dec. 2026: everything at full by default): values still at the
        // old cautious defaults move to the new ones; a value the user chose stays.
        if (e.limitsRev >= 2) e else e.copy(
            onMobile = true, uploadOnMobile = true,
            uploadLimitMobile = if (e.uploadLimitMobile == 50) 0 else e.uploadLimitMobile,
            mobileQuotaMb = if (e.mobileQuotaMb == 5_120) 0 else e.mobileQuotaMb,
            secondaryMobile = if (e.secondaryMobile == 0) 3 else e.secondaryMobile, crossLimits = false, hashOnlyCharging = false,
            savedSourcesPerFile = if (e.savedSourcesPerFile == 500) 5_000 else e.savedSourcesPerFile,
            limitsRev = 2,
        )
    }

    /**
     * Lists of server and nodes.dat addresses with what a new version adds (once: an address
     * the user removed later stays removed) and the retired nodes.dat addresses taken out.
     */
    fun withSources(): EmuleSettings {
        val lists = fr.lillite.partage.ed2k.ServerList.DEFAULT_URLS
        val nodes = fr.lillite.partage.ed2k.Ed2kEngine.DEFAULT_NODES_URLS
        if (offeredListUrls == lists && offeredNodesUrls == nodes &&
            kadNodesUrls.none { it in fr.lillite.partage.ed2k.Ed2kEngine.RETIRED_NODES_URLS }) return this
        return copy(
            listUrls = fr.lillite.partage.ed2k.ServerList.withNewDefaults(listUrls, offeredListUrls),
            kadNodesUrls = fr.lillite.partage.ed2k.Ed2kEngine.withNewNodesDefaults(kadNodesUrls, offeredNodesUrls),
            offeredListUrls = (offeredListUrls + lists).distinct(),
            offeredNodesUrls = (offeredNodesUrls + nodes).distinct(),
        )
    }

    /** eMule may run on mobile data (« Réseau utilisé » and « eMule en données mobiles »). */
    fun runsOnMobile(): Boolean = networkMode == 2 || (networkMode == 0 && onMobile)
}

@Serializable
data class UserSettings(
    val wifiOnly: Boolean = false,
    val poorLink: Boolean = false,
    /** "system", "light" or "dark". */
    val theme: String = "system",
    /** Material You colours from the wallpaper (Android 12 and later). */
    val dynamicColor: Boolean = true,
    /** Text size, interface scale, compact mode, accent colour and the rest of Réglages › Apparence (cahier AF). */
    val display: DisplaySettings = DisplaySettings(),
    /** Dark web pages, forced zoom, text size and the exceptions per site (AF-31 to AF-34, Apparence › Pages web). */
    val webPages: WebPageSettings = WebPageSettings(),
    /**
     * Keep the processor (and Wi-Fi) awake while something transfers, screen off. Off: Android may
     * put the phone to sleep and transfers slow down or stop until it wakes, but the battery lasts longer.
     */
    val keepAwake: Boolean = true,
    /**
     * PF-I1: limit of the processor. By default automatic: nothing while the phone is cold, gentle
     * steps when Android reports heat. Laid over the other settings, never written into them.
     */
    val cpuLimit: fr.lillite.partage.core.cpu.CpuLimitSettings = fr.lillite.partage.core.cpu.CpuLimitSettings(),
    /** Lock screen: messages and file names hidden in notifications (CF-71). */
    val privateLockScreen: Boolean = false,
    /** App lock (CF-78): « OFF », « APP » or « MESSAGES » (LockMode); off by default. */
    val appLock: String = "OFF",
    /** Seconds away before the lock is asked again (0: each time). */
    val appLockDelayS: Int = 30,
    /** Protected screen (CF-79): 0 off, 1 preview hidden in the recent apps, 2 screenshots blocked too. */
    val secureScreen: Int = 0,
    /** Private data written encrypted with the Keystore's key (CF-80): conversations, friends, histories, wishes. */
    val encryptPrivate: Boolean = true,
    /** One kill switch (CF-83): VPN down, BitTorrent, eMule and the sites' search stop together. Off: only for VPN users. */
    val vpnKillSwitch: Boolean = false,
    // ---- Lot A: automation, backup (CF-63 to CF-68, CF-86 to CF-90) ----
    /** Profiles: named parts of the settings applied by the network rules and the « si… alors… » rules (CF-66, CF-86). */
    val profiles: List<fr.lillite.partage.core.automation.SettingsProfile> = emptyList(),
    /** A profile per known Wi-Fi, public Wi-Fi, mobile data (CF-66). Empty: nothing changes by itself. */
    val networkRules: List<fr.lillite.partage.core.automation.NetworkRule> = emptyList(),
    /** « Si… alors… » rules (CF-86). */
    val autoRules: List<fr.lillite.partage.core.automation.AutoRule> = emptyList(),
    /** Stop the app when everything is done (CF-88): 0 never, 1 every download finished, 2 finished and ratio reached. */
    val stopWhenDone: Int = 0,
    val stopRatio: Float = 2f,
    /** Scheduled backup (CF-64): every 1 (daily) or 7 (weekly) days, 0 off; into [backupFolder] (a folder chosen in Android's picker), keeping the [backupKeep] newest. */
    val backupEveryDays: Int = 0,
    val backupFolder: String = "",
    val backupKeep: Int = 5,
    val lastBackupAt: Long = 0,
    /** Tasker / Automate commands (CF-87), off by default; each command must carry the code shown in the settings. */
    val externalCommands: Boolean = false,
    /** Other Partage P2P driven from this one (CF-89): name and address of their web interface. */
    val remoteDevices: List<RemoteDevice> = emptyList(),
    /** Pause every transfer while the phone is not charging. */
    val chargingOnly: Boolean = false,
    /** Pause every transfer below this battery level when not charging; 0 (« Jamais », the default) turns the rule off. */
    val lowBatteryPercent: Int = 0,
    /** RS-99, RS-111: an import of a list stops leaving at least this many GB free (or [importFreePercent] % of the storage, whichever is bigger). */
    val importMinFreeGb: Int = 1,
    /** RS-99, RS-111: an import of a list stops leaving at least this share of the storage free. */
    val importFreePercent: Int = 5,
    /** RS-103: the lists of the catalogue imported once are looked at again every this many days, on Wi-Fi and charging (never when 0). */
    val listUpdateDays: Int = 30,
    /** RS-109: torrents the index keeps, beyond 5 millions too, within the free space (0: the automatic size of RS-70). */
    val indexMaxTorrents: Int = 0,
    /**
     * RS-104: imported torrents enriched each day (their metadata, their sources), on Wi-Fi only;
     * 0: never. Each one asked shows the phone's address as interested in it, hence the cap.
     */
    val enrichPerDay: Int = 20_000,
    /** RS-101: Internet Archive harvested day after day (on Wi-Fi and charging only), on by default like the other sources. */
    val archiveHarvest: Boolean = true,
    /** RS-101: the Internet Archive collections harvested. */
    val archiveCollections: List<String> = fr.lillite.partage.core.index.ArchiveHarvest.DEFAULT_COLLECTIONS,
    /** RS-102: the user's own instance, once set, gives its new torrents every day (Wi-Fi and charging). */
    val instanceDaily: Boolean = true,
    /** Ask the box to let incoming IPv6 connections through to our ports (UPnP IGD 2, PCP). */
    val ipv6Firewall: Boolean = true,
    /** TM-11: eMule and BitTorrent open their TCP port through the operator when no box can (mobile data, two boxes). */
    val openWithoutBox: Boolean = true,
    /** VT-T15: BitTorrent downloads through the Wi-Fi and the mobile data at the same time. Off: it uses the mobile plan. */
    val wifiAndMobile: Boolean = false,
    /** VT-T15: mobile data [wifiAndMobile] may use in a day, in GB; 0: no limit. */
    val mobileBesideDayGo: Int = 5,
    /** VT-T15: mobile data [wifiAndMobile] may use in a month, in GB; 0: no limit. */
    val mobileBesideMonthGo: Int = 50,
    /** CX-59: « Tester mes ports » runs by itself once per network (2 min after arriving, at most once an hour). */
    val autoPortTest: Boolean = true,
    /** Start the transfer service when the phone boots: transfers go on after a restart. */
    val startOnBoot: Boolean = true,
    /** Remote control page for a computer on the same network. */
    val webUi: Boolean = false,
    val webUiPort: Int = 8080,
    val webUiPassword: String = "",
    /** Guest account of the web interface: read only (empty: none). */
    val webUiGuestPassword: String = "",
    /** Web interface (CF-84): one-time code of an authenticator app asked after the password (secret kept sealed). */
    val webUiTotp: Boolean = false,
    /** Web interface (CF-84): a notification on the phone at each sign-in, and after failed attempts. */
    val webUiLoginAlert: Boolean = true,
    /** LE-3: HTTPS on the web interface's port (certificate made in the Keystore, or imported); off: HTTP as before. */
    val webUiHttps: Boolean = false,
    /** LE-4: with HTTPS, a browser that comes in plain HTTP is sent to HTTPS on the same port. */
    val webUiHttpsRedirect: Boolean = true,
    /** LE-6: the networks allowed to reach the web interface (CIDR, one per line); others are cut before anything is read. */
    val webUiAllowed: String = WEB_UI_LOCAL_NETWORKS,
    /** LE-7: networks signed in without a password, read and write but never the administration (empty: none). */
    val webUiTrusted: String = "",
    /**
     * LE-6: names the browser or client may use besides IP addresses, localhost and « .local », one per
     * line, « *.lan » for a whole suffix; by default the private suffixes of home networks and Tailscale.
     */
    val webUiHosts: String = WEB_UI_HOST_NAMES,
    /** LE-12: the web interface announced on the local network (mDNS « Partage P2P »). */
    val webUiMdns: Boolean = true,
    /** LE-14: the qBittorrent-compatible API under /api/v2 (Sonarr, Radarr, nzb360, LunaSea…). */
    val webUiQbtApi: Boolean = true,
    // ---- LE-46..LE-51: notifications by Telegram and e-mail, all off until the user sets one up ----
    /** LE-46: what is told (NotifyKind keys): all kinds, but nothing is sent before a channel is on. */
    val remoteNotifyKinds: Set<String> = REMOTE_NOTIFY_KINDS,
    /** LE-51: torrent names in the messages (off: only « Téléchargement terminé »). */
    val remoteNotifyNames: Boolean = false,
    /** LE-46: free space (MiB) under which « disque presque plein » is told. */
    val remoteNotifyDiskMiB: Int = 1024,
    /** LE-47: Telegram on; the bot token is sealed apart (notify-secrets.bin), never here. */
    val telegramOn: Boolean = false,
    /** LE-47: the conversation the bot writes to and obeys (0 = none chosen). */
    val telegramChat: Long = 0,
    /** LE-48: the bot's commands (/liste, /pause…), only from [telegramChat]. */
    val telegramCommands: Boolean = false,
    /** LE-49: e-mail on; the application password is sealed apart. */
    val mailOn: Boolean = false,
    val smtpHost: String = "",
    val smtpPort: Int = 587,
    /** LE-49: TLS from the first byte (465); false = STARTTLS (587). */
    val smtpTls: Boolean = false,
    val smtpUser: String = "",
    val mailFrom: String = "",
    /** One address, or several separated by commas. */
    val mailTo: String = "",
    /** Every BitTorrent engine setting; null until first launch picks the profile that suits the phone. */
    val bt: BtSettings? = null,
    val bittorrent: Boolean = true,
    val ed2k: Boolean = true,
    val kad: Boolean = true,
    val emule: EmuleSettings = EmuleSettings(),
    val internetArchive: Boolean = true,
    /**
     * DG-31: how the Flux reads the sites of its « En direct » sources (public sites, PeerTube,
     * Internet Archive, and account sites when turned on): « continu » in the background too, at
     * a polite rhythm; « ecran » only while the live screen is open; « coupe » never.
     */
    val fluxLiveMode: String = "continu",
    /** DG-31: minutes between two readings of one site in the background (never below the site's own rhythm: 15 min public, 30 min with account). */
    val fluxLiveMinutes: Int = 15,
    /**
     * RS-43: the Flux's public torrents get their sources counted as the search's results are (same
     * pace, same trackers, the DHT part with countSearchSourcesDht), and those a feed gives as a
     * magnet only get their size and files from peers (BEP 9). Never a private torrent. On: its
     * bench (rs43, 24 Dec.) took the complete entries from 0 % to 36 % (median of two rounds).
     */
    val fluxEnrich: Boolean = true,
    /** PeerTube videos through Sepia Search (the shared index of PeerTube servers), downloaded by their torrent. */
    val peertube: Boolean = true,
    val indexers: List<Indexer> = emptyList(),
    /** Built-in public catalogues the user switched off, by name. */
    val disabledSources: Set<String> = emptySet(),
    /** Where BitTorrent downloads go by default; empty: the phone's public Download folder. */
    val btFolder: String = "",
    /**
     * Where eMule downloads go; empty: Download/eMule. eMule shares everything in its folder, so it
     * gets its own sub-folder: the rest of Download is not shared.
     */
    val emuleFolder: String = "",
    /** Folders the browser shows first (absolute paths). */
    val favoriteFolders: List<String> = emptyList(),
    val recentFolders: List<String> = emptyList(),
    /** Detailed log: every libtorrent alert and HTTP request too (bigger files). */
    val detailedLog: Boolean = false,
    /** Parts ticked in the diagnostic file, by id (JD-9); every part by default. */
    val diagnosticParts: Set<String> = fr.lillite.partage.core.DiagnosticFile.DEFAULT_IDS,
    /** The diagnostic file goes through the report cleaner: IP, names, hashes, nicknames, messages, folders (JD-10). */
    val diagnosticClean: Boolean = true,
    /** The diagnostic file is saved and shared compressed, .txt.gz (JD-12). */
    val diagnosticGzip: Boolean = false,
    /** Period of the diagnostic file, by id (JD-34, JD-41): « tout », « heure », « jour » or « lancement »; a precise period is not kept. */
    val diagnosticPeriod: String = "tout",
    /** The diagnostic file is split in pieces of at most this many bytes (JD-42); 0 = never split. */
    val diagnosticSplit: Long = fr.lillite.partage.core.DiagnosticFile.SPLIT_DEFAULT,
    // ---- Search (eMule step 7) ----
    /** Network selector of the search screen (Tout = both), remembered between searches. */
    val searchEmule: Boolean = true,
    val searchBittorrent: Boolean = true,
    /** LD-41: the search sites on I2P (« .i2p » addresses) are asked, through the I2P router. */
    val searchI2p: Boolean = true,
    /**
     * LD-41: HTTP proxy of the I2P router for the « .i2p » sites, « hôte:port »; empty = automatic
     * (the built-in router, or port 4444 of the I2P app given as BitTorrent's I2P proxy).
     */
    val i2pHttpProxy: String = "",
    /** eMule search: "all" (server, global, Kad), "server", "global" or "kad". */
    val emuleSearchMode: String = "all",
    /** Results whose name holds one of these words are never shown (ED-25). */
    val blockedWords: List<String> = emptyList(),
    /** Hide fakes and suspects instead of showing them in red. */
    val hideFakes: Boolean = false,
    /** The open search keeps asking its sources for files published since, at a careful rhythm. */
    val liveSearch: Boolean = true,
    /** RS-26, RS-27: the public BitTorrent results without sources get theirs from the public trackers (the DHT below). */
    val countSearchSources: Boolean = true,
    /** RS-26: the results no public tracker knows are also asked to the DHT (off: +1 point at the bench). */
    val countSearchSourcesDht: Boolean = false,
    /** Each result shows the sites and networks that gave it (« Trouvé sur »). */
    val showOrigins: Boolean = true,
    /** The searches typed are not kept (history off); what was kept stays until cleared. */
    val searchHistoryOff: Boolean = false,
    /** OA-33: the universal search keeps no recent searches; what was kept stays until cleared. */
    val findRecentOff: Boolean = false,
    /** OA-71: the pages and settings opened last are not kept; what was kept stays until cleared. */
    val openedPagesOff: Boolean = false,
    /** Media databases (works search) the user switched off; the others are asked when they have their key. */
    val mediaDbsOff: Set<String> = emptySet(),
    /** IMDb's own files, kept on the phone: an option, off by default, fetched on Wi-Fi only. */
    val imdbFiles: Boolean = false,
    /**
     * Titles of a work searched together by « Chercher les fichiers », the chosen one included (OE-7,
     * OE-42): each source is asked them one after the other; private trackers 3 at most.
     */
    val workTitles: Int = 12,
    /**
     * Titles of a work sent to each site with an account (private trackers, OE-45), the main one
     * included: 1 to 6. The next title only when the ones before found nothing, 5 s apart at least.
     */
    val carefulTitles: Int = 3,
    /** Further requests each public source gets at one push of « Chercher encore plus » (RS-196): 1 to 10; none for the sites with an account. */
    val furtherQueries: Int = 3,
    /** IMDb's titles in every language (OE-25): an option, off by default, needs IMDb's files, Wi-Fi only. */
    val imdbAkas: Boolean = false,
    /** The anime offline database (OE-36): an option, off by default, fetched on Wi-Fi only. */
    val animeOffline: Boolean = false,
    /**
     * OE-49: languages a work's titles are ticked in by default on its card, in order (language keys
     * of [fr.lillite.partage.core.TitleLanguages]); empty = every language, as before.
     */
    val workLanguages: List<String> = emptyList(),
    /** OE-53: the « Exacte » chip is on when the search screen opens (off by default: a choice at each search). */
    val exactDefault: Boolean = false,
    /** OE-54, OE-55, OE-65: how exact (an [fr.lillite.partage.core.ExactSearch.code]: mode, case, accents). */
    val exactKind: String = "PHRASE",
    /** Saved searches with an alert are checked this often, in hours. */
    val savedSearchHours: Int = 6,
    /** Order of the result list (CF-37): a [fr.lillite.partage.core.search.ResultSort] name. */
    val searchSort: String = "RELEVANCE",
    /** Results already here (shared, downloading, downloaded, deleted since) are hidden (CF-38). */
    val hideOwned: Boolean = false,
    /** Wishes and followed series are searched this often, in hours (CF-43, CF-44). */
    val wishHours: Int = 6,
    /** Search filters saved under a name (CF-40). */
    val savedFilters: List<fr.lillite.partage.wishes.SavedFilter> = emptyList(),
    /**
     * Start the networks as soon as the app is opened (screen shown), not only at the first
     * search or download. On by default: without it the Home screen stayed on
     * « démarrage en cours… » until the user did something.
     */
    val startOnOpen: Boolean = true,
    /**
     * BitTorrent and eMule start at the same time instead of one after the other (CX-15). On by
     * default; off brings back the old order, kept as a fallback.
     */
    val parallelStart: Boolean = true,
    // ---- Lot S (socle) ----
    /** A magnet or ed2k link copied elsewhere is offered when the app comes back (CF-31). */
    val clipboardLinks: Boolean = true,
    /** Tab shown when the app opens (CF-57): one of [Tabs.ALL]. The Accueil since the cahier OA (OA-12). */
    val startTab: String = "home",
    /** Order of the bottom tabs (CF-57); missing ones are added at the end. */
    val tabOrder: List<String> = Tabs.ALL,
    /**
     * 1 once [tabOrder] went through [Tabs.migrate] (the « Flux » page and « Plus »), 2 once through
     * [Tabs.organize] (cahier OA), each done once only.
     */
    val barVersion: Int = 0,
    /** OA-10: how many pages of [tabOrder] the bottom bar shows (1 to [Tabs.BAR]) before « Plus ». */
    val barSize: Int = Tabs.DEFAULT_BAR,
    /** OA-15: on a wide screen, the side rail shows every page instead of the bar's pages and « Plus ». */
    val railAll: Boolean = false,
    /**
     * OA-41: every setting is shown (« Tous ») ; otherwise only the essential ones, the others folded
     * under « Afficher les N réglages avancés » (a changed one always shown). Off for a new
     * installation, on for the phones that had the app before ([levelsVersion]).
     */
    val allSettings: Boolean = false,
    /** OA-41: 1 once [allSettings] was set for a phone that had the app before the levels, done once only. */
    val levelsVersion: Int = 0,
    /** The first-launch assistant was completed or skipped (CF-55). */
    val onboardingDone: Boolean = false,
    /** EM-25: the « eMule files sometimes start slowly » bubble was shown (once, at the first eMule download). */
    val emuleFirstDownloadTip: Boolean = false,
    /** Titles of the « Nouveautés » sections already shown (CF-60). */
    val newsSeen: List<String> = emptyList(),
    /** OA-76: the guided tours already shown (the one of the reorganisation: « oa »). */
    val tourSeen: Set<String> = emptySet(),
    // ---- Lot N (notifications et Android) ----
    /** One notification per running download, with progress, Pause and Open (CF-32). */
    val transferNotifications: Boolean = true,
    /** Android 16 and later: downloads as live updates in the status bar and on the lock screen (CF-69). */
    val liveUpdates: Boolean = true,
    /** Quiet hours (CF-70): notifications silent between [quietFrom] and [quietTo] (minutes of the day), a summary after. */
    val quietHours: Boolean = false,
    val quietFrom: Int = 23 * 60,
    val quietTo: Int = 7 * 60,
    /** Look for a new version on GitHub once a day (mise à jour intégrée). Sends nothing about the user. */
    val autoUpdateCheck: Boolean = true,
    /** Offer test versions (pre-releases) too. Off on a new installation of a final version (RL-36, [freshSettings]). */
    val preReleases: Boolean = true,
    /** RL-36: a final version installed before it is published still gets the next test versions, until the first stable one is out. */
    val testVersionsUntilStable: Boolean = false,
    /** Download a new version as soon as it is found (installation still asks, unless Android allows it silently). */
    val autoDownloadUpdate: Boolean = true,
    /** What happens to finished files (lot F). */
    val files: FilesSettings = FilesSettings(),
    /** The built-in player (cahier LG, Réglages › Lecteur), shared by BitTorrent, eMule and « Mes fichiers ». */
    val player: fr.lillite.partage.core.media.PlayerSettings = fr.lillite.partage.core.media.PlayerSettings(),
    /** The BitTorrent tab: list layout, units, notifications (lot 1a, LA-4, LA-14 to LA-21). */
    val btTab: BtTabSettings = BtTabSettings(),
    /**
     * 1 once the defaults of 9 Dec. 2026 (« tout à fond ») were applied to settings saved before
     * ([maxed]); 2 once the DHT routers added that day were given to them.
     */
    val defaultsRev: Int = 0,
    /** RS-41: the sources « Chercher partout » turned on, that were off before (to put back when it goes off). */
    val everywhereBefore: Set<String> = emptySet(),
    /** RS-41: a new install, whose BitTorrent settings are not made yet: « Chercher partout » is on once they are. */
    val everywherePending: Boolean = false,
) {
    /** Message texts kept out of notifications, widgets and shortcuts: discreet lock screen, or the app lock on (CF-78). */
    val discreetMessages: Boolean get() = privateLockScreen || appLock != "OFF"

    /**
     * The maintainer's rule (9 Dec. 2026): every default at its useful maximum, nothing for the user to touch.
     * Settings saved before it move to the new values where they still hold the old defaults.
     */
    fun maxed(): UserSettings {
        val s = if (defaultsRev >= 1) this else copy(
            lowBatteryPercent = if (lowBatteryPercent == 15) 0 else lowBatteryPercent,
            startOnBoot = true,
            // only the values still at the former MAX_SPEED preset move: a field the user set stays
            bt = bt?.let { b -> if (b.profile == BtProfile.MAX_SPEED) b.movedToProfile(BtProfile.MAX_SPEED, BtSettings.MAX_SPEED_BEFORE_DEC_2026) else b },
            defaultsRev = 1,
        )
        if (s.defaultsRev >= 2) return s
        // the new DHT routers join the saved list (the ones the user removed stay removed)
        return s.copy(
            bt = s.bt?.let { b -> b.copy(dhtBootstrapNodes = b.dhtBootstrapNodes + BtSettings.DHT_ROUTERS_ADDED_DEC_2026.filter { it !in b.dhtBootstrapNodes }) },
            defaultsRev = 2,
        )
    }
}

/** Settings read back from storage, moved once to the defaults of 9 Dec. 2026 (« tout à fond »). */
fun migrate(s: UserSettings): UserSettings = s.copy(emule = s.emule.unlimited().withSources()).maxed()
    // the « Flux » page and the « Plus » button: the saved order is moved once (cahier BB)
    .let { if (it.barVersion < 1) it.copy(tabOrder = Tabs.migrate(it.tabOrder), barVersion = 1) else it }
    // cahier OA: Recherche on the Accueil, four pages in the bar, a bar the user chose kept as it is
    // (a saved order already went through the cahier BB; new settings have never had a bar of five)
    .let { if (it.barVersion < 2) Tabs.organize(it, saved = s.barVersion >= 1 || Tabs.order(s.tabOrder) != Tabs.ALL) else it }
    // AF-27: display values out of range (hand-edited or imported file) brought back in range
    .let { with(Display) { it.copy(display = it.display.normalized(), webPages = WebPages.normalized(it.webPages)) } }
    // OA-41: settings saved before the levels keep every setting in sight (nothing visible goes away)
    .let { if (it.levelsVersion < 1) it.copy(allSettings = true, levelsVersion = 1) else it }

/**
 * OA-41: the settings of a new installation (no saved file): the essential settings only.
 * RL-36: with a final version (« 1.0.0+build.N », no « -alpha »), stable versions only; whoever
 * already has the app, or installs a test version, keeps the test versions.
 */
fun freshSettings(finalVersion: Boolean = '-' !in BuildConfig.VERSION_NAME): UserSettings =
    UserSettings(levelsVersion = 1, everywherePending = true, preReleases = !finalVersion, testVersionsUntilStable = finalVersion)

/** Finished files (lot F): names, tidying, archives, trash, safety checks. */
@Serializable
data class FilesSettings(
    /** CF-49: dots and underscores become spaces, site adverts go away. */
    val cleanNames: Boolean = true,
    /** CF-49: the user's own replacements, after the built-in ones. */
    val nameRules: List<NameRule> = emptyList(),
    /** CF-50: films, series and music go to their folders (Kodi, Plex and Jellyfin layouts). */
    val organize: Boolean = true,
    val moviesFolder: String = "Films",
    val seriesFolder: String = "Séries",
    val musicFolder: String = "Musique",
    /** CF-34: archives are unpacked next to themselves (kept: they are still shared). */
    val extract: Boolean = true,
    /** Delete the archive once unpacked (it is then no longer shared); a torrent's archive follows the next two. */
    val deleteArchive: Boolean = false,
    /** CF-91: the archive of a public torrent once unpacked; null: as [deleteArchive], waiting for its torrent. */
    val archivePublic: ArchiveAfter? = null,
    /** CF-91: the archive of a private torrent once unpacked; sharing goes on by default (ratio). */
    val archivePrivate: ArchiveAfter = ArchiveAfter.WITH_TORRENT,
    /** CF-47: days a deleted file stays in the trash (0: deleted at once, after the « Annuler » delay). */
    val trashDays: Int = 7,
    /** CF-52: warn before opening a program, a script or a disguised file. */
    val warnDangerous: Boolean = true,
    /** CF-52: VirusTotal check by fingerprint (the user's key; off by default: it talks to an outside service). */
    val virusTotal: Boolean = false,
    /** Check every finished program or archive automatically (otherwise: on demand). */
    val virusTotalAuto: Boolean = true,
) {
    /** CF-91: for the archive of a torrent ([private] or not), or of no torrent at all (null: eMule). */
    fun archiveAfter(private: Boolean?): ArchiveAfter = when (private) {
        true -> archivePrivate
        false -> archivePublic ?: if (deleteArchive) ArchiveAfter.WITH_TORRENT else ArchiveAfter.KEEP
        null -> if (deleteArchive) ArchiveAfter.DELETE else ArchiveAfter.KEEP
    }
}

/** CF-91: what becomes of an archive once unpacked. */
@Serializable
enum class ArchiveAfter {
    /** Deleted at once: its torrent can no longer be shared in full. */
    DELETE,

    /** Kept, so shared, while its torrent is in the list; deleted afterwards. */
    WITH_TORRENT,

    /** Never deleted by the app. */
    KEEP,
}

@Serializable
data class NameRule(val find: String, val replace: String = "", val regex: Boolean = false)

/**
 * The app's pages, by stable id (CF-57, BB-1 to BB-7, cahier OA). The first [UserSettings.barSize]
 * pages of the saved order (1 to [BAR]) are the bottom bar; the other pages sit behind the fixed
 * « Plus » button, except those the Accueil already opens ([ON_HOME], OA-25), which stay
 * choosable for the bar. Pages added later are appended at the end, so they land in « Plus ».
 */
// one object for every rule of the bar (order, size, Plus, Accueil, migrations): split, it would scatter them
@Suppress("TooManyFunctions")
object Tabs {
    const val HOME = "home"
    const val SEARCH = "search"
    const val FEED = "feed"
    const val TORRENTS = "torrents"
    const val EMULE = "emule"
    const val SETTINGS = "settings"
    /** « Mes fichiers » (lot F, CF-46). */
    const val FILES = "files"
    /** « Tous les transferts » of both networks (lot F, CF-45). */
    const val TRANSFERS = "transfers"
    /**
     * Every page, in the default order (OA-10): Accueil, Flux, BitTorrent, eMule in the bar,
     * the fifth place left free for the next network, then the pages outside the bar.
     */
    val ALL = listOf(HOME, FEED, TORRENTS, EMULE, SEARCH, SETTINGS, FILES, TRANSFERS)
    /** The default order from the « Flux » page (BB) to the cahier OA: five pages in the bar, Recherche second. */
    internal val BB_DEFAULT = listOf(HOME, SEARCH, FEED, TORRENTS, EMULE, SETTINGS, FILES, TRANSFERS)
    /** The default order before the « Flux » page and the « Plus » button. */
    private val OLD_DEFAULT = listOf(HOME, SEARCH, TORRENTS, EMULE, SETTINGS)
    /** The most pages the bottom bar shows before the « Plus » button. */
    const val BAR = 5
    /** OA-10: pages in the bar by default (the fifth place is kept for a future network). */
    const val DEFAULT_BAR = 4
    /**
     * OA-25: pages the Accueil opens by its own buttons and cards (« Recherche de fichiers »,
     * « Tous les transferts », « Mes fichiers »). Outside the bar they are not repeated in « Plus ».
     */
    val ON_HOME = setOf(SEARCH, FILES, TRANSFERS)
    fun label(id: String) = when (id) {
        HOME -> "Accueil"; SEARCH -> "Recherche"; FEED -> "Flux"; TORRENTS -> "Torrents"; EMULE -> "eMule"
        FILES -> "Mes fichiers"; TRANSFERS -> "Transferts"; else -> "Réglages"
    }

    /**
     * Lot L9: the page's name as shown (bar, rail, drawer, « Plus », Réglages), in the app's language.
     * [label] stays French: the journal and the tests read it.
     */
    fun labelRes(id: String): Int = when (id) {
        HOME -> R.string.ge_page_accueil
        SEARCH -> R.string.ge_page_recherche
        FEED -> R.string.ge_page_flux
        TORRENTS -> R.string.ge_page_torrents
        EMULE -> R.string.ge_page_emule
        FILES -> R.string.ge_page_mes_fichiers
        TRANSFERS -> R.string.ge_page_transferts
        else -> R.string.ge_page_reglages
    }

    /** The saved order, cleaned: unknown ids dropped, new pages appended (they land behind « Plus »). */
    fun order(saved: List<String>): List<String> = (saved.filter { it in ALL } + ALL).distinct()
    /** OA-10: a bar size read from the settings, kept between 1 and [BAR]. */
    fun size(saved: Int) = saved.coerceIn(1, BAR)
    /**
     * Run once on an order saved before the « Flux » page ([UserSettings.barVersion] 0): the
     * user's order is kept, the Flux page taking the place of « Réglages », which moves behind
     * « Plus » (cahier BB, barre par défaut). The old default order, never changed, becomes the
     * default of that time ([BB_DEFAULT]), which [organize] then moves on in its turn.
     */
    fun migrate(saved: List<String>): List<String> {
        val known = saved.filter { it in ALL }.distinct()
        return order(
            when {
                known == OLD_DEFAULT -> BB_DEFAULT
                FEED !in known && SETTINGS in known -> known.map { if (it == SETTINGS) FEED else it } + SETTINGS
                else -> known
            },
        )
    }
    /**
     * OA-11, OA-12, OA-8: run once ([UserSettings.barVersion] below 2). A bar left at the default
     * of the cahier BB becomes the new default (four pages, Recherche on the Accueil), and an
     * opening page left on Recherche becomes the Accueil. A bar the user chose is kept exactly:
     * same order, five pages, same opening page. [saved]: the settings come from storage (a bar
     * already shown), not from a first launch.
     */
    fun organize(s: UserSettings, saved: Boolean = true): UserSettings {
        val now = order(s.tabOrder)
        return when (now) {
            // the new default order: new settings keep the new bar; a bar saved in this order had five pages
            ALL -> if (saved) s.copy(barSize = BAR, barVersion = 2) else s.copy(barVersion = 2)

            BB_DEFAULT -> s.copy(tabOrder = ALL, barSize = DEFAULT_BAR, startTab = if (s.startTab == SEARCH) HOME else s.startTab, barVersion = 2)

            else -> s.copy(tabOrder = now, barSize = BAR, barVersion = 2)
        }
    }
    /** The pages of the bottom bar, in order. */
    fun bar(saved: List<String>, size: Int = DEFAULT_BAR) = order(saved).take(size(size))
    /** Every page outside the bar, in order: the « Plus » pages and those of the Accueil ([ON_HOME]). */
    fun outside(saved: List<String>, size: Int = DEFAULT_BAR) = order(saved).drop(size(size))
    /** The pages behind « Plus », in order (OA-25: not those the Accueil opens). */
    fun more(saved: List<String>, size: Int = DEFAULT_BAR) = outside(saved, size).filter { it !in ON_HOME }
    /** BB-1: the badge of « Plus », the sum of the badges of the pages it holds. */
    fun moreBadge(saved: List<String>, badge: (String) -> Int, size: Int = DEFAULT_BAR) =
        more(saved, size).sumOf { if (it == HOME) homeBadge(saved, badge, size) else badge(it) }
    /**
     * OA-14: the badge of the Accueil gains the badges of its pages ([ON_HOME]) that are outside
     * the bar, so a page that left both the bar and « Plus » still shows that something waits.
     */
    fun homeBadge(saved: List<String>, badge: (String) -> Int, size: Int = DEFAULT_BAR) =
        badge(HOME) + outside(saved, size).filter { it in ON_HOME }.sumOf(badge)
    /** OA-13: a page shown while it is neither in the bar nor in « Plus » (opened from the Accueil). */
    fun isAside(id: String, saved: List<String>, size: Int = DEFAULT_BAR) = id in ON_HOME && id in outside(saved, size)
    /**
     * OA-13, CF-57: where « Retour » leads from [tab], or null when it leaves the app. A page
     * shown [aside] goes back to the page it was opened from ([before]), else to the opening page,
     * else to the Accueil. Another page goes back to the opening page, except the Accueil when the
     * opening page is itself aside ([startAside]): it would bring the user back forever.
     */
    fun back(tab: String, before: String?, start: String, aside: Boolean, startAside: Boolean): String? = when {
        aside -> before?.takeIf { it != tab } ?: start.takeIf { it != tab && it in ALL && !startAside } ?: HOME
        tab != start && start in ALL && !(tab == HOME && startAside) -> start
        else -> null
    }
    /** BB-3: [order] with the page at [from] moved to [to]; unchanged when [to] is outside. */
    fun move(order: List<String>, from: Int, to: Int): List<String> =
        if (from !in order.indices || to !in order.indices) order else order.toMutableList().apply { add(to, removeAt(from)) }
    /** BB-7: from this width (dp, Material « medium » window), a side rail shows every page instead of the bar. */
    const val RAIL_WIDTH_DP = 600
    fun useRail(widthDp: Int) = widthDp >= RAIL_WIDTH_DP
    /**
     * GE-4: from this width (dp, Material « large » window), a permanent navigation drawer takes the
     * rail's place, with the same pages, « Plus » and the bar's order. Not from 840 dp: next to the
     * list and the detail side by side (GE-2), a 240 dp drawer would leave each pane too narrow.
     */
    const val DRAWER_WIDTH_DP = 1200
    fun useDrawer(widthDp: Int) = widthDp >= DRAWER_WIDTH_DP
}

/** User settings, stored as one JSON document in private app storage. */
class Prefs(context: Context) {
    private val prefs = context.getSharedPreferences("reglages", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    /**
     * DG-13: seals the secrets of the stored document (Keystore). Creating it never fails (the key
     * is made on first use): a Keystore failure shows up when sealing, and is reported then.
     */
    private val sealer: KeystoreSealer? = runCatching { KeystoreSealer("partage-reglages") }.getOrNull()
    /** Paths of the sealed secrets that did not open in this run (declared before [_settings]: load() sets it). */
    private val unopened = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    /** Sealed form already on disk of each plain secret: an unchanged secret is not sealed again at each write. */
    private val sealedOf = java.util.concurrent.ConcurrentHashMap<String, String>()
    @Volatile private var sealFailed = false
    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<UserSettings> = _settings.asStateFlow()

    /** Writes [s], keeping the settings this version does not know (written by a newer one). */
    private fun store(s: UserSettings, now: Boolean = false) {
        val encoded = json.encodeToString(UserSettings.serializer(), s)
        val old = prefs.getString("v1", null)
        val merged = keepUnknownKeys(old, encoded)
        val written = HashMap<String, String>()
        var out = sealer?.let { k ->
            fr.lillite.partage.core.SealedFields.seal(merged, { b -> k.seal(b) }, failed = ::sealFailure,
                known = { plain -> sealedOf[plain] }, done = { plain, sealed -> written[plain] = sealed })
        } ?: merged
        // A secret that did not open this time (Keystore not ready at boot) keeps its sealed value
        // on disk instead of being overwritten by the empty one in memory: never lost for a hiccup.
        if (unopened.isNotEmpty() && old != null) out = fr.lillite.partage.core.SealedFields.keepSealed(out, old, unopened)
        // PF-D6: on the writer thread the file is written at once (nothing waits for it there);
        // at load, on the main thread, Android writes it in the background as before. Before a
        // restore ends the process (CF-63/65), every write is finished on disk at once.
        prefs.edit(commit = now || commitWrites) { putString("v1", out) }
        // Only the secrets written now stay known: an old value is forgotten once replaced.
        sealedOf.keys.retainAll(written.keys)
        sealedOf.putAll(written)
    }

    private fun sealFailure(field: String) {
        if (sealFailed) return
        sealFailed = true
        fr.lillite.partage.core.Journal.anomaly("secret non scellé", field,
            "Le Keystore n'a pas pu sceller un secret des réglages ($field) : gardé en clair cette fois, scellé au prochain enregistrement réussi", keyPrivate = false)
    }

    private fun load(): UserSettings {
        val raw = prefs.getString("v1", null)
        val lost = ArrayList<String>()
        val saved = raw?.let(::opened)?.let { json.decodeKeepingTheRest(UserSettings.serializer(), it) { path -> lost += path } }
        if (raw != null && (saved == null || lost.isNotEmpty())) keepDamaged(raw, lost)
        // OA-41: a stored file that cannot be read is not a new installation (every setting stays in sight)
        val settings = migrate(saved ?: if (raw != null) UserSettings() else freshSettings())
        // The one-time moves to the new defaults are written back at once, so the stored file
        // (export, backup, settings shared between processes) holds what the app really uses.
        // Secrets still in clear (saved before DG-13) are sealed the same way.
        if (saved != null && (settings != saved || (sealer != null && raw != null && fr.lillite.partage.core.SealedFields.hasPlain(raw)))) store(settings)
        return settings
    }

    /** The document as it was, kept beside (never erased by the app) before the readable part is written over it. */
    private fun keepDamaged(raw: String, lost: List<String>) {
        // sealed whole: it may hold secrets written in clear by an old version
        val kept = runCatching { "scelle:" + java.util.Base64.getEncoder().encodeToString(sealer!!.seal(raw.toByteArray())) }.getOrDefault(raw)
        // the first damaged document is never written over by a later one
        prefs.edit { putString(if (prefs.contains("v1-abime")) "v1-abime-dernier" else "v1-abime", kept) }
        fr.lillite.partage.core.Journal.anomaly("réglages abîmés", "reglages",
            if (lost.isEmpty()) "Les réglages enregistrés ne se lisent plus : valeurs par défaut, l'ancien document est gardé"
            else "Réglage(s) illisible(s) remis à leur valeur par défaut (${lost.joinToString()}) : tous les autres sont gardés", keyPrivate = false)
    }

    /** The stored document with its sealed secrets opened (DG-13); plain values pass as they are. */
    private fun opened(raw: String): String {
        if (!raw.contains(fr.lillite.partage.core.SealedFields.PREFIX)) return raw
        val k = sealer
        return fr.lillite.partage.core.SealedFields.open(raw, { b -> k?.open(b) ?: error("Keystore indisponible") },
            opened = { plain, sealed -> sealedOf[plain] = sealed }) { field, path -> lostSecret(field, path) }
    }

    private fun lostSecret(field: String, path: String) {
        unopened += path
        fr.lillite.partage.core.Journal.anomaly("secret illisible", field,
        "Un secret des réglages ($field) ne s'ouvre pas : gardé scellé ; s'il ne revient pas au prochain lancement, le saisir de nouveau", keyPrivate = false)
    }

    /** Set before the process ends on purpose (restore, CF-63/65): writes are finished on disk at once. */
    @Volatile var commitWrites = false

    /**
     * Reads, changes and writes the settings as one step: two threads updating at once (the app
     * on its IO threads, the screen on the main one, rules, network changes, backups) each keep
     * the other's change instead of writing back a copy read before it.
     * BitTorrent and eMule also start on two threads (CX-15).
     */
    @Synchronized
    fun update(change: (UserSettings) -> UserSettings) {
        val before = _settings.value
        val next = change(before)
        _settings.value = next
        // PF-D6: encoding, Keystore sealing and writing leave the caller's thread (often the
        // screen's): one writer thread keeps them in the order of the changes.
        val write = {
            runCatching { store(next, now = true) }
                .onSuccess { lastWriteThread = Thread.currentThread().name }
                .onFailure {
                    fr.lillite.partage.core.Journal.anomaly("réglages non enregistrés", "reglages",
                        "Un changement de réglage n'a pas pu être enregistré (${it.message}) : il vaut jusqu'à la fermeture de l'appli", keyPrivate = false)
                }
        }
        // A restore is about to end the process (CF-63/65): the writes already queued, then this
        // one, are on disk before update returns, as before PF-D6.
        if (commitWrites) { flush(); write() } else writer.execute { write() }
        if (next != before) {
            runCatching { logChanges(before, next) }
            runCatching { onChange?.invoke(before, next) }
        }
    }

    /** PF-D6: the thread that writes the settings, one for all, in order. */
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "reglages-ecriture").apply { isDaemon = true } }

    /** Thread of the last write (PF-D6 test). */
    @Volatile var lastWriteThread: String? = null
        private set

    /** Waits until every change made so far is written (at most [maxMs], so a screen never freezes). */
    fun flush(maxMs: Long = 10_000) {
        runCatching { writer.submit { }.get(maxMs, java.util.concurrent.TimeUnit.MILLISECONDS) }
    }

    /** Called after each change (CF-68: the history of the settings). */
    @Volatile var onChange: ((UserSettings, UserSettings) -> Unit)? = null

    /** The settings as a JSON document (CF-67, CF-68, profiles, backup). */
    fun toJson(s: UserSettings): kotlinx.serialization.json.JsonObject =
        json.encodeToJsonElement(UserSettings.serializer(), s) as kotlinx.serialization.json.JsonObject

    /** A JSON document back to settings; what is missing takes its default value. */
    fun fromJson(o: kotlinx.serialization.json.JsonElement): UserSettings = json.decodeFromJsonElement(UserSettings.serializer(), o)

    /** Writes which settings changed to the log; the names, addresses and secrets of the user stay out of it. */
    private fun logChanges(a: UserSettings, b: UserSettings) {
        val defaults = fr.lillite.partage.core.automation.SettingsDiff.flatten(toJson(freshSettings()))
        val changed = fr.lillite.partage.core.automation.SettingsDiff.diff(toJson(a), toJson(b))
        fr.lillite.partage.core.Journal.i("Réglages", changed.joinToString(", ") { "${it.path}=${fr.lillite.partage.core.automation.PublicSettings.publicValue(it.path, defaults[it.path], it.after).content}" })
    }
}

/**
 * [encoded] with the keys of [old] that it lacks, at every level: settings saved by a newer
 * version (installed, then replaced by an older test build) survive a write by this one.
 */
fun keepUnknownKeys(old: String?, encoded: String): String {
    if (old.isNullOrBlank()) return encoded
    fun merge(o: kotlinx.serialization.json.JsonElement, n: kotlinx.serialization.json.JsonElement): kotlinx.serialization.json.JsonElement {
        if (o !is kotlinx.serialization.json.JsonObject || n !is kotlinx.serialization.json.JsonObject) return n
        val out = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>(n)
        for ((k, v) in o) out[k] = n[k]?.let { merge(v, it) } ?: v
        return kotlinx.serialization.json.JsonObject(out)
    }
    return runCatching {
        merge(Json.parseToJsonElement(old), Json.parseToJsonElement(encoded)).toString()
    }.getOrDefault(encoded)
}

/** How the BitTorrent tab looks and what it tells (lot 1a). By default each row keeps its historical content, with a state stripe, the swipe gesture and (I2P on) the network badge added around it. */
@Serializable
data class BtTabSettings(
    /** LA-14: « COMFORTABLE » (the historical rows), « COMPACT » (two lines) or « DETAILED » (piece bar, folder, trackers). */
    val density: String = "COMFORTABLE",
    /** LA-14: what the rows show. */
    val showRates: Boolean = true,
    val showPeers: Boolean = true,
    val showRatio: Boolean = true,
    val showEta: Boolean = true,
    val showLabels: Boolean = true,
    val showQueue: Boolean = true,
    val showSize: Boolean = true,
    /** LA-16: progress bars and states coloured by state. */
    val stateColors: Boolean = true,
    /** LA-17: the Public / I2P / I2P + public badge on rows and results. */
    val networkBadge: Boolean = true,
    /** LA-18: swipe a row sideways to pause or resume. */
    val swipeToPause: Boolean = true,
    /** LA-21: « CLASSIC » (Ko, Mo by 1 024, as before), « IEC » (Kio, Mio) or « SI » (ko, Mo by 1 000). */
    val sizeUnits: String = "CLASSIC",
    /** LA-21: rates in bits per second (kbit/s, Mbit/s). */
    val bitRates: Boolean = false,
    /** LA-21: refresh of the list and of the tab's screens, in seconds (1 to 10). */
    val refreshSeconds: Int = 1,
    /** LA-4: a notification when a torrent finishes. */
    val notifyFinished: Boolean = true,
    /** LA-4: a notification when a torrent stops on an error (disk, file, tracker refusal). */
    val notifyError: Boolean = true,
    /** LA-4: a notification when downloads stop because the storage is full. */
    val notifyDiskFull: Boolean = true,
    /** LA-8: the graphs are saved and survive a restart (30 days); off, they only cover the current run and the saved file is deleted. */
    val keepGraphs: Boolean = true,
)

/** LE-46: every kind of remote notification, ticked by default (nothing is sent before a channel is on). */
val REMOTE_NOTIFY_KINDS: Set<String> = fr.lillite.partage.search.notify.NotifyKind.entries.map { it.key }.toSet()

/** LE-6: suffixes that only a home network or a mesh VPN gives (RFC 8375 home.arpa, « .lan », « .internal », Tailscale MagicDNS). */
const val WEB_UI_HOST_NAMES = """*.lan
*.home.arpa
*.internal
*.ts.net"""

/**
 * LE-6: the local networks (RFC 1918, link-local, loopback, IPv6 ULA and link-local) and 100.64/10,
 * the shared address space that mesh VPNs such as Tailscale give their devices.
 */
const val WEB_UI_LOCAL_NETWORKS = """127.0.0.0/8
10.0.0.0/8
172.16.0.0/12
192.168.0.0/16
169.254.0.0/16
100.64.0.0/10
::1/128
fc00::/7
fe80::/10"""
