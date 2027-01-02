package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.i18n.Texts
import java.io.BufferedReader
import java.io.Closeable
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * A small FTP client (RFC 959, passive mode RFC 2428/959, resume RFC 3659, explicit TLS RFC 4217),
 * enough to read byte ranges of a file: what a BEP 19 web seed needs. One control connection,
 * reused for every read; the data connection is closed as soon as the range is read.
 *
 * TLS is tried first (AUTH TLS); a server that does not offer it, or that refuses our TLS data
 * connections (some insist on TLS session reuse), is read in clear: the pieces are checked against
 * the torrent's hashes anyway, so a tampered byte is caught and thrown away.
 */
class FtpClient(
    private val host: String,
    private val port: Int = 21,
    private val user: String = "anonymous",
    private val password: String = "anonymous@",
    private val timeoutMs: Int = 20_000,
    private val tryTls: Boolean = true,
) : Closeable {
    private var control: Socket? = null
    private var reader: BufferedReader? = null
    private var out: OutputStream? = null
    private var tls = false
    /** Clear data connections after a TLS data connection failed. */
    private var clearData = false

    class FtpException(val code: Int, message: String) : IOException(message)

    private fun open() {
        if (control?.isClosed == false) return
        fr.lillite.partage.core.net.NetGuard.check()
        val s = Socket().also { it.soTimeout = timeoutMs; it.connect(InetSocketAddress(host, port), timeoutMs) }
        attach(s)
        expect(reply(), 220)
        tls = false
        if (tryTls) {
            val r = command("AUTH TLS")
            if (r.first == 234) {
                val ssl = SSLContext.getDefault().socketFactory.createSocket(s, host, port, true) as SSLSocket
                ssl.useClientMode = true
                ssl.sslParameters = ssl.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                ssl.startHandshake()
                attach(ssl)
                tls = true
            }
        }
        val u = command("USER $user")
        if (u.first == 331) expect(command("PASS $password"), 230, 202)
        else expect(u, 230)
        if (tls) {
            command("PBSZ 0")
            if (!clearData) { if (command("PROT P").first != 200) clearData = true }
            if (clearData) command("PROT C")
        }
        expect(command("TYPE I"), 200)
    }

    private fun attach(s: Socket) {
        control = s
        reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
        out = s.getOutputStream()
    }

    /** Reads [length] bytes of [path] from [offset]. */
    fun read(path: String, offset: Long, length: Int): ByteArray {
        val out = ByteArray(length)
        var at = 0
        stream(path, offset, length.toLong()) { b, off, n -> System.arraycopy(b, off, out, at, n); at += n }
        return out
    }

    /**
     * Streams [length] bytes of [path] from [offset] to [sink], in chunks, with one RETR: the
     * server is stopped as soon as the range is read.
     */
    fun stream(path: String, offset: Long, length: Long, sink: (ByteArray, Int, Int) -> Unit) {
        require(length >= 0)
        if (length == 0L) return
        var delivered = 0L
        val counting: (ByteArray, Int, Int) -> Unit = { b, o, n -> sink(b, o, n); delivered += n }
        try {
            streamOnce(path, offset, length, counting)
        } catch (e: javax.net.ssl.SSLException) {
            if (!tls || clearData || delivered > 0) throw e
            // The server would not take our TLS data connection: control stays in TLS, data in clear.
            Journal.d(TAG, "FTP $host : données TLS refusées (${e.message}), données en clair")
            clearData = true; close()
            streamOnce(path, offset, length, counting)
        }
    }

    private fun streamOnce(path: String, offset: Long, length: Long, sink: (ByteArray, Int, Int) -> Unit) {
        open()
        val data = passive()
        try {
            if (offset > 0) expect(command("REST $offset"), 350)
            sendLine("RETR $path")
            val start = reply()
            if (start.first !in listOf(125, 150)) throw FtpException(start.first, start.second)
            val buf = ByteArray(64 * 1024)
            var got = 0L
            data.getInputStream().use { inp ->
                while (got < length) {
                    val n = inp.read(buf, 0, minOf(buf.size.toLong(), length - got).toInt())
                    if (n < 0) break
                    sink(buf, 0, n)
                    got += n
                }
            }
            if (got < length) {
                // End of file before the range ends: the file on the server is not the torrent's.
                runCatching { reply() }
                throw FtpException(0, Texts.get("bt.ftpSeeds.fichierTropCourt", got, length))
            }
            data.close()
            // We stop reading in the middle of the file: the server answers 426/451 (aborted) or
            // 226 (it had already sent everything); both leave the control connection usable.
            val end = reply()
            if (end.first !in listOf(226, 250, 426, 451, 450)) throw FtpException(end.first, end.second)
        } catch (e: Throwable) {
            runCatching { data.close() }
            close()
            throw e
        }
    }

    /** EPSV first (IPv6, NAT-friendly), then PASV; the data socket, TLS-wrapped when asked. */
    private fun passive(): Socket {
        val c = control!!
        val epsv = command("EPSV")
        val addr: InetSocketAddress = if (epsv.first == 229) {
            val p = Regex("""\(\|\|\|(\d+)\|\)""").find(epsv.second)?.groupValues?.get(1)?.toInt()
                ?: throw FtpException(229, Texts.get("bt.ftpSeeds.reponseEpsvIllisible"))
            InetSocketAddress(c.inetAddress, p)
        } else {
            val pasv = command("PASV")
            expect(pasv, 227)
            val n = Regex("""(\d+),(\d+),(\d+),(\d+),(\d+),(\d+)""").find(pasv.second)?.groupValues?.drop(1)?.map { it.toInt() }
                ?: throw FtpException(227, Texts.get("bt.ftpSeeds.reponsePasvIllisible"))
            // The address in the answer is often a private one behind NAT: the control host is used.
            InetSocketAddress(c.inetAddress, n[4] * 256 + n[5])
        }
        fr.lillite.partage.core.net.NetGuard.check()
        val s = Socket().also { it.soTimeout = timeoutMs; it.connect(addr, timeoutMs) }
        if (!tls || clearData) return s
        val ssl = SSLContext.getDefault().socketFactory.createSocket(s, host, addr.port, true) as SSLSocket
        ssl.useClientMode = true
        ssl.startHandshake()
        return ssl
    }

    private fun sendLine(line: String) {
        require('\r' !in line && '\n' !in line) { "commande FTP invalide" }
        out!!.write("$line\r\n".toByteArray(Charsets.UTF_8)); out!!.flush()
    }

    private fun command(line: String): Pair<Int, String> { sendLine(line); return reply() }

    /** One reply, multi-line ones included ("123-…" up to "123 …"). */
    private fun reply(): Pair<Int, String> {
        val r = reader!!
        val first = r.readLine() ?: throw IOException(Texts.get("bt.ftpSeeds.connexionFtpFermee"))
        if (first.length < 3) throw IOException(Texts.get("bt.ftpSeeds.reponseFtpIllisible"))
        val code = first.substring(0, 3).toIntOrNull() ?: throw IOException(Texts.get("bt.ftpSeeds.reponseFtpIllisible"))
        val text = StringBuilder(first)
        if (first.length > 3 && first[3] == '-') {
            while (true) {
                val l = r.readLine() ?: break
                text.append('\n').append(l)
                if (l.startsWith("$code ")) break
            }
        }
        return code to text.toString()
    }

    private fun expect(r: Pair<Int, String>, vararg ok: Int) {
        if (r.first !in ok) throw FtpException(r.first, r.second.lineSequence().last())
    }

    override fun close() {
        runCatching { out?.write("QUIT\r\n".toByteArray()); out?.flush() }
        runCatching { control?.close() }
        control = null
    }

    companion object { private const val TAG = "BitTorrent" }
}

/**
 * BEP 19 web seeds on FTP (P-2): libtorrent only reads http(s) ones and drops ftp:// with
 * "unsupported URL protocol". For each ftp:// seed of a downloading torrent, a worker reads
 * whole pieces that peers are not already bringing, and hands them to libtorrent, which checks
 * them against the torrent's hashes like any other piece.
 */
class FtpSeeds(
    private val scope: CoroutineScope,
    private val host: Host,
    private val clientFactory: (URI) -> FtpClient = { u ->
        val (user, pass) = u.rawUserInfo?.split(':', limit = 2)?.let { decode(it[0]) to decode(it.getOrElse(1) { "" }) } ?: ("anonymous" to "anonymous@")
        FtpClient(u.host, if (u.port > 0) u.port else 21, user, pass)
    },
) {
    /** What the engine gives the workers; every call is short and takes the session lock itself. */
    interface Host {
        /** Torrents that are downloading, with their ftp:// seeds and layout. */
        fun ftpTorrents(): List<Layout>
        /**
         * Wanted pieces the torrent does not have and no peer is downloading, best first (most
         * wanted, then from the end of the torrent).
         */
        fun piecesToFetch(id: String): List<Int>
        fun deliver(id: String, piece: Int, data: ByteArray)
    }

    data class FileEntry(val path: String, val offset: Long, val size: Long, val pad: Boolean)

    data class Layout(
        val id: String, val urls: List<String>, val name: String, val multiFile: Boolean,
        val files: List<FileEntry>, val pieceLength: Int, val totalSize: Long,
    )

    private val workers = ConcurrentHashMap<String, Job>()
    /** Pieces a worker has taken, so that two seeds of one torrent never read the same one. */
    private val taken = ConcurrentHashMap.newKeySet<String>()
    /** Seeds that failed too often this session, with the reason (shown in the log). */
    private val given = ConcurrentHashMap<String, String>()
    @Volatile var piecesDelivered = 0
        private set

    /** Starts a worker for each new (torrent, ftp seed); stopped ones end by themselves. */
    fun step() {
        val now = host.ftpTorrents()
        for (l in now) for (url in l.urls) {
            val key = "${l.id} $url"
            if (given.containsKey(key) || workers[key]?.isActive == true) continue
            workers[key] = scope.launch(Dispatchers.IO) { work(l, url, key) }
        }
        val alive = now.flatMap { l -> l.urls.map { "${l.id} $it" } }.toSet()
        for ((k, j) in workers) if (k !in alive) { j.cancel(); workers.remove(k) }
    }

    fun stopAll() { workers.values.forEach { it.cancel() }; workers.clear(); taken.clear() }

    private suspend fun work(l: Layout, url: String, key: String) {
        val uri = runCatching { URI(url) }.getOrNull()?.takeIf { it.scheme.equals("ftp", true) && !it.host.isNullOrBlank() }
            ?: run { given[key] = "adresse invalide"; return }
        var fails = 0
        var client: FtpClient? = null
        Journal.i(TAG, "Miroir FTP ${uri.host} utilisé pour ${Journal.hidden(l.name)}")
        try {
            while (scope.isActive) {
                val run = takeRun(l)
                if (run.isEmpty()) { delay(5_000); continue }
                try {
                    val c = client ?: clientFactory(uri).also { client = it }
                    readRun(c, uri, l, run) { piece, data -> host.deliver(l.id, piece, data); piecesDelivered++ }
                    fails = 0
                } catch (e: Throwable) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    fails++
                    runCatching { client?.close() }; client = null
                    Journal.d(TAG, "Miroir FTP ${uri.host} : morceaux ${run.first}-${run.last} non lus (${e.message})")
                    if (fails >= 5) { given[key] = e.message ?: e.javaClass.simpleName; Journal.i(TAG, "Miroir FTP ${uri.host} abandonné pour cette session : ${given[key]}"); return }
                    delay(5_000L * fails)
                } finally {
                    run.forEach { taken.remove("${l.id} $it") }
                }
            }
        } finally {
            runCatching { client?.close() }
        }
    }

    /**
     * Consecutive pieces to read in one go (one RETR per file they cover): the best piece to
     * fetch, and the free ones just before it, up to [MAX_RUN_BYTES]. Taken until released.
     */
    private fun takeRun(l: Layout): IntRange {
        val candidates = host.piecesToFetch(l.id)
        val free = candidates.toHashSet()
        val last = candidates.firstOrNull { taken.add("${l.id} $it") } ?: return IntRange.EMPTY
        var first = last
        val maxPieces = (MAX_RUN_BYTES / l.pieceLength).coerceAtLeast(1)
        while (first - 1 >= 0 && last - first + 1 < maxPieces && (first - 1) in free && taken.add("${l.id} ${first - 1}")) first--
        return first..last
    }

    /** Reads pieces [run] and hands each one over as soon as it is complete; zeros for pad files. */
    internal fun readRun(c: FtpClient, uri: URI, l: Layout, run: IntRange, done: (Int, ByteArray) -> Unit) {
        val start = run.first.toLong() * l.pieceLength
        val end = minOf((run.last + 1).toLong() * l.pieceLength, l.totalSize)
        var piece = run.first
        var buf = ByteArray(pieceSize(l, piece))
        var fill = 0
        fun feed(b: ByteArray, off: Int, n: Int) {
            var o = off; var left = n
            while (left > 0) {
                val k = minOf(left, buf.size - fill)
                System.arraycopy(b, o, buf, fill, k)
                fill += k; o += k; left -= k
                if (fill == buf.size) {
                    done(piece, buf)
                    piece++
                    if (piece <= run.last) { buf = ByteArray(pieceSize(l, piece)); fill = 0 }
                }
            }
        }
        val zeros = ByteArray(64 * 1024)
        for (f in l.files) {
            val a = maxOf(start, f.offset); val b = minOf(end, f.offset + f.size)
            if (a >= b) continue
            if (f.pad) {
                var left = b - a
                while (left > 0) { val k = minOf(left, zeros.size.toLong()).toInt(); feed(zeros, 0, k); left -= k }
            } else {
                c.stream(pathOf(uri, l, f), a - f.offset, b - a, ::feed)
            }
        }
    }

    /** One piece (tests). */
    internal fun readPiece(c: FtpClient, uri: URI, l: Layout, piece: Int): ByteArray {
        var out = ByteArray(0)
        readRun(c, uri, l, piece..piece) { _, d -> out = d }
        return out
    }

    private fun pieceSize(l: Layout, piece: Int): Int =
        minOf(l.pieceLength.toLong(), l.totalSize - piece.toLong() * l.pieceLength).toInt()

    companion object {
        private const val TAG = "BitTorrent"
        /** Longest stretch read with one request per file (the server stops right after it). */
        private const val MAX_RUN_BYTES = 32 * 1024 * 1024

        /** Percent-decoding of a URL path (RFC 3986: "+" stays a plus sign). */
        private fun decode(s: String): String {
            val out = java.io.ByteArrayOutputStream()
            var i = 0
            while (i < s.length) {
                val c = s[i]
                val hex = if (c == '%' && i + 2 < s.length) s.substring(i + 1, i + 3).toIntOrNull(16) else null
                if (hex != null) { out.write(hex); i += 3 } else { out.write(c.toString().toByteArray(Charsets.UTF_8)); i++ }
            }
            return out.toString(Charsets.UTF_8.name())
        }

        /**
         * BEP 19: a single-file torrent's seed is the file itself (or a folder ending in "/",
         * where the torrent's name is added); a multi-file torrent's seed is the folder that
         * holds the torrent's folder.
         */
        fun pathOf(uri: URI, l: Layout, f: FileEntry): String {
            val base = uri.path.orEmpty().ifEmpty { "/" }
            return when {
                !l.multiFile && !base.endsWith("/") -> base
                !l.multiFile -> base + l.name
                else -> base.trimEnd('/') + "/" + f.path // f.path starts with the torrent's folder
            }
        }
    }
}
