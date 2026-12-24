package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import org.dkf.jed2k.kad.DhtTracker
import org.dkf.jed2k.kad.PublishListener
import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.kad.KadId
import org.dkf.jed2k.protocol.kad.KadSearchEntry
import org.dkf.jed2k.protocol.tag.Tag
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** How other clients can reach us, which decides the source type we publish. */
sealed interface KadReach {
    /** TCP port open: type 1 (4 above 4 GiB). */
    data object Open : KadReach
    /** TCP firewalled but Kad UDP open: type 6, the downloader asks us to call back over UDP. */
    data object DirectCallback : KadReach
    /** Firewalled with a buddy who relays callbacks: type 3 (5 above 4 GiB). */
    data class Buddy(val ip: Int, val udpPort: Int, val buddyHashHex: String) : KadReach
    /** Nobody can reach us: eMule publishes nothing, nor do we. */
    data object Unreachable : KadReach
}

/** What a source entry needs to say about us. */
data class KadMe(
    val clientHash: Hash,
    val tcpPort: Int,
    val kadPort: Int,
    /** eMule connect options (TAG_ENCRYPTION): bit 0 supported, 1 requested, 2 required. */
    val cryptOptions: Int,
    val reach: KadReach,
    /** Partage P2P tags (IPv6, NAT traversal); other clients ignore them. */
    val extra: List<Tag> = emptyList(),
)

data class KadPublishStats(
    val keywords: Int,
    val keywordsPublished: Int,
    val sources: Int,
    val sourcesPublished: Int,
    val notes: Int,
    val notesPublished: Int,
    val running: Int,
    /** Last stores, most recent first: kind, key (keyword or file name), nodes that stored it. */
    val recent: List<KadPublishEvent>,
)

data class KadPublishEvent(val kind: KadPublishKind, val key: String, val stored: Int, val asked: Int, val at: Long)

enum class KadPublishKind { KEYWORD, SOURCE, NOTES }

/**
 * Publishes our shared files on Kad as eMule does (CSharedFileList::Publish):
 * every 2 s at most one new store of each kind, at most 2 keyword, 3 source and 1 notes
 * stores at a time; keywords and notes again after 24 h, sources after 5 h (the time
 * nodes keep them). Keywords are the words of the name without its extension, 3 UTF-8
 * bytes or more, lower case; up to 50 files per keyword store, rotating when there are more.
 */
class KadPublisher(
    dataDir: File,
    private val tracker: () -> DhtTracker?,
    private val files: () -> List<KnownFile>,
    private val me: () -> KadMe?,
    private val now: () -> Long = { System.currentTimeMillis() },
    /** Media details of a file (MD4 hex), published with its keywords as eMule does. */
    private val media: (String) -> MediaInfo? = { null },
    /** RS-44: the file's verified AICH root (20 bytes), published with its keywords to Kad 9+ nodes. */
    private val aich: (KnownFile) -> ByteArray? = { null },
) {
    private val stateFile = File(dataDir, "kad-publish.tsv")
    /** "k:<keyword>", "s:<md4>", "n:<md4>" → next publish time (ms). */
    private val next = ConcurrentHashMap<String, Long>()
    /** Keyword → offset of the next 50 files to publish. */
    private val rotation = HashMap<String, Int>()
    /** Key → time of the last store that at least one node acknowledged (this run only). */
    private val stored = ConcurrentHashMap<String, Long>()
    private val running = Array(3) { AtomicInteger() }
    private val recent = ArrayDeque<KadPublishEvent>()
    private var lastStart = LongArray(3)
    private var keywordCursor = 0
    private var fileCursor = 0
    private var notesCursor = 0
    @Volatile private var dirty = false
    @Volatile var enabled = true
    /** Live contacts needed before publishing (eMule waits to be "connected" to Kad). */
    @Volatile var minContacts = MIN_CONTACTS

    init {
        runCatching {
            if (stateFile.isFile) stateFile.readLines().forEach { l ->
                val i = l.lastIndexOf('\t')
                if (i > 0) l.substring(i + 1).toLongOrNull()?.let { next[l.substring(0, i)] = it }
            }
        }
    }

    /** Called about every second by the engine. */
    fun tick() {
        if (!enabled) return
        val t = tracker() ?: return
        if (runCatching { t.routingTableSize.left }.getOrDefault(0) < minContacts) return
        val m = me() ?: return
        if (m.reach == KadReach.Unreachable) return
        val list = files()
        if (list.isEmpty()) return
        val time = now()
        if (running[0].get() < MAX_RUNNING[0] && time - lastStart[0] >= INTERVAL) publishNextKeyword(t, list, time)
        if (running[1].get() < MAX_RUNNING[1] && time - lastStart[1] >= INTERVAL) publishNextSource(t, m, list, time)
        if (running[2].get() < MAX_RUNNING[2] && time - lastStart[2] >= INTERVAL) publishNextNotes(t, list, time)
    }

    /** Forget the schedule, e.g. after our address or port changed: everything is published again. */
    fun reset() {
        next.clear()
        dirty = true
    }

    /** Our address changed: the source entries (which hold it) go out again; keywords do not. */
    fun resetSources() {
        next.keys.removeIf { it.startsWith("s:") }
        dirty = true
    }

    /** Publish this file again soon (its notes changed, or it was just shared). */
    fun touch(md4Hex: String) {
        next.remove("s:$md4Hex")
        next.remove("n:$md4Hex")
        dirty = true
    }

    fun stats(): KadPublishStats {
        val list = files()
        val kw = keywordsOf(list)
        val time = now()
        fun published(k: String): Boolean {
            val at = stored[k] ?: return false
            val period = when (k[0]) { 'k' -> KEYWORD_REPUBLISH; 's' -> SOURCE_REPUBLISH; else -> NOTES_REPUBLISH }
            return time - at < period
        }
        val withNotes = list.filter { hasNotes(it) }
        return KadPublishStats(
            keywords = kw.size,
            keywordsPublished = kw.keys.count { published("k:$it") },
            sources = list.size,
            sourcesPublished = list.count { published("s:${it.md4Hex}") },
            notes = withNotes.size,
            notesPublished = withNotes.count { published("n:${it.md4Hex}") },
            running = running.sumOf { it.get() },
            recent = synchronized(recent) { recent.toList() },
        )
    }

    fun save() {
        if (!dirty) return
        dirty = false
        runCatching {
            val time = now()
            stateFile.parentFile?.mkdirs()
            val tmp = File(stateFile.path + ".tmp")
            tmp.writeText(next.entries.filter { it.value > time }.joinToString("") { "${it.key}\t${it.value}\n" })
            if (!tmp.renameTo(stateFile)) { stateFile.delete(); tmp.renameTo(stateFile) }
        }
    }

    // ---- keywords ----

    private fun publishNextKeyword(t: DhtTracker, list: List<KnownFile>, time: Long) {
        val kw = keywordsOf(list)
        if (kw.isEmpty()) return
        val keys = kw.keys.sorted()
        for (i in keys.indices) {
            val key = keys[(keywordCursor + i) % keys.size]
            if ((next["k:$key"] ?: 0) > time) continue
            keywordCursor = (keywordCursor + i + 1) % keys.size
            val refs = kw.getValue(key)
            val from = (rotation[key] ?: 0).let { if (it >= refs.size) 0 else it }
            val chunk = refs.drop(from).take(FILES_PER_KEYWORD)
            val more = from + chunk.size < refs.size
            rotation[key] = if (more) from + chunk.size else 0
            val entries = chunk.map { keywordEntry(it) }
            start(0, KadPublishKind.KEYWORD, key, "k:$key", if (more) 0L else KEYWORD_REPUBLISH) { l ->
                t.publishKeyword(key, entries, l)
            }
            return
        }
    }

    internal fun keywordEntry(f: KnownFile): KadSearchEntry {
        val e = KadSearchEntry(KadId(Hash.fromBytes(f.md4)))
        e.info.add(Tag.tag(Tag.TAG_FILENAME, null, f.name))
        e.info.add(Tag.varInt(Tag.TAG_FILESIZE, f.size))
        e.info.add(Tag.varInt(Tag.TAG_SOURCES, 1))
        kadFileType(f.name).takeIf { it.isNotEmpty() }?.let { e.info.add(Tag.tag(Tag.TAG_FILETYPE, null, it)) }
        media(f.md4Hex)?.let { m ->
            runCatching {
                if (m.artist.isNotEmpty()) e.info.add(Tag.tag(Tag.TAG_MEDIA_ARTIST, null, m.artist))
                if (m.album.isNotEmpty()) e.info.add(Tag.tag(Tag.TAG_MEDIA_ALBUM, null, m.album))
                if (m.title.isNotEmpty()) e.info.add(Tag.tag(Tag.TAG_MEDIA_TITLE, null, m.title))
                if (m.lengthSec > 0) e.info.add(Tag.varInt(Tag.TAG_MEDIA_LENGTH, m.lengthSec.toLong()))
                if (m.bitrateKbps > 0) e.info.add(Tag.varInt(Tag.TAG_MEDIA_BITRATE, m.bitrateKbps.toLong()))
                if (m.codec.isNotEmpty()) e.info.add(Tag.tag(Tag.TAG_MEDIA_CODEC, null, m.codec))
            }
        }
        // eMule's last tag; the publish leaves it out for nodes older than Kad 9 (Publish.requestFor)
        aich(f)?.takeIf { it.size == Aich.HASH }?.let { e.info.add(Tag.bsob(Tag.TAG_KADAICHHASHPUB, it)) }
        return e
    }

    // ---- sources ----

    private fun publishNextSource(t: DhtTracker, m: KadMe, list: List<KnownFile>, time: Long) {
        for (i in list.indices) {
            val f = list[(fileCursor + i) % list.size]
            if ((next["s:${f.md4Hex}"] ?: 0) > time) continue
            fileCursor = (fileCursor + i + 1) % list.size
            val entry = sourceEntry(f, m) ?: return
            start(1, KadPublishKind.SOURCE, f.name, "s:${f.md4Hex}", SOURCE_REPUBLISH) { l ->
                t.publishSource(Hash.fromBytes(f.md4), entry, l)
            }
            return
        }
    }

    private fun sourceEntry(f: KnownFile, m: KadMe): KadSearchEntry? {
        val e = KadSearchEntry(KadId(m.clientHash))
        val large = f.size > 0xFFFFFFFFL
        when (val r = m.reach) {
            KadReach.Open -> e.info.add(Tag.varInt(Tag.TAG_SOURCETYPE, if (large) 4 else 1))
            KadReach.DirectCallback -> e.info.add(Tag.varInt(Tag.TAG_SOURCETYPE, 6))
            is KadReach.Buddy -> {
                e.info.add(Tag.varInt(Tag.TAG_SOURCETYPE, if (large) 5 else 3))
                e.info.add(Tag.varInt(Tag.TAG_SERVERIP, r.ip.toLong() and 0xFFFFFFFFL))
                e.info.add(Tag.varInt(Tag.TAG_SERVERPORT, r.udpPort.toLong()))
                e.info.add(Tag.tag(Tag.TAG_BUDDYHASH, null, r.buddyHashHex))
            }
            KadReach.Unreachable -> return null
        }
        e.info.add(Tag.varInt(Tag.TAG_SOURCEPORT, m.tcpPort.toLong()))
        e.info.add(Tag.tag(Tag.TAG_SOURCEUPORT, null, m.kadPort.toShort()))
        e.info.add(Tag.varInt(Tag.TAG_FILESIZE, f.size))
        e.info.add(Tag.tag(Tag.TAG_ENCRYPTION, null, m.cryptOptions.toByte()))
        e.info.addAll(m.extra)
        return e
    }

    // ---- notes ----

    private fun publishNextNotes(t: DhtTracker, list: List<KnownFile>, time: Long) {
        val withNotes = list.filter { hasNotes(it) }
        for (i in withNotes.indices) {
            val f = withNotes[(notesCursor + i) % withNotes.size]
            if ((next["n:${f.md4Hex}"] ?: 0) > time) continue
            notesCursor = (notesCursor + i + 1) % withNotes.size
            val e = KadSearchEntry(t.self)
            e.info.add(Tag.tag(Tag.TAG_FILENAME, null, f.name))
            if (f.rating > 0) e.info.add(Tag.varInt(Tag.TAG_FILERATING, f.rating.toLong()))
            if (f.comment.isNotEmpty()) e.info.add(Tag.tag(Tag.TAG_DESCRIPTION, null, f.comment))
            e.info.add(Tag.varInt(Tag.TAG_FILESIZE, f.size))
            start(2, KadPublishKind.NOTES, f.name, "n:${f.md4Hex}", NOTES_REPUBLISH) { l ->
                t.publishNotes(Hash.fromBytes(f.md4), e, l)
            }
            return
        }
    }

    // ---- common ----

    private fun start(kind: Int, k: KadPublishKind, label: String, key: String, republish: Long, call: (PublishListener) -> Unit) {
        val time = now()
        lastStart[kind] = time
        // Marked now so the same entry is not started twice while the store runs.
        next[key] = time + RUNNING_GUARD
        running[kind].incrementAndGet()
        val listener = PublishListener { _, stored, asked ->
            running[kind].decrementAndGet()
            val at = now()
            if (stored > 0) this.stored[key] = at
            // Nobody stored it: try again sooner than the full period.
            next[key] = at + if (stored > 0) republish else RETRY_FAILED
            dirty = true
            synchronized(recent) {
                recent.addFirst(KadPublishEvent(k, label, stored, asked, at))
                while (recent.size > RECENT) recent.removeLast()
            }
            Journal.debug(TAG) { "Kad : ${k.name.lowercase()} « $label » stocké sur $stored/$asked nœud(s)" }
        }
        try {
            call(listener)
        } catch (e: Exception) {
            running[kind].decrementAndGet()
            next[key] = time + RETRY_FAILED
            Journal.w(TAG, "Publication Kad impossible : ${e.message}")
        }
    }

    companion object {
        private const val TAG = "eMule Kad"
        const val MIN_CONTACTS = 5
        private const val INTERVAL = 2_000L
        private val MAX_RUNNING = intArrayOf(2, 3, 1)
        const val FILES_PER_KEYWORD = 50
        const val KEYWORD_REPUBLISH = 24 * 3600_000L
        const val SOURCE_REPUBLISH = 5 * 3600_000L
        const val NOTES_REPUBLISH = 24 * 3600_000L
        private const val RETRY_FAILED = 30 * 60_000L
        private const val RUNNING_GUARD = 5 * 60_000L
        private const val RECENT = 30
        private const val INVALID = " ()[]{}<>,._-!?:;\\/\""

        fun hasNotes(f: KnownFile) = f.rating > 0 || f.comment.isNotEmpty()

        /** eMule's CSearchManager::GetWords: words of 3 UTF-8 bytes or more, lower case, no duplicates. */
        fun words(text: String): List<String> {
            val out = LinkedHashSet<String>()
            var cur = StringBuilder()
            fun flush() {
                if (cur.isNotEmpty() && cur.toString().toByteArray(Charsets.UTF_8).size >= 3) out += cur.toString().lowercase()
                cur = StringBuilder()
            }
            for (c in text) if (INVALID.indexOf(c) >= 0) flush() else cur.append(c)
            flush()
            return out.toList()
        }

        /** The name without its extension, as aMule's GuessAndRemoveExt does. */
        fun stripExtension(name: String): String {
            fun ext(n: String) = n.substringAfterLast('.', "").takeIf { n.contains('.') } ?: ""
            fun drop(n: String) = n.substringBeforeLast('.')
            val e = ext(name).lowercase()
            return when {
                e == "gz" || e == "bz2" -> drop(name).let { if (ext(it).lowercase() == "tar") drop(it) else it }
                e.length == 3 || e in setOf("7z", "rm", "jpeg", "mpeg") -> drop(name)
                else -> name
            }
        }

        fun keywords(name: String): List<String> = words(stripExtension(name))

        fun keywordsOf(list: List<KnownFile>): Map<String, List<KnownFile>> {
            val map = HashMap<String, MutableList<KnownFile>>()
            list.forEach { f -> keywords(f.name).forEach { map.getOrPut(it) { ArrayList() } += f } }
            return map
        }

        /** Kad publishes archives and CD images as "Pro" (aMule's note in PreparePacketForTags). */
        fun kadFileType(name: String): String = when (val t = Ed2kEngine.fileType(name)) {
            "Arc", "Iso" -> "Pro"
            else -> t
        }
    }
}

/** RS-91: a file being downloaded as Kad sees it (its hash, size and name; no part hashes yet). */
fun partialKnown(md4: ByteArray, size: Long, name: String, path: String): KnownFile =
    KnownFile(path = path, name = name, size = size, modified = 0, md4 = md4, parts = emptyList(), aich = null)

/**
 * RS-91: the files Kad publishes: the shared ones first, then the part files not shared yet
 * (a file both shared and downloading is published once); never a file for some people only.
 */
fun kadPublishList(shared: List<KnownFile>, partial: List<KnownFile>, isPrivate: (String) -> Boolean): List<KnownFile> {
    val have = shared.mapTo(HashSet()) { it.md4Hex }
    return (shared + partial.filter { it.md4Hex !in have }.distinctBy { it.md4Hex }).filterNot { isPrivate(it.md4Hex) }
}
