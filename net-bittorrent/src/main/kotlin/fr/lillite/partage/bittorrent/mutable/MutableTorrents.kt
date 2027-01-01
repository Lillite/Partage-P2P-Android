package fr.lillite.partage.bittorrent.mutable

import fr.lillite.partage.core.Due
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.decodeStored
import fr.lillite.partage.core.files.writeTextAtomically
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/** What a BEP 46 item said when it was read, its signature checked. */
class MutableRead(
    val infoHash: String,
    val seq: Long,
    /** LF-27: the item itself, to put again as its publisher signed it. */
    val item: SignedItem? = null,
)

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
    /**
     * The torrent a [MutableUpdate.REPLACE] leaves the list for, once the new version has its list
     * of files (never before: a version that never comes leaves the old one in place).
     */
    val replaces: String = "",
    /** LF-27: the last item read, hex as its publisher signed it, kept across restarts to be put again in the DHT. */
    val itemValue: String = "",
    val itemSignature: String = "",
    val itemSeq: Long = -1,
    /** When the DHT last answered a keeping round, and how many nodes held the item then. */
    val keptAt: Long = 0,
    val keptBy: Int = 0,
) {
    /** LF-27: the item to put again, null while none was read. */
    fun signedItem(): SignedItem? {
        val value = Bep44.unhex(itemValue)?.takeIf { it.isNotEmpty() } ?: return null
        val signature = Bep44.unhex(itemSignature)?.takeIf { it.size == Bep44.SIGNATURE_SIZE } ?: return null
        return SignedItem(value, itemSeq, signature)
    }
}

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

    /** Whether the torrent [id] has its list of files (its metadata). */
    fun hasFiles(id: String): Boolean

    /**
     * The id the list shows now for [id] (a hybrid torrent added by its v1 info-hash is shown by its
     * v2 one once its files are known), null when it is not in the list.
     */
    fun currentId(id: String): String? = id.takeIf { inList(it) }

    /** Whether BitTorrent runs: while it is stopped, nothing is taken for « left the list ». */
    fun running(): Boolean = true

    /** LF-27: puts [item] of [link] again in the DHT; null when the DHT did not answer. */
    suspend fun keep(link: MutableLink, item: SignedItem): KeepResult? = null
}

/**
 * LF-10, LF-11: the BEP 46 links followed, kept in « mutable.json ». Read again every [checkMinutes]
 * by the engine; a newer sequence number pointing at another torrent is applied by each link's
 * [MutableUpdate]. An older or equal sequence number is never applied (BEP 44).
 */
// One store with its whole life (file, reading, applying, settling under one lock and one mutex): split it would spread its locking.
@Suppress("TooManyFunctions")
class MutableTorrents(private val file: File, private val host: MutableHost, private val clock: () -> Long = System::currentTimeMillis) : MutableFeeds {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val lock = Any()

    /** One reading or change at a time: the loop, « read again » and a link opened never cross. */
    private val busy = Mutex()
    private val state = MutableStateFlow(load())
    override val subscriptions: StateFlow<List<MutableSubscription>> = state.asStateFlow()

    private fun load(): List<MutableSubscription> = runCatching {
        if (file.isFile) json.decodeStored(ListSerializer(MutableSubscription.serializer()), file.readText(), file) else null
    }.getOrNull().orEmpty()

    private fun save(list: List<MutableSubscription>) {
        state.value = list
        runCatching { file.writeTextAtomically(json.encodeToString(list)) }
            .onFailure { Journal.w("BitTorrent", "Liens suivis non enregistrés", it) }
    }

    private fun update(key: String, change: (MutableSubscription) -> MutableSubscription) = synchronized(lock) {
        save(state.value.map { if (it.key == key) change(it) else it })
    }

    override fun read(link: MutableLink): MutableRead? = host.read(link)

    /**
     * Follows [link]: reads it, adds the torrent it points to. Following it again only changes the
     * policy. When the DHT gave nothing yet, the subscription has an empty torrent id: it is kept and read again later.
     */
    suspend fun subscribe(link: MutableLink, policy: MutableUpdate? = null): MutableSubscription {
        val added = synchronized(lock) {
            val known = state.value.firstOrNull { it.key == link.key }
            if (known == null) save(state.value + MutableSubscription(link.key, link.toMagnet(), link.name, policy = policy ?: MutableUpdate.REPLACE))
            else if (policy != null) save(state.value.map { if (it.key == link.key) it.copy(policy = policy) else it })
            known == null
        }
        if (added) check(link.key)
        return state.value.first { it.key == link.key }
    }

    /** Stops following [key] (never while it is being read: a reading under way finishes first). */
    suspend fun unsubscribe(key: String) = busy.withLock { synchronized(lock) { save(state.value.filterNot { it.key == key }) } }

    fun setPolicy(key: String, policy: MutableUpdate) = update(key) { it.copy(policy = policy) }

    /** Every link whose last reading is older than [minutes]. */
    suspend fun checkDue(minutes: Int) {
        val now = clock()
        state.value.filter { Due.passed(it.checkedAt, minutes * 60_000L, now) }.forEach { check(it.key) }
    }

    /** Reads one link now and applies what it says. */
    suspend fun check(key: String) = busy.withLock {
        val sub = state.value.firstOrNull { it.key == key } ?: return@withLock
        val link = MutableLink.parse(sub.magnet) ?: return@withLock
        if (!host.running()) return@withLock
        val r = runCatching { host.read(link) }.getOrNull()
        r?.item?.let { remember(key, it) }
        val failed = runCatching { if (r == null) noted(key, NOTHING) else follow(sub, r) }.exceptionOrNull()
        if (failed != null) noted(key, failed.message ?: failed.javaClass.simpleName)
    }

    private fun remember(key: String, item: SignedItem) = synchronized(lock) {
        val s = state.value.firstOrNull { it.key == key } ?: return@synchronized
        // never back to an older item, nothing written for the one already kept
        if (item.seq > s.itemSeq) update(key) { it.copy(itemValue = Bep44.hex(item.value), itemSignature = Bep44.hex(item.signature), itemSeq = item.seq) }
    }

    /**
     * LF-27: every link whose item was not put again for an hour, one after the other, its publisher
     * there or not. Outside [busy]: a slow DHT never holds a reading or the user's choice.
     */
    suspend fun keepDue() {
        val now = clock()
        if (!Due.passed(keepFailedAt, KEEP_RETRY_MS, now)) return
        for (s in state.value.filter { Due.passed(it.keptAt, MutableKeeper.EVERY_MS, now) }) {
            val item = s.signedItem()
            val link = MutableLink.parse(s.magnet)
            if (item != null && link != null && !keep(s.key, link, item)) return
        }
    }

    /** False when it did not work: the DHT is out of reach, so the other links wait too. */
    private suspend fun keep(key: String, link: MutableLink, item: SignedItem): Boolean {
        if (!host.running()) return false
        val r = host.keep(link, item)
        if (r == null) keepFailedAt = clock() else update(key) { it.copy(keptAt = clock(), keptBy = r.holders) }
        return r != null
    }

    /** LF-27: when a keeping round last failed; without a network it is not tried again every minute. */
    @Volatile private var keepFailedAt = 0L

    private fun noted(key: String, problem: String) = update(key) { it.copy(checkedAt = clock(), problem = problem) }

    private suspend fun follow(sub: MutableSubscription, r: MutableRead) {
        val newer = r.seq > sub.seq && !r.infoHash.equals(sub.infoHash, ignoreCase = true)
        if (!host.running()) return
        // the torrent the user took out of the list is not put back for the same version
        val removed = sub.torrentId.isNotEmpty() && !host.inList(sub.torrentId)
        when {
            sub.torrentId.isEmpty() -> {
                val id = host.add(r.infoHash, sub.name, null)
                update(sub.key) { it.copy(infoHash = r.infoHash, seq = r.seq, torrentId = id, checkedAt = clock(), problem = "", pending = "", pendingSeq = -1) }
            }

            // never back to an older version, and nothing to do for the same torrent
            !newer -> update(sub.key) { it.copy(checkedAt = clock(), problem = if (removed) REMOVED else "", seq = maxOf(it.seq, r.seq)) }

            sub.policy == MutableUpdate.ASK ->
                update(sub.key) { it.copy(pending = r.infoHash, pendingSeq = r.seq, checkedAt = clock(), problem = "") }

            else -> apply(sub, r.infoHash, r.seq, if (removed) MutableUpdate.KEEP_OLD else sub.policy)
        }
    }

    /** The user's choice for a waiting version ([MutableUpdate.ASK]). */
    suspend fun applyPending(key: String, how: MutableUpdate) = busy.withLock {
        if (how == MutableUpdate.ASK) return@withLock
        val sub = state.value.firstOrNull { it.key == key }?.takeIf { it.pending.isNotEmpty() } ?: return@withLock
        val failed = runCatching { apply(sub, sub.pending, sub.pendingSeq, how) }.exceptionOrNull()
        if (failed != null) noted(key, failed.message ?: failed.javaClass.simpleName)
    }

    private suspend fun apply(sub: MutableSubscription, infoHash: String, seq: Long, how: MutableUpdate) {
        val old = sub.torrentId
        val replace = how == MutableUpdate.REPLACE && old.isNotEmpty() && host.inList(old)
        // a version that came while the one before had no files yet: that one, never complete, leaves
        // now; the torrent the user had (still waiting to leave) is the one replaced, in its folder
        val waiting = sub.replaces.takeIf { it.isNotEmpty() && host.inList(it) }
        val first = if (replace && waiting != null) waiting else old
        val id = host.add(infoHash, sub.name, if (replace) host.savePathOf(first) else null)
        val middle = waiting != null && old != id && old != waiting
        if (replace && middle) host.removeKeepingFiles(old)
        val leaves = when {
            replace && id != first -> first
            else -> waiting.orEmpty()
        }
        update(sub.key) { it.copy(infoHash = infoHash, seq = seq, torrentId = id, checkedAt = clock(), problem = "", pending = "", pendingSeq = -1, replaces = leaves) }
        settleLocked()
    }

    /**
     * The old torrents a [MutableUpdate.REPLACE] waits to take out of the list, once their new
     * version has its files (called every minute by the engine). Their files stay.
     */
    suspend fun settle() = busy.withLock { settleLocked() }

    private fun settleLocked() {
        if (!host.running()) return
        renumber()
        release()
    }

    /** The ids the list shows now (a hybrid torrent's changes once its files are known). */
    private fun renumber() {
        for (s in state.value.filter { it.torrentId.isNotEmpty() }) {
            val now = host.currentId(s.torrentId)
            if (now != null && now != s.torrentId) update(s.key) { if (it.torrentId == s.torrentId) it.copy(torrentId = now) else it }
        }
        // the torrent waiting to leave changes too (a hybrid one added by its v1 info-hash): else it would never be found again
        for (s in state.value.filter { it.replaces.isNotEmpty() }) {
            val now = host.currentId(s.replaces)
            if (now != null && now != s.replaces) update(s.key) { if (it.replaces == s.replaces) it.copy(replaces = now) else it }
        }
    }

    /** The old torrents whose new version has its files leave the list (their files stay). */
    private fun release() {
        for (s in state.value.filter { it.replaces.isNotEmpty() }) {
            val ready = s.torrentId.isNotEmpty() && host.inList(s.torrentId) && host.hasFiles(s.torrentId)
            val gone = !host.inList(s.torrentId)
            // never a torrent another link still points at
            val shared = state.value.any { it.key != s.key && it.torrentId.equals(s.replaces, ignoreCase = true) }
            if (ready && !shared) host.removeKeepingFiles(s.replaces)
            if (ready || gone) update(s.key) { if (it.replaces == s.replaces) it.copy(replaces = "") else it }
        }
    }

    companion object {
        /** Shown when the DHT gave no valid item (the page translates it). */
        const val NOTHING = "nothing"

        /** LF-27: wait after a keeping round nobody answered. */
        const val KEEP_RETRY_MS = 10 * 60_000L

        /** Shown when the user took the torrent out of the list: it comes back only with a new version. */
        const val REMOVED = "removed"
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
