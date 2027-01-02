package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.files.decodeStored
import fr.lillite.partage.core.files.writeTextAtomically
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File

/** Everything the torrent list shows about one torrent, refreshed every second. */
data class BtTorrent(
    val id: String,
    val name: String,
    val state: TransferState,
    val progress: Float,
    val totalWanted: Long,
    val wantedDone: Long,
    val totalSize: Long,
    val downRate: Long,
    val upRate: Long,
    val peers: Int,
    val seeds: Int,
    val totalPeersInSwarm: Int,
    val totalSeedsInSwarm: Int,
    val uploadedTotal: Long,
    val downloadedTotal: Long,
    val etaSeconds: Long?,
    val queuePosition: Int,
    val savePath: String,
    val sequential: Boolean,
    val autoManaged: Boolean,
    val isPrivate: Boolean,
    val trackerHosts: List<String>,
    val category: String,
    val tags: Set<String>,
    val addedAt: Long,
    val completedAt: Long,
    val activeSeconds: Long,
    val seedingSeconds: Long,
    val error: String?,
    /** LE-18: the v1 info-hash (SHA-1, 40 hex), what qBittorrent clients call « hash »; null for a v2-only torrent. */
    val v1Hash: String? = null,
    /** LH-14, LH-17: relays of the Tribler tunnels this torrent goes through; 0 = in the clear. */
    val anonymousHops: Int = 0,
    /** VT-T15: the engine lets it take the second network: public, in the clear, not over I2P. */
    val secondPathAllowed: Boolean = false,
) {
    /** LE-18: the hash a qBittorrent client knows this torrent by: v1, else the v2 hash cut to 40 characters, like qBittorrent. */
    val qbtHash: String get() = v1Hash ?: id.take(40)

    /** Uploaded divided by downloaded; for a torrent added complete, divided by its size. */
    val ratio: Float get() {
        val base = if (downloadedTotal > 0) downloadedTotal else totalSize
        return if (base <= 0) 0f else uploadedTotal.toFloat() / base
    }
    val isActive: Boolean get() = downRate > 1024 || upRate > 1024
}

/** A file moved to the trash: the priority it had, and what tells it from another one put there under its name. */
@Serializable
data class ReleasedFile(val priority: Int, val size: Long, val modified: Long)

/** Data the app adds to each torrent: category, tags and dates. */
@Serializable
data class TorrentMeta(
    /** LE-20: a name the user gave (torrents/rename of the qBittorrent API); empty = the torrent's own. */
    val displayName: String = "",
    /** LE-20: the comment set through the API (torrents/setComment); empty = the torrent's own. */
    val comment: String = "",
    val category: String = "",
    val tags: Set<String> = emptySet(),
    val addedAt: Long = 0,
    val completedAt: Long = 0,
    /** Whether the app downloads its files ([TorrentOrigin.ours]), once the history is erased; null = not known (added before the 1.0.0). */
    val downloadedHere: Boolean? = null,
    /** The files (by number) that were on the disk before the add: the user's, even if a shared piece was written again. Null = not looked at. */
    val alreadyThere: Set<Int>? = null,
    /** Nothing of it was found on the disk by its first check: all it has came from the torrent. Null = not known. */
    val startedEmpty: Boolean? = null,
    /** Its files the user moved to the trash: ticked again when they come back. */
    val released: Map<String, ReleasedFile> = emptyMap(),
    /** Those of [released] it waits for, paused by their departure and not by the user: it goes on with the last one back. */
    val waitsFor: Set<String> = emptySet(),
    /** First and last pieces first for this torrent (LB-4); null = the general setting. */
    val firstLast: Boolean? = null,
    /** Ratio to reach for this torrent (LB-5, LB-22); null = the general setting. */
    val ratioTarget: Float? = null,
    /** Minutes to share this torrent once complete (LB-5); null = the general setting. */
    val seedMinutes: Int? = null,
    /** LC-2, LC-3: folder the files move to once complete (download in the incomplete folder); empty = they stay. */
    val finalPath: String = "",
    /** LC-11: when this torrent stops by itself after the add; NONE once it did. */
    val stopCondition: StopCondition = StopCondition.NONE,
    /** LC-8: what happens once complete; null = the general setting. */
    val endAction: EndAction? = null,
    /** LC-5: the « .!pp » suffix was given to its files. */
    val partSuffix: Boolean = false,
    /** LC-8: the end action of its last completion ran. */
    val endDone: Boolean = false,
    /** LD-8: its share of the bandwidth against the other torrents. */
    val priority: BandwidthPriority = BandwidthPriority.NORMAL,
    /** LD-7: why it seems replaced by a newer version (tracker message or feed), empty = it is not. */
    val superseded: String = "",
    /** LD-23: last time it was checked again (ms), 0 = never. */
    val lastRecheck: Long = 0,
    /** LD-21: taken out of the queue by the smart seeding (given back to it after a restart). */
    val smartForced: Boolean = false,
    /** LD-8 to LD-10: its own limits while the shares set others (bytes/s, -1 = not saved). */
    val ownDownload: Int = -1,
    val ownUpload: Int = -1,
    /** LC-4: a magnet held at « download nothing » until its file list is checked against the exclusion patterns. */
    val heldForPatterns: Boolean = false,
    /** LC-4: how many file priorities the add gave for that held magnet (the files chosen in the add window). */
    val heldGiven: Int = 0,
    /** RS-46: the BEP 17 « httpseeds » of its .torrent (libtorrent 2 no longer reads them: [Bep17Seeds] does). */
    val httpSeeds: List<String> = emptyList(),
    /**
     * LF-12, LF-16: its files belong to someone else (a finished torrent it cross-seeds, a folder the
     * user shares): it never downloads into them, and nothing moves, renames or deletes them.
     */
    val inPlace: Boolean = false,
    /** Stopped by the app because its storage was away: started again when it is back. */
    val awayPause: AwayPause = AwayPause.NONE,
    /** Its resume data was damaged: its files are being checked again, from its .torrent. */
    val rebuilt: Boolean = false,
    /** Paused, out of the queue: known here too, so that damaged resume data never starts it again. */
    val paused: Boolean = false,
    /** Where its files were last moved, empty = never: they are found again there if its resume data is damaged. */
    val movedTo: String = "",
    /** OPT-20: a speed trial: its files, removed at the next start if the app was stopped during it; empty = a real torrent. */
    val trialFiles: List<String> = emptyList(),
    /** Where its files are being moved, and since when (ms): what a move cut short left there is its own, never taken for the user's. */
    val movingTo: String = "",
    val movingSince: Long = 0,
)

/** Keeps [TorrentMeta] in one JSON file, written atomically. */
class MetaStore(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val serializer = MapSerializer(String.serializer(), TorrentMeta.serializer())
    @Volatile private var map: Map<String, TorrentMeta> = load()

    private fun load(): Map<String, TorrentMeta> =
        runCatching { if (file.isFile) json.decodeStored(serializer, file.readText(), file) else null }.getOrNull().orEmpty()

    operator fun get(id: String): TorrentMeta = map[id] ?: TorrentMeta()

    /** Ids whose entry matches [test]. */
    fun idsWhere(test: (TorrentMeta) -> Boolean): Set<String> = map.filterValues(test).keys

    val categories: Set<String> get() = map.values.map { it.category }.filter { it.isNotBlank() }.toSortedSet()
    val tags: Set<String> get() = map.values.flatMap { it.tags }.toSortedSet()

    @Synchronized
    fun update(id: String, change: (TorrentMeta) -> TorrentMeta) {
        map = map + (id to change(get(id)))
        save()
    }

    /** The same [change] for all of [ids], written once. */
    @Synchronized
    fun updateAll(ids: Collection<String>, change: (String, TorrentMeta) -> TorrentMeta) {
        if (ids.isEmpty()) return
        map = map + ids.map { it to change(it, get(it)) }
        save()
    }

    /** The saved entry of [id], null when there is none (to put it back as it was). */
    fun peek(id: String): TorrentMeta? = map[id]

    /** Puts back [old] (null = no entry) for [id]. */
    @Synchronized
    fun restore(id: String, old: TorrentMeta?) {
        map = if (old == null) map - id else map + (id to old)
        save()
    }

    /** The entry of [from] goes to [to] (a hybrid torrent known by another id once its file list is in), if [to] has none. */
    @Synchronized
    fun rename(from: String, to: String) {
        val m = map[from] ?: return
        if (to in map) return
        map = map - from + (to to m)
        save()
    }

    @Synchronized
    fun remove(id: String) {
        if (id !in map) return
        map = map - id
        save()
    }

    private fun save() {
        runCatching { file.writeTextAtomically(json.encodeToString(serializer, map)) }
            .onFailure { Journal.w("BitTorrent", "Catégories et réglages des torrents non enregistrés", it) }
    }
}
