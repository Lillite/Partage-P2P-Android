package fr.lillite.partage.core

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.text.Normalizer

/**
 * Searching the DHT indexes of other users of the app, with no server: a user who chose to
 * share their index answers searches from other users found in the app's directory. Each answer
 * is checked here before it is shown: what a peer sends cannot be trusted.
 *
 * Messages (big-endian): request = version, offset (int), limit (short), text (UTF);
 * answer = version, more (bool), count (short), then per entry: hash (20 bytes), name (UTF),
 * size (long), files (int), kind (UTF, may be empty), up to 3 paths (byte count, UTF each).
 */
object SharedIndex {
    const val VERSION = 1
    /** Entries per answer at most. */
    const val PAGE = 300
    const val MAX_TEXT = 200

    data class Request(val text: String, val offset: Int, val limit: Int)

    data class Entry(val hash: String, val name: String, val size: Long, val files: Int, val kind: String? = null, val paths: List<String> = emptyList())

    data class Answer(val entries: List<Entry>, val more: Boolean)

    fun encodeRequest(r: Request): ByteArray = bytes { o ->
        o.writeByte(VERSION); o.writeInt(r.offset.coerceAtLeast(0)); o.writeShort(r.limit.coerceIn(1, PAGE)); o.writeUTF(r.text.take(MAX_TEXT))
    }

    fun decodeRequest(b: ByteArray): Request? = runCatching {
        DataInputStream(b.inputStream()).use { i ->
            if (i.readUnsignedByte() != VERSION) return null
            val offset = i.readInt()
            val limit = i.readUnsignedShort()
            val text = i.readUTF()
            if (offset !in 0..1_000_000 || limit !in 1..PAGE || text.isBlank() || text.length > MAX_TEXT) null else Request(text, offset, limit)
        }
    }.getOrNull()

    /** Answers stay under this size; entries that do not fit are left for the next page. */
    const val MAX_ANSWER = 64 * 1024

    fun encodeAnswer(a: Answer): ByteArray {
        val body = ByteArrayOutputStream()
        var count = 0
        DataOutputStream(body).use { o ->
            for (e in a.entries.take(PAGE)) {
                val one = bytes { x ->
                    x.write(hex(e.hash))
                    x.writeUTF(e.name.take(300)); x.writeLong(e.size); x.writeInt(e.files); x.writeUTF(e.kind.orEmpty().take(20))
                    val paths = e.paths.take(3)
                    x.writeByte(paths.size); paths.forEach { x.writeUTF(it.take(200)) }
                }
                if (body.size() + one.size > MAX_ANSWER - 8) break
                o.write(one)
                count++
            }
        }
        val more = a.more || count < a.entries.size.coerceAtMost(PAGE)
        return bytes { o -> o.writeByte(VERSION); o.writeBoolean(more); o.writeShort(count); o.write(body.toByteArray()) }
    }

    /** Null when the answer is malformed (the peer is then ignored for this search). */
    fun decodeAnswer(b: ByteArray): Answer? = runCatching {
        if (b.size > MAX_ANSWER) return null
        DataInputStream(b.inputStream()).use { i ->
            if (i.readUnsignedByte() != VERSION) return null
            val more = i.readBoolean()
            val n = i.readUnsignedShort()
            if (n > PAGE) return null
            val list = ArrayList<Entry>(n)
            repeat(n) {
                val h = ByteArray(20).also { i.readFully(it) }
                val name = i.readUTF(); val size = i.readLong(); val files = i.readInt(); val kind = i.readUTF()
                val paths = List(i.readUnsignedByte().coerceAtMost(3)) { i.readUTF() }
                list += Entry(h.joinToString("") { "%02x".format(it) }, name, size, files, kind.ifEmpty { null }, paths)
            }
            Answer(list, more)
        }
    }.getOrNull()

    /**
     * What a peer's answer may contain: entries that hold every word searched (in the name or a
     * path), with a sane size and name, never a banned name, each hash once.
     */
    fun validate(entries: List<Entry>, text: String): List<Entry> {
        val terms = norm(text).split(' ').filter { it.isNotEmpty() }
        val seen = HashSet<String>()
        return entries.filter { e ->
            e.hash.length == 40 && e.hash != "0".repeat(40) && seen.add(e.hash) &&
                e.name.isNotBlank() && e.size in 1..(1L shl 50) && e.files in 1..1_000_000 &&
                terms.all { t -> norm(e.name + " " + e.paths.joinToString(" ")).contains(t) } &&
                !Classifier.classify(e.name).banned && e.paths.none { Classifier.classify(it).banned }
        }
    }

    /** Answers a request with [search] (the local index); null when the request is malformed. */
    fun serve(request: ByteArray, search: (text: String, limit: Int, offset: Int) -> List<Entry>): ByteArray? {
        val r = decodeRequest(request) ?: return null
        val found = search(r.text, r.limit + 1, r.offset)
        return encodeAnswer(Answer(found.take(r.limit), found.size > r.limit))
    }

    /** At most [perMinute] requests a minute from one peer: answering costs the phone's battery. */
    class RateLimit(private val perMinute: Int = 20) {
        private val times = HashMap<String, ArrayDeque<Long>>()
        @Synchronized fun allow(peer: String, now: Long = System.currentTimeMillis()): Boolean {
            if (times.size > 5000) times.clear()
            val q = times.getOrPut(peer) { ArrayDeque() }
            while (q.isNotEmpty() && now - q.first() > 60_000) q.removeFirst()
            if (q.size >= perMinute) return false
            q.addLast(now)
            return true
        }
    }

    internal fun norm(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    private fun hex(h: String): ByteArray = ByteArray(20) { h.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private inline fun bytes(f: (DataOutputStream) -> Unit): ByteArray =
        ByteArrayOutputStream().also { DataOutputStream(it).use(f) }.toByteArray()
}

/** Another user of the app who shares their index; [ask] sends a request and returns the answer. */
interface IndexPeer {
    val id: String
    suspend fun ask(request: ByteArray): ByteArray
}

/**
 * The shared indexes as one search source. Each page asks every peer for the same offset; a
 * torrent given by several peers counts once, with the number of peers as its trust. Peers that
 * answer nonsense or too slowly are dropped for the rest of the search.
 */
class RemoteIndexSource(
    private val peers: suspend () -> List<IndexPeer>,
    private val maxPeers: Int = 8,
    private val timeoutMillis: Long = 12_000,
) : PagedSearchSource {
    override val name = "Index partagés (Partage P2P)"
    override val network = NetworkId.BITTORRENT

    override fun pager(query: SearchQuery): SearchPager = object : SearchPager {
        /** Where each peer is in its results: answers may be cut short to stay small. */
        private val offsets = HashMap<String, Int>()
        private var asked: List<IndexPeer>? = null
        private val dropped = HashSet<String>()
        private val done = HashSet<String>()
        private val shown = HashSet<String>()

        override suspend fun next(emit: suspend (SearchHit) -> Unit): Boolean {
            val list = asked ?: peers().take(maxPeers).also { asked = it }
            val active = list.filter { it.id !in dropped && it.id !in done }
            if (active.isEmpty()) return false
            val answers = coroutineScope {
                active.map { p ->
                    val req = SharedIndex.encodeRequest(SharedIndex.Request(query.plainText, offsets[p.id] ?: 0, SharedIndex.PAGE))
                    async { p to withTimeoutOrNull(timeoutMillis) { runCatching { p.ask(req) }.getOrNull() } }
                }.map { it.await() }
            }
            val votes = LinkedHashMap<String, Pair<SharedIndex.Entry, Int>>()
            for ((p, bytes) in answers) {
                val a = bytes?.let { SharedIndex.decodeAnswer(it) }
                if (a == null) { dropped += p.id; continue }
                val ok = SharedIndex.validate(a.entries, query.plainText)
                // A peer whose answer is mostly made of entries that do not match is not believed at all.
                if (a.entries.size >= 10 && ok.size * 2 < a.entries.size) { dropped += p.id; continue }
                if (!a.more || a.entries.isEmpty()) done += p.id
                offsets[p.id] = (offsets[p.id] ?: 0) + a.entries.size
                ok.forEach { e -> votes[e.hash] = votes[e.hash]?.let { it.first to it.second + 1 } ?: (e to 1) }
            }
            // Torrents given by several users first: a better sign than one alone.
            for ((hash, v) in votes.entries.sortedByDescending { it.value.second }.map { it.key to it.value }) {
                if (!shown.add(hash)) continue
                val e = v.first
                val id = Links.btih(hash) ?: continue
                emit(SearchHit(
                    title = e.name, size = e.size, network = NetworkId.BITTORRENT, origin = name, id = id,
                    link = "magnet:?xt=urn:btih:$hash&dn=" + java.net.URLEncoder.encode(e.name, "UTF-8"),
                ))
            }
            return list.any { it.id !in dropped && it.id !in done }
        }
    }
}
