package fr.lillite.partage.bittorrent

import fr.lillite.partage.bittorrent.i2p.Bencode
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.readUpTo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * RS-46: BEP 17 HTTP seeds (« httpseeds » in the .torrent). libtorrent 2.0 dropped them; a few
 * torrents still carry them (seeds run with the old Bittornado or a tracker's own seed). For each one
 * of a downloading torrent, a worker asks `url?info_hash=…&piece=N` for the pieces no peer brings, and
 * hands them to libtorrent, which checks them against the torrent's hashes like any other piece.
 * A server that answers 503 gives the seconds to wait in its body (BEP 17), and is left alone that long.
 */
class Bep17Seeds(
    private val scope: CoroutineScope,
    private val host: Host,
    private val fetch: (URL, Proxy, Int) -> Answer = ::httpGet,
    private val io: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,
) {
    /** What the engine gives the workers; every call is short and takes the session lock itself. */
    interface Host {
        /** Downloading torrents with BEP 17 seeds; empty while the seeds must not be asked (a proxy Java cannot use). */
        fun seededTorrents(): List<Target>

        /** Wanted pieces the torrent does not have and no peer is downloading, best first. */
        fun piecesToFetch(id: String): List<Int>
        fun deliver(id: String, piece: Int, data: ByteArray)

        /** The route of the requests (the BitTorrent proxy when one is set); null: none now. */
        fun proxy(): Proxy?
    }

    /** One torrent: its v1 info-hash (20 bytes, BEP 17 is v1 only), its seeds and the size of each piece. */
    class Target(val id: String, val infoHash: ByteArray, val urls: List<String>, val pieceLength: Int, val totalSize: Long) {
        fun pieceSize(piece: Int): Int = minOf(pieceLength.toLong(), totalSize - piece.toLong() * pieceLength).toInt()
    }

    /** An HTTP answer: its status and body (the piece, or the seconds to wait). */
    class Answer(val code: Int, val body: ByteArray)

    /** What one request gave: how long to wait before the next one, and whether it counts as a failure. */
    private class Outcome(val waitMs: Long, val failed: Boolean, val busy: Boolean = false)

    private val workers = ConcurrentHashMap<String, Job>()
    private val taken = ConcurrentHashMap.newKeySet<String>()
    private val given = ConcurrentHashMap<String, String>()

    @Volatile var piecesDelivered = 0
        private set

    /** Starts a worker for each new (torrent, seed); those of torrents gone end. */
    fun step() {
        val now = host.seededTorrents()
        // first the workers of torrents paused or gone: their slots are free for the others
        val alive = now.flatMap { t -> t.urls.map { "${t.id} $it" } }.toSet()
        for ((k, j) in workers) {
            if (k !in alive || !j.isActive) {
                j.cancel()
                workers.remove(k)
            }
        }
        for (t in now) {
            for (url in t.urls) {
                val key = "${t.id} $url"
                if (given.containsKey(key) || workers.containsKey(key)) continue
                // each worker holds a piece in memory: a few at once for the whole app
                if (workers.size >= MAX_WORKERS) return
                workers[key] = scope.launch(io) { work(t, url, key) }
            }
        }
    }

    fun stopAll() {
        workers.values.forEach { it.cancel() }
        workers.clear()
        taken.clear()
    }

    private suspend fun work(t: Target, url: String, key: String) {
        var failures = 0
        var busy = 0
        // the worker's own job: stopped as soon as its torrent is paused or removed (step), even between quick answers;
        // a seed that keeps saying « busy » gives its slot back to the others (and gets one again later)
        while (currentCoroutineContext().isActive && failures < MAX_FAILURES && busy < MAX_BUSY) {
            val proxy = host.proxy() ?: return
            val piece = host.piecesToFetch(t.id).firstOrNull { taken.add("${t.id} $it") } ?: return
            val o = try {
                ask(t, url, piece, proxy)
            } finally {
                taken.remove("${t.id} $piece")
            }
            // a 503 is the seed's normal way to pace us (BEP 17): waited, never a failure
            failures = if (o.failed) failures + 1 else 0
            busy = if (o.busy) busy + 1 else 0
            if (o.waitMs > 0) delay(o.waitMs) else yield()
        }
        if (failures >= MAX_FAILURES) {
            given[key] = "trop d'échecs"
            Journal.w(TAG, "Graine HTTP (BEP 17) laissée de côté : ${hostOf(url)}")
        }
    }

    /** One piece asked: 0 when it came, else how long to wait before the next request (ms). */
    private fun ask(t: Target, url: String, piece: Int, proxy: Proxy): Outcome {
        val size = t.pieceSize(piece)
        val a = try {
            // one byte more than the piece: a longer answer is seen as wrong without reading it all
            fetch(requestUrl(url, t.infoHash, piece), proxy, size + 1)
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (_: Exception) {
            return Outcome(RETRY_MS, failed = true)
        }
        return when {
            a.code == HttpURLConnection.HTTP_OK && a.body.size == size -> {
                host.deliver(t.id, piece, a.body)
                piecesDelivered++
                Outcome(0L, failed = false)
            }

            // BEP 17: « 503 » and the seconds to wait as the body
            a.code == HttpURLConnection.HTTP_UNAVAILABLE ->
                Outcome((a.body.toString(Charsets.US_ASCII).trim().toLongOrNull() ?: 60L).coerceIn(1, 3_600) * 1_000, failed = false, busy = true)

            else -> Outcome(RETRY_MS, failed = true)
        }
    }

    companion object {
        private const val TAG = "BitTorrent"
        const val MAX_FAILURES = 5
        const val RETRY_MS = 30_000L

        /** Pieces of more than this are refused: an answer is read whole in memory. */
        const val MAX_PIECE = 16 * 1024 * 1024

        /** Workers at once for the whole app (each holds one piece in memory). */
        const val MAX_WORKERS = 4

        /** « Busy » answers in a row after which a worker leaves its slot to another seed. */
        const val MAX_BUSY = 10

        /** The « httpseeds » of a .torrent (http and https only), or nothing. */
        fun httpSeedsOf(torrent: ByteArray): List<String> = runCatching {
            @Suppress("UNCHECKED_CAST")
            val top = Bencode.decode(torrent) as? Map<String, Any> ?: return emptyList()
            val list = when (val v = top["httpseeds"]) {
                is List<*> -> v.mapNotNull { (it as? ByteArray)?.toString(Charsets.UTF_8) }
                is ByteArray -> listOf(v.toString(Charsets.UTF_8))
                else -> emptyList()
            }
            list.map { it.trim() }
                .filter { (it.startsWith("http://") || it.startsWith("https://")) && runCatching { URI(it).toURL() }.isSuccess }
                .distinct().take(MAX_SEEDS)
        }.getOrDefault(emptyList())

        private const val MAX_SEEDS = 8

        /** `url?info_hash=…&piece=N`, the hash escaped byte by byte (BEP 17); a query already there is kept. */
        fun requestUrl(url: String, infoHash: ByteArray, piece: Int): URL {
            val hash = infoHash.joinToString("") { "%%%02X".format(it.toInt() and 0xff) }
            val sep = if (url.contains('?')) '&' else '?'
            return URI("$url${sep}info_hash=$hash&piece=$piece").toURL()
        }

        private fun hostOf(url: String) = runCatching { URI(url).host }.getOrNull() ?: "?"

        private fun httpGet(u: URL, proxy: Proxy, max: Int): Answer {
            val c = fr.lillite.partage.core.net.NetGuard.open(u, proxy)
            c.connectTimeout = 20_000
            c.readTimeout = 60_000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", "Partage P2P")
            try {
                val code = c.responseCode
                val stream = if (code in 200..299) c.inputStream else c.errorStream
                val body = stream?.use { it.readUpTo(max) } ?: ByteArray(0)
                return Answer(code, body)
            } finally {
                c.disconnect()
            }
        }
    }
}
