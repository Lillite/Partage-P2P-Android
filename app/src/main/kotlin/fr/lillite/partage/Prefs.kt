package fr.lillite.partage

import android.content.Context
import fr.lillite.partage.bittorrent.BtSettings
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

/** eMule settings (Réglages › eMule); defaults are the ones of the specification. */
@Serializable
data class EmuleSettings(
    /** eMule on mobile data: off by default (battery, data plan, CGNAT gives a low ID anyway). */
    val onMobile: Boolean = false,
    /** Servers at all; off = Kad only. */
    val servers: Boolean = true,
    val autoConnect: Boolean = true,
    val favoritesOnly: Boolean = false,
    val secondaryWifi: Int = 3,
    val secondaryMobile: Int = 0,
    val globalSearch: Boolean = true,
    val udpSources: Boolean = true,
    val updateListOnStart: Boolean = true,
    val listUrls: List<String> = fr.lillite.partage.ed2k.ServerList.DEFAULT_URLS,
    /** Unix time (ms) of the last list update, shown on the Servers screen. */
    val lastListUpdate: Long = 0,
    val addAnnouncedServers: Boolean = true,
    /** Dead servers are removed after this many failures in a row (0 = never). */
    val maxServerFails: Int = 5,
    /** Server names or addresses the user blocks (a "*" matches anything). */
    val blockedServers: List<String> = emptyList(),
    val showServerMessages: Boolean = true,
    /** Servers tried first on Wi-Fi and on mobile data (by host:port). */
    val wifiFavorites: Set<String> = emptySet(),
    val mobileFavorites: Set<String> = emptySet(),
    // ---- Sharing and upload (step 3) ----
    /** Folders shared besides finished downloads: Storage Access Framework tree URIs. */
    val shareFolders: List<String> = emptyList(),
    val shareSubfolders: Boolean = true,
    /** Extra exclusion patterns (* and ?), on top of the built-in ones (.part, .tmp…). */
    val shareExclude: List<String> = emptyList(),
    /** Share the verified parts of files still downloading (eMule does, it helps rare files). */
    val shareIncomplete: Boolean = true,
    /** Hash new shared files only while charging (MD4 + AICH reads the whole file). */
    val hashOnlyCharging: Boolean = true,
    val uploadEnabled: Boolean = true,
    /** Upload on mobile data: off by default (data plan). */
    val uploadOnMobile: Boolean = false,
    /** Upload limits in KiB/s; 0 = no limit. */
    val uploadLimitWifi: Int = 0,
    val uploadLimitMobile: Int = 50,
    /** Download limits in KiB/s; 0 = no limit. */
    val downloadLimitWifi: Int = 0,
    val downloadLimitMobile: Int = 0,
    /** eMule's 1:3 / 1:4 rule: a small upload limit caps the download. */
    val crossLimits: Boolean = true,
    /** Scheduler rules, one per line (Schedule.encode). */
    val schedule: List<String> = emptyList(),
    /** Adaptive upload: 0 off, 1 latency (USS), 2 whole device (NAFC). */
    val speedSense: Int = 0,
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
    /** eMule credits (clients.met): who sent us data moves up our queue. */
    val credits: Boolean = true,
    // ---- Mods (step 8) ----
    /** PowerShare: files (MD4) served before the queue, and how many slots they may take. */
    val powerShare: Set<String> = emptySet(),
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
    // ---- Community (step 8) ----
    /** Who may list our shared files: 0 nobody, 1 friends, 2 everybody. */
    val showShared: Int = 1,
    val messages: Boolean = true,
    val messagesFriendsOnly: Boolean = false,
    val spamFilter: Boolean = true,
    val spamWords: List<String> = emptyList(),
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
    val kadMaxResults: Int = 300,
    val kadParallel: Int = 5,
    /** Contacts of one /24 per bucket of the Kad table (eMule: 2). */
    val kadPerSubnet: Int = 2,
    val kadNodesUrls: List<String> = fr.lillite.partage.ed2k.Ed2kEngine.DEFAULT_NODES_URLS,
    // ---- Downloads and sources (step 6) ----
    /** Downloads running at once (0 = all); the others wait in the queue. */
    val maxActiveDownloads: Int = 0,
    val addPaused: Boolean = false,
    val startNextInCategory: Boolean = true,
    /** eMule's automatic priority (high when rare, low when common) for new downloads. */
    val autoPriority: Boolean = true,
    val firstLastFirst: Boolean = true,
    /** A4AF: 0 automatic, 1 to the rarest file, 2 manual. */
    val a4afMode: Int = 0,
    val maxSourcesPerFile: Int = 600,
    val maxSourcesTotal: Int = 5_000,
    val autoHardLimit: Boolean = true,
    val sourceExchange: Boolean = true,
    val lanSources: Boolean = false,
    /** Dropping of useless sources: minutes without a needed part (0 = never), full queue, rank. */
    val dropNoNeededMinutes: Int = 40,
    val dropFullQueue: Boolean = true,
    val dropRankAbove: Int = 3_000,
    /** Source saver: sources kept between two runs. */
    val saveSources: Boolean = true,
    val savedSourcesPerFile: Int = 30,
    /** Copy finished files to this SAF folder too (empty = they stay in Téléchargements/eMule). */
    val finishedFolder: String = "",
)

@Serializable
data class UserSettings(
    val wifiOnly: Boolean = false,
    val poorLink: Boolean = false,
    /** "system", "light" or "dark". */
    val theme: String = "system",
    /** Material You colours from the wallpaper (Android 12 and later). */
    val dynamicColor: Boolean = true,
    /** Pause every transfer while the phone is not charging. */
    val chargingOnly: Boolean = false,
    /** Pause every transfer below this battery level when not charging; 0 turns the rule off. */
    val lowBatteryPercent: Int = 15,
    /** Start the transfer service when the phone boots. */
    val startOnBoot: Boolean = false,
    /** Remote control page for a computer on the same network. */
    val webUi: Boolean = false,
    val webUiPort: Int = 8080,
    val webUiPassword: String = "",
    /** Every BitTorrent engine setting; null until first launch picks the profile that suits the phone. */
    val bt: BtSettings? = null,
    val bittorrent: Boolean = true,
    val ed2k: Boolean = true,
    val kad: Boolean = true,
    val emule: EmuleSettings = EmuleSettings(),
    val internetArchive: Boolean = true,
    val indexers: List<Indexer> = emptyList(),
    /** Built-in public catalogues the user switched off, by name. */
    val disabledSources: Set<String> = emptySet(),
    /** Detailed log: every libtorrent alert and HTTP request too (bigger files). */
    val detailedLog: Boolean = false,
    // ---- Search (eMule step 7) ----
    /** Network selector of the search screen (Tout = both), remembered between searches. */
    val searchEmule: Boolean = true,
    val searchBittorrent: Boolean = true,
    /** eMule search: "all" (server, global, Kad), "server", "global" or "kad". */
    val emuleSearchMode: String = "all",
    /** Results whose name holds one of these words are never shown (ED-25). */
    val blockedWords: List<String> = emptyList(),
    /** Hide fakes and suspects instead of showing them in red. */
    val hideFakes: Boolean = false,
    /** Saved searches with an alert are checked this often, in hours. */
    val savedSearchHours: Int = 6,
)

/** User settings, stored as one JSON document in private app storage. */
class Prefs(context: Context) {
    private val prefs = context.getSharedPreferences("reglages", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<UserSettings> = _settings.asStateFlow()

    private fun load(): UserSettings =
        prefs.getString("v1", null)?.let { runCatching { json.decodeFromString<UserSettings>(it) }.getOrNull() } ?: UserSettings()

    fun update(change: (UserSettings) -> UserSettings) {
        val before = _settings.value
        val next = change(before)
        prefs.edit().putString("v1", json.encodeToString(UserSettings.serializer(), next)).apply()
        _settings.value = next
        if (next != before) runCatching { logChanges(before, next) }
    }

    /** Writes which settings changed to the log (secrets are masked by the log itself). */
    private fun logChanges(a: UserSettings, b: UserSettings) {
        fun flat(o: kotlinx.serialization.json.JsonElement, prefix: String, out: MutableMap<String, String>) {
            if (o is kotlinx.serialization.json.JsonObject) o.forEach { (k, v) -> flat(v, if (prefix.isEmpty()) k else "$prefix.$k", out) }
            else out[prefix] = o.toString()
        }
        val x = mutableMapOf<String, String>(); flat(json.encodeToJsonElement(UserSettings.serializer(), a), "", x)
        val y = mutableMapOf<String, String>(); flat(json.encodeToJsonElement(UserSettings.serializer(), b), "", y)
        val changed = (x.keys + y.keys).filter { x[it] != y[it] }
        fr.lillite.partage.core.Journal.i("Réglages", changed.joinToString(", ") { "$it=${y[it]?.take(200)}" })
    }
}
