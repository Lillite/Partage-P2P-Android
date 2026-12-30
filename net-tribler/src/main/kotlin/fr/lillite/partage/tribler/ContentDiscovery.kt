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

    /** Selects that got no answer in time are forgotten (their late packets are then ignored). */
    fun expire(now: Long = System.currentTimeMillis()) {
        pending.entries.removeIf { now - it.value.at > ANSWER_TIMEOUT_MS }
    }

    /** Bytes we may still send each peer address (LH-12: an answer never multiplies what was asked). */
    private class Bucket(var tokens: Double, var at: Long)

    private val buckets = java.util.LinkedHashMap<InetSocketAddress, Bucket>(64, 0.75f, true)

    /**
     * An answer: only to a peer that proved its address (it answered our own walk), and within its
     * budget of [ANSWER_BURST] octets, refilled at [ANSWER_RATE] octets a second.
     */
    private fun answer(peer: Ipv8Peer, msgId: Int, body: ByteArray): Boolean {
        if (!peer.proven) return false
        return spend(peer, body.size + ENVELOPE) && send(peer, msgId, body)
    }

    /** Takes [cost] octets from the budget of [peer]; false, and nothing taken, when it has not that many left. */
    private fun spend(peer: Ipv8Peer, cost: Int): Boolean = synchronized(buckets) {
        val now = System.currentTimeMillis()
        val b = buckets.getOrPut(peer.address) { Bucket(ANSWER_BURST.toDouble(), now) }
        b.tokens = minOf(ANSWER_BURST.toDouble(), b.tokens + (now - b.at) * ANSWER_RATE / 1000.0)
        b.at = now
        while (buckets.size > MAX_BUCKETS) buckets.remove(buckets.keys.first())
        val ok = b.tokens >= cost
        if (ok) b.tokens -= cost
        ok
    }

    /**
     * LH-4: whether a request of [peer] is worth reading the store for (every title is read, on the
     * network's only thread): each costs a little of its budget, whatever it finds.
     */
    private fun mayAsk(peer: Ipv8Peer) = answerOthers() && peer.proven && spend(peer, REQUEST_COST)

    override fun onMessage(id: Int, peer: Ipv8Peer, body: WireReader) {
        when (id) {
            REMOTE_SELECT -> onRemoteSelect(peer, body)
            SELECT_RESPONSE -> onSelectResponse(peer, body)
            HEALTH_REQUEST -> onHealthRequest(peer, body)
            HEALTH -> onHealth(peer, body)
            VERSION_REQUEST -> if (answerOthers()) answer(peer, VERSION_RESPONSE, WireWriter().varlenI(version.toByteArray()).varlenI("android".toByteArray()).toByteArray())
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
        val read = TorrentMetadata.readAll(frame.data)
        // as Tribler: the health goes with the entries only when there is one item for each
        val withHealth = if (health.size == read.size) read.mapIndexed { i, e -> e.copy(seeders = health[i].first, leechers = health[i].second, lastCheck = health[i].third) } else read
        val entries = withHealth.filter { it.valid() }
        if (!p.answered) {
            p.answered = true
            p.search?.peersAnswered?.incrementAndGet()
        }
        store.addAll(entries)
        p.search?.onResults?.invoke(peer, entries)
    }

    /**
     * LH-4: only proven peers, within their byte budget (all requests are read on the node's one
     * thread, so one search is served at a time, as Tribler); 100 results at most.
     */
    private fun onRemoteSelect(peer: Ipv8Peer, r: WireReader) {
        val id = r.u32()
        val q = runCatching { Json.parseToJsonElement(r.varlenH().toString(Charsets.UTF_8)) as JsonObject }.getOrNull() ?: return
        if (!mayAsk(peer)) return
        if (DEPRECATED.any { it in q }) {
            answer(peer, SELECT_RESPONSE, WireWriter().u32(id).bytes(Lz4Frame.EMPTY).toByteArray())
            return
        }
        val text = (q["txt_filter"] as? JsonPrimitive)?.contentOrNull
        val infohash = (q["infohash"] as? JsonPrimitive)?.contentOrNull?.let { runCatching { it.unhex() }.getOrNull() }
        run {
            // as Tribler's get_entries: entries first..last (from 1), MAX_RESPONSE at most
            val first = ((q["first"] as? JsonPrimitive)?.intOrNull ?: 1).coerceIn(1, MAX_INDEX)
            val last = ((q["last"] as? JsonPrimitive)?.intOrNull ?: (first + MAX_RESPONSE - 1)).coerceIn(first, first + MAX_RESPONSE - 1)
            val hideXxx = (q["hide_xxx"] as? JsonPrimitive)?.booleanOrNull == true
            val found = when {
                infohash != null -> listOfNotNull(store.byInfohash(infohash))
                text != null -> store.search(ftsWords(text).distinct(), limit = last)
                else -> store.recent(last)
            }.let { if (hideXxx) it.filterNot { e -> TriblerStore.looksXxx(e.title) } else it }
                .drop(first - 1).take(last - first + 1)
            sendResults(peer, id, found)
        }
    }

    private fun sendResults(peer: Ipv8Peer, id: Long, entries: List<TorrentMetadata>) {
        if (entries.isEmpty()) {
            answer(peer, SELECT_RESPONSE, WireWriter().u32(id).bytes(Lz4Frame.EMPTY).toByteArray())
            return
        }
        // as Tribler's SelectRequest: the asker takes 10 packets per request, never send more
        for (chunk in chunks(entries).take(PACKETS_PER_ANSWER)) {
            if (!answer(peer, SELECT_RESPONSE, WireWriter().u32(id).bytes(blob(chunk)).toByteArray())) break
        }
    }

    // LH-4: each answer packet, envelope included, fits in Packets.MAX_PACKET (an entry too big is never sent)
    private fun blob(chunk: List<TorrentMetadata>) = Lz4Frame.encode(chunk.fold(ByteArray(0)) { a, e -> a + e.serialized() }) + HealthItems.write(chunk)

    internal fun chunks(entries: List<TorrentMetadata>): List<List<TorrentMetadata>> {
        val out = ArrayList<List<TorrentMetadata>>()
        var chunk = ArrayList<TorrentMetadata>()
        for (e in entries) {
            if (packetSize(listOf(e)) > Packets.MAX_PACKET) continue
            if (chunk.isNotEmpty() && packetSize(chunk + e) > Packets.MAX_PACKET) {
                out += chunk
                chunk = ArrayList()
            }
            chunk += e
        }
        if (chunk.isNotEmpty()) out += chunk
        return out
    }

    /** The whole SelectResponse packet for [chunk]: prefix, id, key, number, blob, signature. */
    internal fun packetSize(chunk: List<TorrentMetadata>) =
        Packets.HEADER_LEN + 2 + Ipv8PublicKey.BIN_LEN + 4 + blob(chunk).size + Ipv8PublicKey.SIGNATURE_LEN

    // LH-5: torrent health, both ways
    private fun onHealthRequest(peer: Ipv8Peer, r: WireReader) {
        val type = r.u8()
        if (!mayAsk(peer)) return
        val alive = store.alive()
        val chosen = if (type == HEALTH_POPULAR) alive.sortedByDescending { it.seeders + it.leechers }.take(HEALTH_COUNT) else alive.shuffled().take(HEALTH_COUNT)
        answer(peer, HEALTH, healthPayload(type, chosen))
    }

    private fun onHealth(peer: Ipv8Peer, r: WireReader) {
        // only from a peer whose address is proven: we may ask it back (no spoofed source gets our selects)
        if (!peer.proven) return
        val items = readHealth(r)
        val unknown = items.filterNot { (ih, s, l, ts) -> store.updateHealth(ih, s, l, ts) }.map { it.infohash }
        // as Tribler: a torrent heard of for the first time is asked of the peer that named it
        for (ih in unknown.take(HEALTH_COUNT)) if (pending.size < MAX_PENDING) select(peer, """{"infohash": "${ih.hex()}", "last": 1}""", null)
    }

    /** One item of a HealthPayload. */
    data class Health(val infohash: ByteArray, val seeders: Int, val leechers: Int, val lastCheck: Long, val tracker: String)

    /** LH-5: gossip of health on its own; with « répondre » off we still ask, we never tell. */
    fun gossipHealth() {
        val ps = peers()
        if (ps.isEmpty()) return
        if (answerOthers()) ps.filter { it.proven }.randomOrNull()?.let { answer(it, HEALTH, healthPayload(HEALTH_RANDOM, store.alive().shuffled().take(HEALTH_COUNT))) }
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
        private const val PACKETS_PER_ANSWER = 10
        private const val HEALTH_COUNT = 10
        private const val HEALTH_MAX_BYTES = 1200
        private const val MAX_INDEX = 1_000_000
        /** Per peer address: 32 kB at once, then 8 kB a second (a full answer, 10 packets, is 15 kB at most). */
        const val ANSWER_BURST = 32 * 1024
        const val ANSWER_RATE = 8 * 1024
        private const val MAX_BUCKETS = 1_000
        private const val REQUEST_COST = 256

        /** What an answer adds around its content: prefix, key, signature. */
        private const val ENVELOPE = Packets.HEADER_LEN + Ipv8PublicKey.BIN_LEN + 2 + Ipv8PublicKey.SIGNATURE_LEN

        /** Selects awaiting their answer beyond which the torrents peers name are not asked; our searches always are. */
        internal const val MAX_PENDING = 512

        /**
         * HealthPayload (Tribler payload.py): `u8` type, `u8` count, then each HealthFormat as a
         * nested payload, so `u16` length first (py-ipv8's ListOf of NestedPayload); then raw extra.
         */
        fun healthPayload(type: Int, entries: List<TorrentMetadata>): ByteArray {
            val w = WireWriter().u8(type)
            var size = 0
            // as HealthPayload.create: trackers can be long, 1200 octets of them at most
            val fit = entries.filter { size += it.trackerInfo.length + 38; size <= HEALTH_MAX_BYTES }.take(255)
            w.u8(fit.size)
            for (e in fit) {
                val item = WireWriter().bytes(e.infohash).u32(e.seeders.toLong().coerceAtLeast(0)).u32(e.leechers.toLong().coerceAtLeast(0)).u64(e.lastCheck).utf8H(e.trackerInfo).toByteArray()
                w.varlenH(item)
            }
            return w.toByteArray()
        }

        fun readHealth(r: WireReader): List<Health> {
            r.u8()
            val n = r.u8()
            return List(n) {
                val item = WireReader(r.varlenH())
                Health(item.bytes(20), item.u32().coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), item.u32().coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), item.u64(), item.utf8H())
            }
        }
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
