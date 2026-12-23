package fr.lillite.partage.bittorrent.mutable

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** What a BEP 46 item said when it was read, its signature checked. */
class MutableRead(val infoHash: String, val seq: Long)

/** LF-10: what is done when the publisher points the link at a new torrent. */
@Serializable
enum class MutableUpdate {
    /** The new torrent is added; the old one stays as it is. */
    KEEP_OLD,

    /** The new torrent is added in the old one's folder (the files in common are found by the check), the old one leaves the list, its files stay. */
    REPLACE,

    /** Nothing is done until the user chooses on the page. */
    ASK,
}

/** A link followed (LF-10). */
@Serializable
data class MutableSubscription(
    val key: String,
    val magnet: String,
    val name: String = "",
    /** The info-hash the item pointed to last, hex, and its sequence number. */
    val infoHash: String = "",
    val seq: Long = -1,
    /** The torrent of the list that follows it (its id), empty when none yet. */
    val torrentId: String = "",
    val policy: MutableUpdate = MutableUpdate.REPLACE,
    val checkedAt: Long = 0,
    /** A newer version waiting for the user's choice ([MutableUpdate.ASK]), hex, and its sequence number. */
    val pending: String = "",
    val pendingSeq: Long = -1,
    /** Why the last reading failed (shown), empty when it went well. */
    val problem: String = "",
)

/** What [MutableTorrents] needs from the engine: the DHT and the torrent list. */
interface MutableHost {
    /** The item of [link], its signature checked, or null when the DHT gave nothing valid in time. */
    fun read(link: MutableLink): MutableRead?

    /** Adds the torrent of [infoHash] (a magnet), in [savePath] when given; its id. */
    suspend fun add(infoHash: String, name: String, savePath: String?): String

    /** Takes [id] out of the list, its files kept. */
    fun removeKeepingFiles(id: String)

    fun savePathOf(id: String): String?

    fun inList(id: String): Boolean
}

/**
 * LF-10, LF-11: the BEP 46 links followed, kept in « mutable.json ». Read again every [checkMinutes]
 * by the engine; a newer sequence number pointing at another torrent is applied by each link's
 * [MutableUpdate]. An older or equal sequence number is never applied (BEP 44).
 */
class MutableTorrents(private val file: File, private val host: MutableHost, private val clock: () -> Long = System::currentTimeMillis) : MutableFeeds {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val lock = Any()
    private val state = MutableStateFlow(load())
    override val subscriptions: StateFlow<List<MutableSubscription>> = state.asStateFlow()

    private fun load(): List<MutableSubscription> = runCatching {
        if (file.isFile) json.decodeFromString<List<MutableSubscription>>(file.readText()) else emptyList()
    }.getOrDefault(emptyList())

    private fun save(list: List<MutableSubscription>) {
        state.value = list
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(json.encodeToString(list))
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
    }

    private fun update(key: String, change: (MutableSubscription) -> MutableSubscription) = synchronized(lock) {
        save(state.value.map { if (it.key == key) change(it) else it })
    }

    override fun read(link: MutableLink): MutableRead? = host.read(link)

    /**
     * Follows [link]: reads it, adds the torrent it points to. Following it again only changes the
     * policy. When the DHT gave nothing yet, the subscription has an empty torrent id: it is kept and read again later.
     */
    suspend fun subscribe(link: MutableLink, policy: MutableUpdate = MutableUpdate.REPLACE): MutableSubscription {
        val known = state.value.firstOrNull { it.key == link.key }
        if (known != null) {
            update(link.key) { it.copy(policy = policy) }
            return state.value.first { it.key == link.key }
        }
        synchronized(lock) { save(state.value + MutableSubscription(link.key, link.toMagnet(), link.name, policy = policy)) }
        check(link.key)
        return state.value.first { it.key == link.key }
    }

    fun unsubscribe(key: String) = synchronized(lock) { save(state.value.filterNot { it.key == key }) }

    fun setPolicy(key: String, policy: MutableUpdate) = update(key) { it.copy(policy = policy) }

    /** Every link whose last reading is older than [minutes]. */
    suspend fun checkDue(minutes: Int) {
        val now = clock()
        state.value.filter { now - it.checkedAt >= minutes * 60_000L }.forEach { check(it.key) }
    }

    /** Reads one link now and applies what it says. */
    suspend fun check(key: String) {
        val sub = state.value.firstOrNull { it.key == key } ?: return
        val link = MutableLink.parse(sub.magnet) ?: return
        val r = runCatching { host.read(link) }.getOrNull()
        if (r == null) {
            update(key) { it.copy(checkedAt = clock(), problem = NOTHING) }
            return
        }
        val first = sub.torrentId.isEmpty() || !host.inList(sub.torrentId)
        when {
            // never back to an older version, and nothing to do for the same torrent
            !first && (r.seq <= sub.seq || r.infoHash.equals(sub.infoHash, ignoreCase = true)) ->
                update(key) { it.copy(checkedAt = clock(), problem = "", seq = maxOf(it.seq, r.seq)) }

            first -> {
                val id = host.add(r.infoHash, sub.name, null)
                update(key) { it.copy(infoHash = r.infoHash, seq = r.seq, torrentId = id, checkedAt = clock(), problem = "", pending = "", pendingSeq = -1) }
            }

            sub.policy == MutableUpdate.ASK ->
                update(key) { it.copy(pending = r.infoHash, pendingSeq = r.seq, checkedAt = clock(), problem = "") }

            else -> apply(sub, r.infoHash, r.seq, sub.policy)
        }
    }

    /** The user's choice for a waiting version ([MutableUpdate.ASK]). */
    suspend fun applyPending(key: String, how: MutableUpdate) {
        val sub = state.value.firstOrNull { it.key == key }?.takeIf { it.pending.isNotEmpty() } ?: return
        if (how == MutableUpdate.ASK) return
        apply(sub, sub.pending, sub.pendingSeq, how)
    }

    private suspend fun apply(sub: MutableSubscription, infoHash: String, seq: Long, how: MutableUpdate) {
        val old = sub.torrentId
        val id = host.add(infoHash, sub.name, if (how == MutableUpdate.REPLACE) host.savePathOf(old) else null)
        if (how == MutableUpdate.REPLACE && id != old) host.removeKeepingFiles(old)
        update(sub.key) { it.copy(infoHash = infoHash, seq = seq, torrentId = id, checkedAt = clock(), problem = "", pending = "", pendingSeq = -1) }
    }

    companion object {
        /** Shown when the DHT gave no valid item (the page translates it). */
        const val NOTHING = "nothing"
    }
}

/**
 * LF-11: what the sources thread (RS-24, Flux subscriptions) uses: read a BEP 46 link, and the
 * links followed.
 */
interface MutableFeeds {
    fun read(link: MutableLink): MutableRead?

    val subscriptions: StateFlow<List<MutableSubscription>>
}
