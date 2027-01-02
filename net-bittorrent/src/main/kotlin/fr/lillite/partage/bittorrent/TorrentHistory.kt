package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.PrivateTrackers
import fr.lillite.partage.core.files.decodeStored
import fr.lillite.partage.core.files.writeBytesAtomically
import fr.lillite.partage.core.i18n.Texts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.net.URLEncoder

/** Where a torrent came from, kept in the history. */
@Serializable
enum class TorrentOrigin(private val labelKey: String) {
    SEARCH("bt.torrentOrigin.search.label"),
    DHT("bt.torrentOrigin.dht.label"),
    DIRECTORY("bt.torrentHistory.annuairePartage"),
    SITE("bt.torrentOrigin.site.label"),
    RSS("bt.torrentOrigin.rss.label"),
    IRC("bt.torrentOrigin.irc.label"),
    LINK("bt.torrentOrigin.link.label"),
    FILE("bt.torrentHistory.fichierTorrent"),
    CREATED("bt.torrentHistory.creation"),
    WEB_UI("bt.torrentOrigin.webUi.label"),

    /** LF-10: a BEP 46 link followed (« magnet:?xs=urn:btpk:… »). */
    MUTABLE("bt.torrentOrigin.mutable.label"),
    CROSS_SEED("bt.torrentOrigin.crossSeed.label"),

    /** LF-1 to LF-3: taken over from another client. */
    IMPORT("bt.torrentOrigin.import.label"),
    HISTORY("bt.torrentOrigin.history.label"),
    UNKNOWN("bt.torrentHistory.inconnue"),
    ;

    val label: String get() = Texts.get(labelKey)

    /** Whether the app downloads the files of such a torrent: else they were the user's before it. */
    val ours: Boolean get() = this != CREATED && this != CROSS_SEED && this != IMPORT
}

/** A file a removed torrent left on the disk, and when it was last written: with another date, it is another file. */
@Serializable
data class BtLeftFile(val path: String, val modified: Long)

/**
 * One torrent ever added (maintainer's rule, 9 Dec. 2026: a file found through the DHT must never be lost).
 * Kept after the torrent is removed. [trackers] are the torrent's own ones, as received: for a
 * private torrent they hold the user's passkey, so they are never shown or shared as they are
 * (see [TorrentHistory.shownTracker] and [TorrentHistory.shareMagnet]).
 */
@Serializable
data class BtHistoryEntry(
    /** libtorrent's id: the v1 hash, or the truncated v2 hash of a v2-only torrent. */
    val id: String,
    val v1Hash: String? = null,
    val v2Hash: String? = null,
    val name: String = "",
    val size: Long = 0,
    val files: Int = 0,
    val trackers: List<String> = emptyList(),
    val webSeeds: List<String> = emptyList(),
    val isPrivate: Boolean = false,
    val origin: TorrentOrigin = TorrentOrigin.UNKNOWN,
    /** Search source, site, feed or directory peer it came from, when known. */
    val originDetail: String = "",
    val savePath: String = "",
    /** First time it was added. */
    val addedAt: Long = 0,
    /** Last time it was added (again). */
    val lastAddedAt: Long = 0,
    /** When its file list arrived (magnets), 0 = never. */
    val metadataAt: Long = 0,
    val finishedAt: Long = 0,
    /** When it was removed from the transfers, 0 = still there (or never seen removed). */
    val removedAt: Long = 0,
    /** A copy of its .torrent is kept: it can be added again even if nobody has the metadata any more. */
    val hasTorrentFile: Boolean = false,
    /** LD-24: bytes sent and received when it was removed (-1 = not known), for the final ratio. */
    val uploadedAtRemoval: Long = -1,
    val downloadedAtRemoval: Long = -1,
    /**
     * The files it had downloaded and left on the disk when it was removed (the biggest ones, [MAX_LEFT] at
     * most), for « Restes inutilisés ». Empty when they were deleted with it, or were not its own:
     * added in place, created from the user's files, taken over from another client.
     */
    val left: List<BtLeftFile> = emptyList(),
    /** [removedAt] before it was added again: the time of [left]. */
    val leftAt: Long = 0,
) {
    /** Whether the file of [l], now written at [at], is the one it left: its last blocks can reach the disk a little after its removal. */
    fun stillLeft(l: BtLeftFile, at: Long): Boolean {
        val since = if (removedAt > 0) removedAt else leftAt
        return at > 0 && (at == l.modified || (since > 0 && at in since..since + LATE_WRITE_MS))
    }

    /** LD-24: ratio when it was removed, null when not known. */
    val finalRatio: Float? get() {
        if (uploadedAtRemoval < 0 || downloadedAtRemoval < 0) return null
        val base = if (downloadedAtRemoval > 0) downloadedAtRemoval else size
        return if (base <= 0) null else uploadedAtRemoval.toFloat() / base
    }

    /** Whether its files were downloaded by the app, as far as its origin tells. */
    val downloadedHere: Boolean get() = origin.ours

    companion object {
        const val MAX_LEFT = 1_000
        private const val LATE_WRITE_MS = 60_000L
    }
}

/**
 * The BitTorrent downloads history: every torrent added, with what is needed to find it again
 * (hashes, name, size, trackers, web seeds, a copy of the .torrent once known), its origin and
 * its dates. Entries are only removed by the user. Pure JVM: no libtorrent here, so it is tested
 * on its own; the engine feeds it.
 */
class TorrentHistory(private val file: File, private val torrentsDir: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val serializer = ListSerializer(BtHistoryEntry.serializer())
    private val lock = Any()
    private val _entries = MutableStateFlow(load())

    /** Most recently added first. */
    val entries: StateFlow<List<BtHistoryEntry>> = _entries.asStateFlow()

    private fun load(): List<BtHistoryEntry> = runCatching {
        fr.lillite.partage.core.security.PrivateStore.readText(file)?.let { raw -> json.decodeStored(serializer, raw, file).orEmpty().sortedByDescending { e -> e.lastAddedAt } } ?: emptyList()
    }.onFailure { Journal.w(TAG, "Historique BitTorrent illisible", it) }
        .getOrDefault(emptyList())

    /** Strictly increasing times: two adds in the same millisecond keep their order. */
    private var lastStamp = 0L
    private fun stamp(): Long = synchronized(lock) {
        lastStamp = maxOf(System.currentTimeMillis(), lastStamp + 1, (_entries.value.maxOfOrNull { it.lastAddedAt } ?: 0) + 1)
        lastStamp
    }

    operator fun get(id: String): BtHistoryEntry? = _entries.value.firstOrNull { it.id.equals(id, true) }

    /** A torrent is added (or added again): a new line, or the known one brought back to the top. */
    fun recordAdd(entry: BtHistoryEntry, torrentBytes: ByteArray? = null) {
        val now = entry.lastAddedAt.takeIf { it > 0 } ?: stamp()
        update(entry.id) { old ->
            if (old == null) {
                entry.copy(addedAt = entry.addedAt.takeIf { it > 0 } ?: now, lastAddedAt = now, removedAt = 0)
            } else {
                old.copy(
                    v1Hash = old.v1Hash ?: entry.v1Hash,
                    v2Hash = old.v2Hash ?: entry.v2Hash,
                    name = entry.name.ifBlank { old.name },
                    size = if (entry.size > 0) entry.size else old.size,
                    files = if (entry.files > 0) entry.files else old.files,
                    trackers = (old.trackers + entry.trackers).distinct(),
                    webSeeds = (old.webSeeds + entry.webSeeds).distinct(),
                    isPrivate = old.isPrivate || entry.isPrivate,
                    // the first known origin stays; an unknown one is filled in
                    origin = if (old.origin == TorrentOrigin.UNKNOWN) entry.origin else old.origin,
                    originDetail = old.originDetail.ifBlank { entry.originDetail },
                    savePath = entry.savePath.ifBlank { old.savePath },
                    lastAddedAt = now,
                    removedAt = 0,
                    leftAt = if (old.removedAt > 0) old.removedAt else old.leftAt,
                )
            }
        }
        if (torrentBytes != null) keepTorrentFile(entry.id, torrentBytes)
    }

    /** The file list arrived (or was known from the start): name, size, files, and a copy of the .torrent. */
    fun recordMetadata(id: String, name: String, size: Long, files: Int, isPrivate: Boolean, torrentBytes: ByteArray?) {
        update(id) { old ->
            (old ?: BtHistoryEntry(id = id, addedAt = System.currentTimeMillis(), lastAddedAt = System.currentTimeMillis())).copy(
                name = name.ifBlank { old?.name.orEmpty() },
                size = if (size > 0) size else old?.size ?: 0,
                files = if (files > 0) files else old?.files ?: 0,
                isPrivate = (old?.isPrivate ?: false) || isPrivate,
                metadataAt = old?.metadataAt?.takeIf { it > 0 } ?: System.currentTimeMillis(),
            )
        }
        if (torrentBytes != null) keepTorrentFile(id, torrentBytes)
    }

    fun recordFinished(id: String) = touch(id) { it.copy(finishedAt = it.finishedAt.takeIf { f -> f > 0 } ?: System.currentTimeMillis()) }

    fun recordRemoved(id: String, torrentBytes: ByteArray?, uploaded: Long = -1, downloaded: Long = -1, left: List<BtLeftFile> = emptyList()) {
        touch(id) {
            // nothing received by the app: the files were already the user's
            val own = if (it.downloadedHere && downloaded > 0) left else emptyList()
            it.copy(removedAt = System.currentTimeMillis(), uploadedAtRemoval = uploaded, downloadedAtRemoval = downloaded, left = (own + it.left).distinctBy(BtLeftFile::path).take(BtHistoryEntry.MAX_LEFT))
        }
        if (torrentBytes != null && get(id) != null) keepTorrentFile(id, torrentBytes)
    }

    /** The private flag or a private tracker was found after the add (magnet): the line becomes private. */
    fun markPrivate(id: String) = touch(id) { if (it.isPrivate) it else it.copy(isPrivate = true) }

    /** The kept .torrent, or null. */
    fun torrentFile(id: String): ByteArray? = File(torrentsDir, "$id.torrent").takeIf { it.isFile }?.let { runCatching { it.readBytes() }.getOrNull() }

    fun remove(id: String) {
        synchronized(lock) {
            _entries.value = _entries.value.filterNot { it.id.equals(id, true) }
            File(torrentsDir, "${id.lowercase()}.torrent").delete()
            save()
        }
    }

    fun clear() {
        synchronized(lock) {
            _entries.value = emptyList()
            torrentsDir.listFiles { f -> f.name.endsWith(".torrent") }?.forEach { it.delete() }
            save()
        }
    }

    /** Matches the name, a hash or a tracker host (filter of the history screen). */
    fun search(query: String): List<BtHistoryEntry> {
        val q = fr.lillite.partage.core.normalize(query.trim())
        if (q.isEmpty()) return _entries.value
        val words = q.split(' ').filter { it.isNotEmpty() }
        return _entries.value.filter { e ->
            val name = fr.lillite.partage.core.normalize(e.name)
            words.all { it in name } || e.id.contains(q, true) ||
                e.v1Hash?.contains(q, true) == true || e.v2Hash?.contains(q, true) == true ||
                e.trackers.any { t -> PrivateTrackers.hostOf(t)?.contains(q, true) == true } ||
                q in fr.lillite.partage.core.normalize(e.originDetail)
        }
    }

    /** Keeps a copy of the .torrent of a torrent of the history. */
    fun keepTorrentFile(id: String, bytes: ByteArray) {
        synchronized(lock) {
            runCatching {
                torrentsDir.mkdirs()
                val f = File(torrentsDir, "${id.lowercase()}.torrent")
                if (!f.isFile || f.length() != bytes.size.toLong()) {
                    f.writeBytesAtomically(bytes)
                }
            }.onFailure { Journal.w(TAG, "Copie du .torrent pour l'historique impossible : ${it.message}") }
        }
        touch(id) { if (it.hasTorrentFile) it else it.copy(hasTorrentFile = true) }
    }

    private fun touch(id: String, change: (BtHistoryEntry) -> BtHistoryEntry) = update(id) { old -> old?.let(change) }

    private fun update(id: String, change: (BtHistoryEntry?) -> BtHistoryEntry?) {
        synchronized(lock) {
            val list = _entries.value
            val i = list.indexOfFirst { it.id.equals(id, true) }
            val old = if (i >= 0) list[i] else null
            val new = change(old) ?: return
            if (new == old) return
            val rest = if (i >= 0) list.filterIndexed { j, _ -> j != i } else list
            _entries.value = (rest + new.copy(id = new.id.lowercase())).sortedByDescending { it.lastAddedAt }
            save()
        }
    }

    private fun save() {
        runCatching {
            file.parentFile?.mkdirs()
            fr.lillite.partage.core.security.PrivateStore.writeText(file, json.encodeToString(serializer, _entries.value))
        }.onFailure { Journal.w(TAG, "Historique BitTorrent non enregistré : ${it.message}") }
    }

    companion object {
        private const val TAG = "BitTorrent"

        /**
         * The magnet to copy or share. A private torrent's trackers carry the user's personal key:
         * they are left out (the hash and name stay), so nothing private ever leaves the phone.
         */
        fun shareMagnet(e: BtHistoryEntry): String {
            // a private torrent (flag or known private tracker) shares no tracker at all; otherwise
            // any tracker that might carry a key (unreadable address, masked by the journal) stays home
            if (PrivateTrackers.isPrivate(e.isPrivate, e.trackers)) return magnet(e, emptyList(), webSeeds = false)
            return magnet(e, e.trackers.filter { url ->
                PrivateTrackers.hostOf(url) != null && !PrivateTrackers.hasPersonalKey(url) && Journal.redact(url) == url
            })
        }

        /** The full magnet, for adding again on this phone only (it may hold a passkey). */
        internal fun fullMagnet(e: BtHistoryEntry): String = magnet(e, e.trackers)

        private fun magnet(e: BtHistoryEntry, trackers: List<String>, webSeeds: Boolean = !e.isPrivate): String = buildString {
            append("magnet:?")
            val xt = mutableListOf<String>()
            e.v1Hash?.let { xt += "xt=urn:btih:$it" }
            e.v2Hash?.let { xt += "xt=urn:btmh:1220$it" }
            if (xt.isEmpty()) xt += "xt=urn:btih:${e.id}"
            append(xt.joinToString("&"))
            if (e.name.isNotBlank()) append("&dn=").append(enc(e.name))
            if (e.size > 0) append("&xl=").append(e.size)
            trackers.forEach { append("&tr=").append(enc(it)) }
            if (webSeeds) e.webSeeds.forEach { append("&ws=").append(enc(it)) }
        }

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

        /** A tracker as the history screen shows it: personal keys masked. */
        fun shownTracker(url: String): String = Journal.redact(url).let { r ->
            if (r == url && PrivateTrackers.hasPersonalKey(url)) PrivateTrackers.hostOf(url)?.let { Texts.get("bt.torrentHistory.clePersonnelleMasquee", it) } ?: "***" else r
        }
    }
}
