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
    /** Upload slots; 0 = automatic (eMule's rule: open slots while each runs well). */
    val uploadSlots: Int = 0,
    val maxQueue: Int = 5_000,
    val uploadCompression: Boolean = true,
    /** eMule credits (clients.met): who sent us data moves up our queue. */
    val credits: Boolean = true,
    /** Most files offered to each server (big lists get refused). */
    val maxOffered: Int = 2_000,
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
