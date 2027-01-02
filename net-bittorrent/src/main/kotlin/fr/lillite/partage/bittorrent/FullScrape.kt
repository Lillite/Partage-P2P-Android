package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Due
import fr.lillite.partage.core.files.decodeStored
import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.core.i18n.Texts
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.util.PriorityQueue
import java.util.zip.GZIPInputStream

/**
 * RS-57: the full scrape of public HTTP trackers that offer one (opentracker answers a scrape
 * without any info-hash with every torrent it tracks, and its sources). Thousands of live torrents
 * at once for the DHT index, whose metadata is then read from their swarms.
 *
 * Care for the trackers: once a day at most per tracker; a tracker that refuses (an error code,
 * a « failure reason », anything that is not a full scrape) is never asked again. Only on Wi-Fi
 * (the engine checks), through the app's proxy when one is set, never with a login.
 */
class FullScrape(
    private val dataDir: File,
    /** Opens [url] (GET); throws on a network failure. The engine passes its proxy and timeouts. */
    private val open: (String) -> Reply = ::httpGet,
) {
    /** What a tracker answered: the HTTP code and, for 200, the body. */
    class Reply(val code: Int, val body: InputStream?)

    /** One torrent of a full scrape. */
    data class Torrent(val hash: String, val seeds: Int, val peers: Int)

    enum class Outcome { OK, REFUSED, FAILED, NOT_DUE }

    @Serializable
    data class State(val last: Long = 0, val refused: Boolean = false, val torrents: Int = 0)

    private val json = Json { ignoreUnknownKeys = true }
    private val file = File(dataDir, "scrape-complet.json")
    private val states: MutableMap<String, State> = load()

    /** For the Outils screen: trackers that gave a full scrape, and the torrents of the last ones. */
    @Synchronized fun summary(): Pair<Int, Int> = states.values.filter { !it.refused && it.torrents > 0 }.let { ok -> ok.size to ok.sumOf { it.torrents } }

    /**
     * Trackers of [urls] whose full scrape may be asked now (HTTP(S), not refused, not asked for a
     * day). One address per host: a tracker listed with several ports or schemes is asked once.
     */
    @Synchronized
    fun due(urls: Collection<String>, now: Long = System.currentTimeMillis()): List<String> = urls.mapNotNull(::scrapeUrl)
        .distinctBy(::keyOf)
        .filter { s -> states[keyOf(s)]?.let { st -> st.refused || !Due.passed(st.last, DAY, now) } != true }

    /**
     * Asks [scrapeUrl] for its full scrape and gives [onTorrents] the [keep] torrents with the
     * most complete sources (at least one), read within [maxBytes]: a huge answer is cut there.
     */
    fun run(scrapeUrl: String, keep: Int, maxBytes: Long, now: Long = System.currentTimeMillis(), onTorrents: (List<Torrent>) -> Unit): Outcome {
        val key = keyOf(scrapeUrl)
        synchronized(this) {
            val st = states[key]
            if (st != null && (st.refused || !Due.passed(st.last, DAY, now))) return Outcome.NOT_DUE
            // Counted as asked before the answer: a crash or a failure never leads to a second try the same day.
            states[key] = (st ?: State()).copy(last = now)
            save()
        }
        val reply = runCatching { open(scrapeUrl) }.getOrNull() ?: return Outcome.FAILED
        val got = when {
            reply.code == HttpURLConnection.HTTP_OK && reply.body != null -> read(reply.body, keep, maxBytes)

            // A server error may pass; anything else says the tracker does not offer it.
            reply.code >= HttpURLConnection.HTTP_INTERNAL_ERROR -> Read(emptyList(), fullScrape = false, broken = true)

            else -> Read(emptyList(), fullScrape = false, broken = false)
        }
        runCatching { reply.body?.close() }
        val result = got.outcome
        synchronized(this) {
            val st = states[key] ?: State(last = now)
            states[key] = st.copy(refused = result == Outcome.REFUSED, torrents = if (result == Outcome.OK) got.torrents.size else st.torrents)
            save()
        }
        if (got.torrents.isNotEmpty()) runCatching { onTorrents(got.torrents) }
        return result
    }

    /** What was read: the best torrents, whether it was a full scrape, whether it broke off before anything. */
    private class Read(val torrents: List<Torrent>, val fullScrape: Boolean, val broken: Boolean) {
        val outcome: Outcome get() = when {
            broken -> Outcome.FAILED
            !fullScrape -> Outcome.REFUSED
            else -> Outcome.OK
        }
    }

    /** The best [keep] torrents of the body (at least one complete source each). */
    private fun read(body: InputStream, keep: Int, maxBytes: Long): Read {
        val best = PriorityQueue<Torrent>(compareBy { it.seeds })
        val ok = runCatching {
            parse(body, maxBytes) { t ->
                if (t.seeds > 0 && (best.size < keep || t.seeds > best.peek().seeds)) {
                    best.add(t)
                    if (best.size > keep) best.poll()
                }
            }
        }
        val sorted = best.sortedByDescending { it.seeds }
        return when (ok.exceptionOrNull()) {
            null -> Read(sorted, ok.getOrDefault(false), broken = false)

            // Cut by our own limit: what was read is kept.
            is LimitReached -> Read(sorted, fullScrape = true, broken = false)

            // Cut by the network: kept if something came, a failure (asked again tomorrow) otherwise.
            is IOException -> Read(sorted, fullScrape = sorted.isNotEmpty(), broken = sorted.isEmpty())

            else -> Read(emptyList(), fullScrape = false, broken = false)
        }
    }

    @Synchronized private fun save() {
        runCatching {
            file.writeTextAtomically(json.encodeToString(MapSerializer(String.serializer(), State.serializer()), states))
        }
    }

    private fun load(): MutableMap<String, State> = runCatching {
        if (!file.isFile) null else json.decodeStored(MapSerializer(String.serializer(), State.serializer()), file.readText(), file)?.toMutableMap()
    }.getOrNull() ?: HashMap()

    /** Our own limit on an answer's size was reached. */
    private class LimitReached : IOException("limite atteinte")

    companion object {
        const val DAY = 86_400_000L

        /**
         * The full scrape address of a public HTTP(S) announce address at the root of its host
         * (« /announce » or « /announce.php », as opentracker and its kind use; BEP 48): « /scrape »
         * there. Null otherwise: a longer path or a query may hold a private key, never sent.
         */
        fun scrapeUrl(announce: String): String? {
            val u = runCatching { URI(announce.trim()) }.getOrNull()?.takeIf { schemeOk(it) && clean(it) } ?: return null
            val tail = ROOT_PATHS[u.rawPath.orEmpty()] ?: return null
            val port = if (u.port > 0) ":${u.port}" else ""
            return "${u.scheme}://${u.host.lowercase()}$port$tail"
        }

        private fun schemeOk(u: URI) = u.scheme == "http" || u.scheme == "https"

        private fun clean(u: URI) = !u.host.isNullOrBlank() && u.rawUserInfo == null && u.rawQuery == null

        /** One state per host: its ports and schemes are the same tracker. */
        fun keyOf(scrapeUrl: String): String = runCatching { URI(scrapeUrl).host?.lowercase() }.getOrNull() ?: scrapeUrl

        private val ROOT_PATHS = mapOf("/announce" to "/scrape", "/announce.php" to "/scrape.php")

        /**
         * Reads a full scrape (bencoded: « files » holds one dictionary per 20-byte info-hash, with
         * « complete » and « incomplete »), torrent by torrent, without keeping it in memory. True
         * when it was one; false for anything else (a « failure reason », another dictionary).
         * Stops with [LimitReached] after [maxBytes].
         */
        fun parse(input: InputStream, maxBytes: Long, onTorrent: (Torrent) -> Unit): Boolean {
            val r = Bencode(BufferedInputStream(input), maxBytes)
            if (r.next() != 'd'.code) return false
            var files = false
            while (true) {
                val key = r.stringOrEnd() ?: break
                if (String(key, Charsets.ISO_8859_1) == "files" && r.peek() == 'd'.code) {
                    r.next()
                    files = true
                    readFiles(r, onTorrent)
                } else {
                    r.skip()
                }
            }
            return files
        }

        private fun readFiles(r: Bencode, onTorrent: (Torrent) -> Unit) {
            while (true) {
                val hash = r.stringOrEnd() ?: return
                if (hash.size != HASH_BYTES || r.peek() != 'd'.code) {
                    r.skip()
                    continue
                }
                r.next()
                var seeds = 0
                var peers = 0
                while (true) {
                    val k = r.stringOrEnd() ?: break
                    when (String(k, Charsets.ISO_8859_1)) {
                        "complete" -> seeds = r.intOrSkip()
                        "incomplete" -> peers = r.intOrSkip()
                        else -> r.skip()
                    }
                }
                onTorrent(Torrent(hash.joinToString("") { "%02x".format(it) }, seeds.coerceAtLeast(0), peers.coerceAtLeast(0)))
            }
        }

        /** GET with short timeouts ([timeoutMs], longer through I2P), gzip accepted, no redirect followed. */
        fun httpGet(url: String, proxy: java.net.Proxy = java.net.Proxy.NO_PROXY, timeoutMs: Int = TIMEOUT_MS): Reply {
            val c = fr.lillite.partage.core.net.NetGuard.open(URI(url).toURL(), proxy)
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.instanceFollowRedirects = false
            c.setRequestProperty("Accept-Encoding", "gzip")
            val code = c.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                c.disconnect()
                return Reply(code, null)
            }
            val raw = c.inputStream
            val body = if (c.contentEncoding.equals("gzip", ignoreCase = true)) GZIPInputStream(raw) else raw
            return Reply(code, body)
        }

        private const val HASH_BYTES = 20
        private const val TIMEOUT_MS = 30_000
    }

    /** Just enough bencode to walk a scrape: strings, integers, and skipping anything else. */
    private class Bencode(private val input: InputStream, private val max: Long) {
        private var read = 0L
        private var ahead = -2

        fun peek(): Int {
            if (ahead == -2) ahead = raw()
            return ahead
        }

        fun next(): Int = peek().also { ahead = -2 }

        private fun raw(): Int {
            if (++read > max) throw LimitReached()
            return input.read().also { if (it < 0) throw IOException("fin inattendue") }
        }

        /** A string; null at the « e » that ends a dictionary (consumed). */
        fun stringOrEnd(): ByteArray? {
            if (peek() == 'e'.code) {
                next()
                return null
            }
            return string()
        }

        private fun string(): ByteArray {
            var len = 0L
            while (true) {
                val c = next()
                if (c == ':'.code) break
                if (c !in '0'.code..'9'.code || len > MAX_STRING) throw IOException(Texts.get("bt.fullScrape.chaineInvalide"))
                len = len * 10 + (c - '0'.code)
            }
            if (len > MAX_STRING) throw IOException(Texts.get("bt.fullScrape.chaineTropLongue"))
            return ByteArray(len.toInt()) { next().toByte() }
        }

        /** An integer value, or anything else skipped (0 then). */
        fun intOrSkip(): Int {
            if (peek() != 'i'.code) {
                skip()
                return 0
            }
            next()
            val text = StringBuilder()
            // Read up to the « e » whatever the length (the reader keeps its place); only the start is kept.
            while (true) {
                val c = next()
                if (c == 'e'.code) break
                if (text.length < MAX_DIGITS) text.append(c.toChar())
            }
            return text.toString().toLongOrNull()?.coerceIn(0, Int.MAX_VALUE.toLong())?.toInt() ?: Int.MAX_VALUE.takeIf { text.length >= MAX_DIGITS } ?: 0
        }

        /** [depth] as in every other bencode reader here: a value nested deeper is refused. */
        fun skip(depth: Int = 0) {
            if (depth > MAX_DEPTH) throw IOException(Texts.get("torrent.file.tooNested"))
            when (val c = peek()) {
                'i'.code -> intOrSkip()

                'l'.code, 'd'.code -> {
                    next()
                    while (peek() != 'e'.code) {
                        if (c == 'd'.code) string()
                        skip(depth + 1)
                    }
                    next()
                }

                else -> string()
            }
        }

        private companion object {
            const val MAX_STRING = 1L shl 20
            const val MAX_DIGITS = 20
            const val MAX_DEPTH = 64
        }
    }
}
