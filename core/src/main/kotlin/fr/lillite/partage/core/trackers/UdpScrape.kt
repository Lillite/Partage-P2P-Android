package fr.lillite.partage.core.trackers

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.security.SecureRandom

/**
 * RS-27: the UDP tracker scrape (BEP 15, with the BEP 48 fields): seeds, completed downloads and
 * leechers of up to [MAX_HASHES] torrents in one packet, so a page of results gets its sources in
 * one request per tracker. Plain blocking sockets: the caller runs it off the screen's thread.
 *
 * Polite by construction: one connect then one scrape packet per call and per tracker (more only
 * for more than 74 hashes), a timeout of [timeoutMs] per try and [tries] tries, as BEP 15 asks
 * (it allows far more: 15 × 2ⁿ s); never an address of the local or reserved networks, unless
 * [allow] says so (tests).
 */
object UdpScrape {
    /** BEP 15: at most 74 info-hashes in one scrape packet (the answer must fit in 1 500 bytes). */
    const val MAX_HASHES = 74
    private const val PROTOCOL_ID = 0x41727101980L
    private const val CONNECT = 0
    private const val SCRAPE = 2
    private const val ERROR = 3
    private val random = SecureRandom()

    /** What a tracker says of one torrent. */
    data class Counts(val seeders: Int, val completed: Int, val leechers: Int)

    /**
     * Scrapes [hashes] (40 hex characters each) at [tracker] (`udp://host:port/…`): the torrents the
     * tracker knows, by hash. Empty when the tracker does not answer or refuses; an address that is
     * not a public UDP tracker gives nothing either.
     */
    fun scrape(
        tracker: String,
        hashes: List<String>,
        timeoutMs: Int = 3_000,
        tries: Int = 2,
        resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
        allow: (InetAddress) -> Boolean = { !TrackerProbe.isReserved(it) },
    ): Map<String, Counts> {
        fr.lillite.partage.core.net.NetGuard.check() // before the name is asked
        val wanted = hashes.map { it.lowercase() }.filter { HEX40.matches(it) }.distinct()
        val to = if (wanted.isEmpty()) null else target(tracker, resolve, allow)
        if (to == null) return emptyMap()
        val out = HashMap<String, Counts>()
        DatagramSocket().use { s ->
            s.soTimeout = timeoutMs
            val conn = connect(s, to, tries)
            if (conn != null) {
                for (chunk in wanted.chunked(MAX_HASHES)) out.putAll(scrapeChunk(s, to, conn, chunk, tries)?.filterValues(::hasSource) ?: break)
            }
        }
        return out
    }

    /**
     * RS-104: what a tracker answered for [hashes], all zeros included (it knows no source of
     * them), whether it refused (an error answer: never asked again by a polite caller) and whether
     * it answered at all. [go] is asked before each packet (the route may change meanwhile), and
     * [gapMs] is left between two scrape packets.
     */
    data class Outcome(val counts: Map<String, Counts>, val refused: Boolean, val answered: Boolean)

    @Suppress("LongParameterList")
    fun scrapeAll(
        tracker: String,
        hashes: List<String>,
        timeoutMs: Int = 3_000,
        tries: Int = 2,
        gapMs: Long = 0,
        go: () -> Boolean = { true },
        resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
        allow: (InetAddress) -> Boolean = { !TrackerProbe.isReserved(it) },
    ): Outcome {
        fr.lillite.partage.core.net.NetGuard.check()
        val wanted = hashes.map { it.lowercase() }.filter { HEX40.matches(it) }.distinct()
        val to = if (wanted.isEmpty() || !go()) null else target(tracker, resolve, allow)
        if (to == null) return Outcome(emptyMap(), refused = false, answered = false)
        val out = HashMap<String, Counts>()
        var refused = false
        var answered = false
        DatagramSocket().use { s ->
            s.soTimeout = timeoutMs
            val conn = connectAnswer(s, to, tries)
            refused = conn.refused
            answered = conn.answered
            if (conn.id != null) {
                for ((i, chunk) in wanted.chunked(MAX_HASHES).withIndex()) {
                    if (i > 0 && gapMs > 0) Thread.sleep(gapMs)
                    // the route closed, a refusal or a silence: no packet more
                    val r = if (go()) chunkAnswer(s, to, conn.id, chunk, tries) else null
                    if (r?.refused == true) refused = true
                    out.putAll(r?.counts ?: break)
                }
            }
        }
        return Outcome(out, refused, answered)
    }

    private fun hasSource(c: Counts) = c.seeders > 0 || c.leechers > 0

    private class Connected(val id: Long?, val refused: Boolean, val answered: Boolean)

    private class Chunk(val counts: Map<String, Counts>?, val refused: Boolean)

    private fun connectAnswer(s: DatagramSocket, to: InetSocketAddress, tries: Int): Connected {
        val tx = random.nextInt()
        val msg = ByteBuffer.allocate(16).putLong(PROTOCOL_ID).putInt(CONNECT).putInt(tx).array()
        val r = exchange(s, to, msg, tries) { it.size >= 8 && ByteBuffer.wrap(it, 4, 4).int == tx } ?: return Connected(null, refused = false, answered = false)
        val action = ByteBuffer.wrap(r).int
        if (action == ERROR) return Connected(null, refused = true, answered = true)
        return Connected(if (action == CONNECT && r.size >= 16) ByteBuffer.wrap(r, 8, 8).long else null, refused = false, answered = true)
    }

    private fun chunkAnswer(s: DatagramSocket, to: InetSocketAddress, conn: Long, chunk: List<String>, tries: Int): Chunk {
        val tx = random.nextInt()
        val msg = ByteBuffer.allocate(16 + 20 * chunk.size).putLong(conn).putInt(SCRAPE).putInt(tx)
        chunk.forEach { msg.put(unhex(it)) }
        val r = exchange(s, to, msg.array(), tries) { it.size >= 8 && ByteBuffer.wrap(it, 4, 4).int == tx } ?: return Chunk(null, refused = false)
        if (ByteBuffer.wrap(r).int == ERROR) return Chunk(null, refused = true)
        return Chunk(entries(r, chunk), refused = false)
    }

    /** The public address of a `udp://` tracker, or null (another scheme, unknown name, local address only). */
    private fun target(tracker: String, resolve: (String) -> List<InetAddress>, allow: (InetAddress) -> Boolean): InetSocketAddress? {
        val t = TrackerUrl.parse(tracker)?.takeIf { it.scheme == "udp" } ?: return null
        val addr = runCatching { resolve(t.host.trim('[', ']')) }.getOrDefault(emptyList())
            .sortedBy { if (it is java.net.Inet4Address) 0 else 1 }.firstOrNull(allow)
        return addr?.let { InetSocketAddress(it, t.port) }
    }

    private fun connect(s: DatagramSocket, to: InetSocketAddress, tries: Int): Long? {
        val tx = random.nextInt()
        val msg = ByteBuffer.allocate(16).putLong(PROTOCOL_ID).putInt(CONNECT).putInt(tx).array()
        // an error answer (action 3: 8 bytes and a message) ends the wait too, instead of a second try
        val r = exchange(s, to, msg, tries) { it.size >= 8 && ByteBuffer.wrap(it, 4, 4).int == tx } ?: return null
        val b = ByteBuffer.wrap(r)
        val ok = b.int == CONNECT && r.size >= 16
        b.int
        return if (ok) b.long else null
    }

    private fun scrapeChunk(s: DatagramSocket, to: InetSocketAddress, conn: Long, chunk: List<String>, tries: Int): Map<String, Counts>? {
        val tx = random.nextInt()
        val msg = ByteBuffer.allocate(16 + 20 * chunk.size).putLong(conn).putInt(SCRAPE).putInt(tx)
        chunk.forEach { msg.put(unhex(it)) }
        val r = exchange(s, to, msg.array(), tries) { it.size >= 8 && ByteBuffer.wrap(it, 4, 4).int == tx } ?: return null
        // an unknown torrent is all zeros, a finished one without peers has no source: the caller decides
        return entries(r, chunk)
    }

    /** One 12-byte entry per hash, in the order asked; a short answer gives the first ones only; null if not a scrape answer. */
    private fun entries(r: ByteArray, chunk: List<String>): Map<String, Counts>? {
        val b = ByteBuffer.wrap(r)
        val action = b.int
        b.int
        if (action != SCRAPE) return null
        val out = HashMap<String, Counts>()
        for (h in chunk) {
            if (b.remaining() < 12) break
            val c = Counts(seeders = b.int, completed = b.int, leechers = b.int)
            out[h] = Counts(c.seeders.coerceAtLeast(0), c.completed.coerceAtLeast(0), c.leechers.coerceAtLeast(0))
        }
        return out
    }

    private fun exchange(s: DatagramSocket, to: InetSocketAddress, msg: ByteArray, tries: Int, mine: (ByteArray) -> Boolean): ByteArray? {
        val buf = ByteArray(2048)
        val wait = s.soTimeout.coerceAtLeast(1)
        repeat(tries.coerceAtLeast(1)) {
            s.send(DatagramPacket(msg, msg.size, to))
            // one wait per try, whatever stray packets arrive meanwhile
            val until = System.nanoTime() + wait * 1_000_000L
            try {
                while (true) {
                    val left = ((until - System.nanoTime()) / 1_000_000L).toInt()
                    if (left <= 0) break
                    s.soTimeout = left
                    // a new packet each time: a reused one keeps the length of the last packet read
                    val p = DatagramPacket(buf, buf.size)
                    s.receive(p)
                    val got = buf.copyOf(p.length)
                    // only the tracker's answer to this very request (its transaction id)
                    if (p.address == to.address && p.port == to.port && mine(got)) return got
                }
            } catch (_: SocketTimeoutException) {
                // next try
            } finally {
                s.soTimeout = wait
            }
        }
        return null
    }

    private val HEX40 = Regex("[0-9a-f]{40}")

    private fun unhex(h: String) = ByteArray(20) { i -> h.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
}
