package fr.lillite.partage.tribler

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * LH-3 to LH-5: Tribler's Content Discovery community (content_discovery/community.py, Tribler
 * 8.4). A search goes to [QUERY_PEERS] peers at random, in Tribler's own words; their answers are LZ4
 * frames of signed torrent entries plus their health. We answer the searches of others from [store],
 * which holds only what this network told us (never our own downloads, never a private torrent).
 */
class ContentDiscovery(
    node: Ipv8Node,
    val store: TriblerStore,
    private val answerOthers: () -> Boolean = { true },
    private val version: String = "Partage P2P",
    bootstrap: () -> List<InetSocketAddress> = { Bootstrap.resolve() },
    maxPeers: Int = 30,
) : Community(node, COMMUNITY_ID, bootstrap, maxPeers) {

    /** One search in flight: its number with each peer, what came back. */
    class Search(val text: String, val onResults: (Ipv8Peer, List<TorrentMetadata>) -> Unit) {
        val peersAsked = AtomicInteger()
        val peersAnswered = AtomicInteger()
    }

    private class Pending(val search: Search?, val peerMid: String, val at: Long) {
        var packets = PACKETS_PER_ANSWER
        var answered = false
    }

    private val pending = ConcurrentHashMap<Long, Pending>()
    private val nextId = AtomicInteger(Random.nextInt(1, Int.MAX_VALUE / 2))
    private val serving = AtomicBoolean(false)

    /** The last search sent (LH-11: how many peers it reached and how many answered, never its words on screen). */
    @Volatile var last: Search? = null
        private set

    /** LH-3: sends [text] to up to [QUERY_PEERS] peers; results come through [Search.onResults]. */
    fun search(text: String, onResults: (Ipv8Peer, List<TorrentMetadata>) -> Unit): Search {
        val s = Search(text, onResults)
        last = s
        val fts = ftsQuery(text) ?: return s
        val json = """{"first": 1, "last": 50, "sort_by": null, "sort_desc": true, "hide_xxx": false, "category": null, "txt_filter": ${JsonPrimitive(fts)}}"""
        for (p in peers().shuffled().take(QUERY_PEERS)) {
            if (select(p, json, s)) s.peersAsked.incrementAndGet()
        }
        return s
    }

    private fun select(peer: Ipv8Peer, json: String, search: Search?): Boolean {
        val id = nextId.getAndIncrement().toLong() and 0xFFFFFFFFL
        pending[id] = Pending(search, peer.mid.hex(), System.currentTimeMillis())
        return send(peer, REMOTE_SELECT, WireWriter().u32(id).varlenH(json.toByteArray()).toByteArray())
    }

    /** Peers that never answered a select are dropped, as Tribler does on its timeout. */
    fun expire(now: Long = System.currentTimeMillis()) {
        pending.entries.removeIf { now - it.value.at > ANSWER_TIMEOUT_MS }
    }

    override fun onMessage(id: Int, peer: Ipv8Peer, body: WireReader) {
        when (id) {
            REMOTE_SELECT -> onRemoteSelect(peer, body)
            SELECT_RESPONSE -> onSelectResponse(peer, body)
            HEALTH_REQUEST -> onHealthRequest(peer, body)
            HEALTH -> onHealth(peer, body)
            VERSION_REQUEST -> send(peer, VERSION_RESPONSE, WireWriter().varlenI(version.toByteArray()).varlenI("android".toByteArray()).toByteArray())
            else -> Unit
        }
    }

    private fun onSelectResponse(peer: Ipv8Peer, r: WireReader) {
        val id = r.u32()
        val p = pending[id] ?: return
        if (p.peerMid != peer.mid.hex()) return
        if (--p.packets <= 0) pending.remove(id)
        val blob = r.rest()
        val frame = Lz4Frame.decode(blob)
        val health = runCatching { HealthItems.read(blob, frame.consumed) }.getOrDefault(emptyList())
        val entries = TorrentMetadata.readAll(frame.data).mapIndexedNotNull { i, e ->
            if (!e.valid()) return@mapIndexedNotNull null
            val h = health.getOrNull(i)
            if (h == null) e else e.copy(seeders = h.first, leechers = h.second, lastCheck = h.third)
        }
        if (!p.answered) {
            p.answered = true
            p.search?.peersAnswered?.incrementAndGet()
        }
        store.addAll(entries)
        p.search?.onResults?.invoke(peer, entries)
    }

    /** LH-4: one text search served at a time; 100 results at most; packets of [MAX_PAYLOAD]. */
    private fun onRemoteSelect(peer: Ipv8Peer, r: WireReader) {
        val id = r.u32()
        val q = runCatching { Json.parseToJsonElement(r.varlenH().toString(Charsets.UTF_8)) as JsonObject }.getOrNull() ?: return
        if (!answerOthers()) return
        if (DEPRECATED.any { it in q }) {
            send(peer, SELECT_RESPONSE, WireWriter().u32(id).bytes(Lz4Frame.EMPTY).toByteArray())
            return
        }
        val text = (q["txt_filter"] as? JsonPrimitive)?.contentOrNull
        val infohash = (q["infohash"] as? JsonPrimitive)?.contentOrNull?.let { runCatching { it.unhex() }.getOrNull() }
        if (text != null && !serving.compareAndSet(false, true)) return
        try {
            val first = ((q["first"] as? JsonPrimitive)?.intOrNull ?: 0).coerceAtLeast(0)
            val last = ((q["last"] as? JsonPrimitive)?.intOrNull ?: (first + MAX_RESPONSE)).coerceIn(first, first + MAX_RESPONSE)
            val hideXxx = (q["hide_xxx"] as? JsonPrimitive)?.booleanOrNull == true
            val found = when {
                infohash != null -> listOfNotNull(store.byInfohash(infohash))
                text != null -> store.search(ftsWords(text), limit = last)
                else -> store.recent(last)
            }.let { if (hideXxx) it.filterNot { e -> TriblerStore.looksXxx(e.title) } else it }
                .drop((first - 1).coerceAtLeast(0)).take(last - first + 1)
            sendResults(peer, id, found)
        } finally {
            if (text != null) serving.set(false)
        }
    }

    private fun sendResults(peer: Ipv8Peer, id: Long, entries: List<TorrentMetadata>) {
        if (entries.isEmpty()) {
            send(peer, SELECT_RESPONSE, WireWriter().u32(id).bytes(Lz4Frame.EMPTY).toByteArray())
            return
        }
        var i = 0
        while (i < entries.size) {
            // as entries_to_chunk: the first entry always, then as many as fit
            val chunk = ArrayList<TorrentMetadata>()
            var size = 0
            while (i < entries.size) {
                val n = entries[i].serialized().size + HEALTH_PER_ENTRY
                if (chunk.isNotEmpty() && size + n > MAX_PAYLOAD) break
                chunk += entries[i++]
                size += n
            }
            val blob = Lz4Frame.encode(chunk.fold(ByteArray(0)) { a, e -> a + e.serialized() }) + HealthItems.write(chunk)
            send(peer, SELECT_RESPONSE, WireWriter().u32(id).bytes(blob).toByteArray())
        }
    }

    // LH-5: torrent health, both ways
    private fun onHealthRequest(peer: Ipv8Peer, r: WireReader) {
        val type = r.u8()
        if (!answerOthers()) return
        val alive = store.alive()
        val chosen = if (type == HEALTH_POPULAR) alive.sortedByDescending { it.seeders + it.leechers }.take(HEALTH_COUNT) else alive.shuffled().take(HEALTH_COUNT)
        send(peer, HEALTH, healthPayload(type, chosen))
    }

    private fun onHealth(peer: Ipv8Peer, r: WireReader) {
        r.u8()
        val n = r.u8()
        val unknown = ArrayList<ByteArray>()
        repeat(n) {
            val ih = r.bytes(20)
            val seeders = r.u32().toInt()
            val leechers = r.u32().toInt()
            val ts = r.u64()
            r.utf8H()
            if (!store.updateHealth(ih, seeders, leechers, ts)) unknown += ih
        }
        // as Tribler: a torrent heard of for the first time is asked of the peer that named it
        for (ih in unknown.take(HEALTH_COUNT)) select(peer, """{"infohash": "${ih.hex()}", "last": 1}""", null)
    }

    private fun healthPayload(type: Int, entries: List<TorrentMetadata>): ByteArray {
        val w = WireWriter().u8(type)
        var size = 0
        val fit = entries.takeWhile { size += it.trackerInfo.length + 38; size <= HEALTH_MAX_BYTES }
        w.u8(fit.size)
        for (e in fit) w.bytes(e.infohash).u32(e.seeders.toLong()).u32(e.leechers.toLong()).u64(e.lastCheck).utf8H(e.trackerInfo)
        return w.toByteArray()
    }

    /** LH-5: what Tribler does every 5 s: tell one peer our health, ask five for theirs. */
    fun gossipHealth() {
        val ps = peers()
        if (ps.isEmpty()) return
        send(ps.random(), HEALTH, healthPayload(HEALTH_RANDOM, store.alive().shuffled().take(HEALTH_COUNT)))
        for (p in ps.shuffled().take(5)) send(p, HEALTH_REQUEST, byteArrayOf(HEALTH_RANDOM.toByte()))
    }

    companion object {
        val COMMUNITY_ID = "9aca62f878969c437da9844cba29a134917e1648".unhex()
        const val HEALTH_REQUEST = 3
        const val HEALTH = 4
        const val VERSION_REQUEST = 101
        const val VERSION_RESPONSE = 102
        const val REMOTE_SELECT = 201
        const val SELECT_RESPONSE = 202
        const val HEALTH_POPULAR = 1
        const val HEALTH_RANDOM = 2
        const val QUERY_PEERS = 20
        const val MAX_RESPONSE = 100
        const val MAX_PAYLOAD = 1300
        private const val PACKETS_PER_ANSWER = 10
        private const val HEALTH_PER_ENTRY = 12
        private const val HEALTH_COUNT = 10
        private const val HEALTH_MAX_BYTES = 1200
        const val ANSWER_TIMEOUT_MS = 15_000L
        private val DEPRECATED = listOf("subscribed", "attribute_ranges", "complete_channel")
        private val WORD = Regex("""[\p{L}\p{M}\p{N}_]+""") // Python's \w, as Tribler's fts_query_re

        /** Tribler's to_fts_query: each word in quotes. */
        fun ftsQuery(text: String): String? = ftsWords(text).takeIf { it.isNotEmpty() }?.joinToString(" ") { "\"$it\"" }

        fun ftsWords(text: String): List<String> = WORD.findAll(text).map { it.value }.toList()

        @Suppress("unused")
        private fun JsonObject.isNull(k: String) = this[k] == null || this[k] is JsonNull || this[k] is JsonArray
    }
}

fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

fun String.unhex(): ByteArray {
    require(length % 2 == 0)
    return ByteArray(length / 2) { substring(2 * it, 2 * it + 2).toInt(16).toByte() }
}
