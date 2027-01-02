package fr.lillite.partage.bittorrent.qbtapi

import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.BtTorrent
import fr.lillite.partage.bittorrent.FilePriority
import fr.lillite.partage.bittorrent.TorrentEngine
import fr.lillite.partage.bittorrent.web.HttpError
import fr.lillite.partage.bittorrent.web.HttpRequest
import fr.lillite.partage.core.files.writeTextAtomically
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** What only the app knows: its version, its RSS, its searches, how to stop the transfers (LE-15, LE-23). */
interface QbtHooks {
    val appVersion: String get() = "5.3.1"

    /** app/shutdown: stops the transfer service, never the app itself. */
    fun shutdown() = Unit

    /** A setting changed through the API: the app saves it, so that it outlives a restart (LE-16). */
    fun settingsChanged(s: BtSettings) = Unit

    /**
     * The settings as the user saved them; null when the app keeps none here. The engine's own may be
     * narrowed for the moment (mobile data, poor link, processor, port of the VPN): never saved.
     */
    val userSettings: BtSettings? get() = null

    /** [change] laid over the saved settings, then applied as the moment asks. Only with [userSettings]. */
    fun changeUserSettings(change: (BtSettings) -> BtSettings) = Unit

    /** LE-23: the app's RSS, or null when the app has none to offer here. */
    val rss: QbtRss? get() = null

    /** LE-23: the app's search (its sources and the Python plugins of lot 3c). */
    val search: QbtSearch? get() = null

    /** app/rotateAPIKey (2.14.1): a new full-rights key, shown once; null when the app does not allow it. */
    fun rotateApiKey(): String? = null

    /** app/deleteAPIKey (2.14.1): removes the key that app/rotateAPIKey made. */
    fun deleteApiKey() = Unit

    /** app/processInfo (2.15.1): when the app started, epoch milliseconds. */
    val launchTime: Long get() = 0L

    /** Folders no API caller may save to, move to or read from: the app's own data. */
    val privateDirs: List<java.io.File> get() = emptyList()

    /** Folders inside [privateDirs] that downloads may still use. */
    val openDirs: List<java.io.File> get() = emptyList()

    /** app/setPreferences save_path: the app keeps the new download folder, so that it outlives a restart. */
    fun saveFolderChanged(path: String) = Unit
}

/**
 * The engine as the qBittorrent routes see it (LE-14..LE-25): torrents found by their qBittorrent
 * hash, the extra fields of a row (cached two seconds), created tags kept in [stateDir].
 */
class QbtContext(val engine: TorrentEngine, val hooks: QbtHooks, stateDir: File, private val clock: () -> Long = System::currentTimeMillis) {
    val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    // several clients poll at once (a phone, Sonarr, a browser): 32 states keep each one on diffs
    val sync = QbtSyncState(keep = 32)

    /** clientdata/ (Web API 2.13.1): what a web page keeps for itself, in one JSON file. */
    val clientData = QbtClientData(File(stateDir, "qbt-clientdata.json"))
    private val tagsFile = File(stateDir, "qbt-tags.txt")
    private val extras = ConcurrentHashMap<String, Pair<Long, QbtJson.TorrentExtra>>()

    /**
     * The engine's list, with each category and tag as saved now: a client that adds a tag and reads
     * at once sees it, as with qBittorrent, not after the next refresh of the list.
     */
    fun torrents(): List<BtTorrent> = engine.torrents.value.map { t ->
        val (category, tags) = engine.labelsOf(t.id)
        if (category == t.category && tags == t.tags) t else t.copy(category = category, tags = tags)
    }

    /** The settings to show and to change: the saved ones, not those of the moment ([QbtHooks.userSettings]). */
    val settings: BtSettings get() = hooks.userSettings ?: engine.settings

    /** Every settings change of the API and of the page goes here: applied to the engine and saved by the app. */
    fun changeSettings(change: (BtSettings) -> BtSettings) = synchronized(this) {
        if (hooks.userSettings != null) return@synchronized hooks.changeUserSettings(change)
        val next = change(engine.settings)
        engine.apply(next)
        hooks.settingsChanged(next)
    }

    /** « hashes=h1|h2 » or « all » (LE-20); an unknown hash is simply not in the list, like qBittorrent. */
    fun pick(req: HttpRequest, name: String = "hashes"): List<BtTorrent> {
        val raw = req.param(name) ?: throw HttpError(400, "paramètre $name manquant")
        if (raw.trim().equals("all", ignoreCase = true)) return torrents()
        val wanted = raw.split('|', ',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        return torrents().filter { it.qbtHash.lowercase() in wanted || it.id.lowercase() in wanted || it.v1Hash?.lowercase() in wanted }
    }

    /** One torrent by « hash »: 404 when unknown, like qBittorrent. */
    fun one(req: HttpRequest): BtTorrent {
        val h = req.param("hash")?.trim()?.lowercase() ?: throw HttpError(400, "paramètre hash manquant")
        return torrents().firstOrNull { it.qbtHash.lowercase() == h || it.id.lowercase() == h } ?: throw HttpError(404, "Torrent introuvable")
    }

    fun extra(t: BtTorrent): QbtJson.TorrentExtra {
        val now = clock()
        extras[t.id]?.takeIf { now - it.first < EXTRA_MS }?.let { return it.second }
        val adv = runCatching { engine.advanced(t.id) }.getOrNull()
        val limits = runCatching { engine.shareLimits(t.id) }.getOrNull()
        val e = QbtJson.TorrentExtra(
            magnet = runCatching { engine.magnetOf(t.id) }.getOrNull().orEmpty(),
            forced = !t.autoManaged && t.state != fr.lillite.partage.core.TransferState.PAUSED,
            firstLast = adv?.firstLast ?: false,
            superSeeding = adv?.superSeeding ?: false,
            tracker = t.trackerHosts.firstOrNull()?.let { "https://$it/" }.orEmpty(),
            trackersCount = t.trackerHosts.size,
            downLimit = adv?.downloadLimit ?: 0,
            upLimit = adv?.uploadLimit ?: 0,
            ratioLimit = limits?.first?.toDouble(),
            seedMinutes = limits?.second,
            lastActivity = adv?.let { now - 1000L * minOf(it.secondsSinceDownload.positive(), it.secondsSinceUpload.positive()) } ?: 0,
            autoTmm = engine.settings.organize.categoryFolders.containsKey(t.category),
            comment = engine.userComment(t.id).ifEmpty { adv?.comment.orEmpty() },
        )
        extras[t.id] = now to e
        if (extras.size > 4 * (torrents().size + 16)) extras.keys.retainAll(torrents().map { it.id }.toSet())
        return e
    }

    fun forget(id: String) { extras.remove(id) }

    /** LE-21: tags created by a client, kept even when no torrent has them yet. */
    fun createdTags(): Set<String> = synchronized(tagsFile) {
        if (tagsFile.isFile) tagsFile.readLines().map { it.trim() }.filter { it.isNotEmpty() }.toSortedSet() else emptySet()
    }

    fun saveTags(tags: Set<String>) = synchronized(tagsFile) {
        tagsFile.writeTextAtomically(tags.sorted().joinToString("\n"))
    }

    fun allTags(): Set<String> = (createdTags() + torrents().flatMap { it.tags }).toSortedSet()

    fun categories(): Map<String, String> {
        val folders = engine.settings.organize.categoryFolders
        return (folders.keys + torrents().map { it.category }.filter { it.isNotBlank() }).toSortedSet().associateWith { folders[it].orEmpty() }
    }

    private fun Long.positive(): Long = if (this < 0) Long.MAX_VALUE / 2000 else this

    private companion object {
        const val EXTRA_MS = 2_000L
    }
}

/** New priorities by file index. The engine counts the padding files too, which the lists leave out. */
internal fun QbtContext.setFilePriorities(id: String, wanted: Map<Int, FilePriority>) =
    engine.setFilePriorities(id, engine.filePriorities(id).mapIndexed { i, p -> wanted[i] ?: p })

/** LE-23: the app's RSS as the qBittorrent routes need it. */
interface QbtRss : QbtRssRules {
    /** rss/items: folders and feeds, with articles when [withData]. */
    fun items(withData: Boolean): JsonObject
    fun addFeed(url: String, path: String)
    fun addFolder(path: String)
    fun removeItem(path: String)
    fun moveItem(from: String, to: String)
    fun refresh(path: String)
    fun markAsRead(path: String, articleId: String?)

    /** rss/setFeedURL (Web API 2.9.1). */
    fun setFeedUrl(path: String, url: String)
}

/** LE-23: the download rules of the app's RSS (cloneRule 2.15.4, exportRules and importRules 2.16.2). */
interface QbtRssRules {
    fun rules(): JsonObject
    fun setRule(name: String, def: JsonObject)
    fun renameRule(from: String, to: String)
    fun removeRule(name: String)
    fun matching(name: String): JsonObject
    fun cloneRule(from: String, to: String) = setRule(to, rules()[from] as? JsonObject ?: throw HttpError(404, "Règle introuvable"))
    fun importRules(rules: JsonObject) = rules.forEach { (name, def) -> (def as? JsonObject)?.let { setRule(name, it) } }
}

/** LE-23: the app's search as the qBittorrent routes need it. */
interface QbtSearch {
    fun start(pattern: String, category: String, plugins: List<String>): Int
    fun stop(id: Int)
    fun delete(id: Int)

    /** search/status: every search, or one. */
    fun status(id: Int?): JsonArray
    fun results(id: Int, limit: Int, offset: Int): JsonObject
    fun plugins(): JsonArray
    fun install(sources: List<String>)
    fun uninstall(names: List<String>)
    fun enable(names: List<String>, on: Boolean)
    fun update()
}
