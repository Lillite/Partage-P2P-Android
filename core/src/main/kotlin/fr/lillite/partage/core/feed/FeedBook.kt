package fr.lillite.partage.core.feed

import fr.lillite.partage.core.files.decodeStored
import fr.lillite.partage.core.files.writeTextAtomically
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** The user's arrangement of the Flux: alerts, saved views, highlighted words, folders, keeping. */
@Serializable
data class FeedSettings(
    val alerts: List<FeedAlert> = emptyList(),
    val views: List<FeedView> = emptyList(),
    /** Words coloured in the titles (FX-8). */
    val highlights: List<String> = emptyList(),
    val folders: List<FeedFolder> = emptyList(),
    /** Sources paused or masked in the list without being removed (FX-12). */
    val mutedSources: Set<String> = emptySet(),
    /** Days kept (FX-16): 0 = forever, the default asked for by the user. */
    val retentionDays: Int = 0,
    /** RS-177: items kept per source (0 = no limit, the default: the Flux is kept forever, as asked). */
    val perSource: Int = 0,
    /** An item scrolled past is marked read (FX-6). */
    val readOnScroll: Boolean = true,
    /** Unread count on the Flux tab (FX-25). */
    val badge: Boolean = true,
    /** Compact rows rather than detailed ones (FX-11). */
    val compact: Boolean = false,
    /** Rows grouped by day or by feed (FX-11): "day", "source" or "none". */
    val grouping: String = "day",
    /** Posters shown when the work is known (FX-11). */
    val posters: Boolean = true,
    /** Live-feed origins (DHT, Kad, sites…) also shown in the Flux (FX-26), by name. */
    val liveOrigins: Set<String> = emptySet(),
    /** When each live origin was turned on: only what is seen after enters the Flux (no burst of old names). */
    val liveSince: Map<String, Long> = emptyMap(),
    /** FX-27: origins the user could already choose (null: a file saved before, see [FeedLiveOrigins.BEFORE_KNOWN]). */
    val liveOriginsKnown: Set<String>? = null,
    val nextAlertId: Long = 1,
    /** DG-19 : version des flux prêts à l'emploi déjà proposés (0 = jamais) ; un flux retiré n'est jamais réajouté. */
    val recommendedRev: Int = 0,
    /** RS-24: BEP 46 links read in the Flux only (nothing downloaded), oldest added first. */
    val mutableLinks: List<FeedMutableLink> = emptyList(),
)

/** [FeedSettings] kept as one JSON file, and the alerts' work (FX-3, FX-17). */
class FeedBook(private val file: File, private val clock: () -> Long = System::currentTimeMillis) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

    /** False when the file was there but could not be read: nothing is written over it at start (declared before [settings], which load() sets it for). */
    private var loadedWell = true

    @Volatile var settings: FeedSettings = load()
        private set

    init {
        // FX-27: an origin an update brings is turned on beside its network, once, and kept
        val adopted = FeedLiveOrigins.adopt(settings, clock())
        if (adopted != settings) {
            settings = adopted
            if (file.isFile && loadedWell) save()
        }
    }

    @Synchronized fun update(f: (FeedSettings) -> FeedSettings) {
        val next = f(settings)
        if (next == settings) return
        settings = next
        save()
    }

    /** « Me prévenir quand ça sort » (FX-3): the search becomes an alert. */
    fun addAlert(text: String, name: String = text, filter: FeedFilter = FeedFilter()): FeedAlert {
        lateinit var made: FeedAlert
        update { s ->
            made = FeedAlert(s.nextAlertId, name.trim().ifEmpty { text.trim() }, text.trim(), filter.networks, filter.sources, created = clock())
            s.copy(alerts = s.alerts + made, nextAlertId = s.nextAlertId + 1)
        }
        return made
    }

    fun removeAlert(id: Long) = update { s -> s.copy(alerts = s.alerts.filterNot { it.id == id }) }
    fun setAlert(id: Long, on: Boolean) = update { s -> s.copy(alerts = s.alerts.map { if (it.id == id) it.copy(enabled = on) else it }) }
    fun alertOpened(id: Long) = update { s -> s.copy(alerts = s.alerts.map { if (it.id == id) it.copy(fresh = emptyList()) else it }) }

    /**
     * Checks the new items against every alert on. Returns, per alert, the items that match,
     * for one notification each; the alert remembers them until it is opened.
     */
    fun checkAlerts(fresh: List<FeedItem>): Map<FeedAlert, List<FeedItem>> {
        if (fresh.isEmpty()) return emptyMap()
        val hits = LinkedHashMap<FeedAlert, List<FeedItem>>()
        settings.alerts.filter { it.enabled }.forEach { a ->
            val expr = FeedSearch.parse(a.text)
            val f = a.filter()
            val found = fresh.filter { i ->
                // « quand ça sort »: a release published well before the alert was made is not news
                (a.created == 0L || i.published >= a.created - ALERT_PAST_MS) &&
                    !i.hidden && FeedSearch.matches(expr, i) &&
                    (f.networks.isEmpty() || i.network in f.networks) &&
                    (f.sources.isEmpty() || i.seen.any { it.sourceId in f.sources })
            }
            if (found.isNotEmpty()) hits[a] = found
        }
        if (hits.isNotEmpty()) update { s ->
            s.copy(
                alerts = s.alerts.map { a ->
                    val found = hits.entries.firstOrNull { it.key.id == a.id }?.value ?: return@map a
                    a.copy(fresh = (a.fresh + found.map { it.key }).distinct().takeLast(MAX_FRESH), lastHit = clock())
                },
            )
        }
        return hits
    }

    private fun load(): FeedSettings {
        if (!file.isFile) return FeedSettings()
        val read = runCatching { json.decodeStored(FeedSettings.serializer(), file.readText(), file) }.getOrNull()
        if (read == null) loadedWell = false
        return read ?: FeedSettings()
    }

    private fun save() {
        runCatching { file.writeTextAtomically(json.encodeToString(FeedSettings.serializer(), settings)) }
    }

    companion object {
        private const val MAX_FRESH = 500
        private const val ALERT_PAST_MS = 24 * 3_600_000L
    }
}
