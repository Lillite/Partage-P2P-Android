package fr.lillite.partage.core.cast

import java.io.BufferedInputStream
import java.io.File
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * LG-14: the stream a TV reads. Opened on the phone's address of the TV's own network
 * ([CastNet.localFor]), answering ONLY the TV's address ([allowed]), behind a random token made
 * for this casting session; [close] ends it when the casting stops. A file still downloading is
 * relayed from the player's loopback stream (which waits for its pieces), a finished file is read
 * from disk, a subtitle is served as text (WebVTT for a Chromecast, SRT for a DLNA TV).
 */
@Suppress("TooManyFunctions") // a small HTTP server: one function per step of an exchange
class CastStream internal constructor(bind: InetAddress, private val allowed: InetAddress, lanOnly: Boolean) : AutoCloseable {
    constructor(bind: InetAddress, allowed: InetAddress) : this(bind, allowed, lanOnly = true)

    /** What one address serves. */
    sealed interface Item {
        val mime: String

        data class OnDisk(val file: File, override val mime: String) : Item

        /** A loopback stream of this phone (only 127.0.0.1 / ::1 addresses are accepted). */
        data class Relayed(val url: String, override val mime: String) : Item

        data class Text(val body: String, override val mime: String) : Item

        /** A file the phone opens at an offset (a content:// of « Mes fichiers »), [size] bytes long. */
        class Seekable(val size: Long, override val mime: String, val open: (Long) -> java.io.InputStream) : Item
    }

    private val token = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private val server = ServerSocket().apply { bind(InetSocketAddress(bind, 0), BACKLOG) }
    private val items = ConcurrentHashMap<String, Item>()
    private val pool = ThreadPoolExecutor(0, MAX_CONNECTIONS, 30, TimeUnit.SECONDS, SynchronousQueue()) { r -> Thread(r, "flux-tele").apply { isDaemon = true } }
    private val host = bind.hostAddress.let { if (bind is java.net.Inet6Address) "[${it.substringBefore('%')}]" else it }

    @Volatile var refused = 0
        private set

    init {
        require(!lanOnly || CastNet.isTv(allowed)) { "télé hors du réseau local" }
        Thread(::acceptLoop, "flux-tele-accueil").apply { isDaemon = true }.start()
    }

    val port: Int get() = server.localPort

    /** Serves [item] under [name] (the last part of the address, which some TVs show). */
    fun add(key: String, name: String, item: Item): String {
        if (item is Item.Relayed) require(loopback(item.url)) { "relais seulement depuis ce téléphone" }
        require(key.matches(KEY)) { "clé de flux invalide" }
        items[key] = item
        return "http://$host:$port/$token/$key/" + URLEncoder.encode(name.substringAfterLast('/'), "UTF-8").replace("+", "%20")
    }

    override fun close() {
        runCatching { server.close() }
        pool.shutdownNow()
        items.clear()
    }

    private fun acceptLoop() {
        while (!server.isClosed) {
            val s = try {
                server.accept()
            } catch (_: SocketException) {
                break
            }
            welcome(s)
        }
    }

    private fun welcome(s: Socket) {
        // only the TV chosen for this session reads the stream, whoever else is on the network
        if (s.inetAddress != allowed) {
            refused++
            runCatching { s.close() }
            return
        }
        try {
            pool.execute { s.use { runCatching { serve(it) } } }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            runCatching { s.close() }
        }
    }

    private fun serve(socket: Socket) {
        socket.soTimeout = READ_TIMEOUT_MS
        val input = BufferedInputStream(socket.getInputStream())
        val out = socket.getOutputStream()
        val parts = line(input)?.split(' ') ?: return
        val headers = headers(input) ?: return
        if (parts.size < 2 || (parts[0] != "GET" && parts[0] != "HEAD")) return status(out, 405)
        val item = item(parts[1]) ?: return status(out, 404)
        val head = parts[0] == "HEAD"
        when (item) {
            is Item.Text -> bytes(out, item.body.toByteArray(), item.mime, headers["range"], head)
            is Item.OnDisk -> disk(out, item, headers["range"], head)
            is Item.Relayed -> relay(out, item, headers["range"], head)
            is Item.Seekable -> seekable(out, item, headers["range"], head)
        }
    }

    private fun headers(input: BufferedInputStream): Map<String, String>? {
        val headers = HashMap<String, String>()
        while (headers.size <= MAX_HEADERS) {
            val l = line(input) ?: return null
            if (l.isEmpty()) return headers
            val c = l.indexOf(':')
            if (c > 0) headers[l.substring(0, c).trim().lowercase()] = l.substring(c + 1).trim()
        }
        return null
    }

    private fun item(path: String): Item? {
        val seg = path.substringBefore('?').trim('/').split('/')
        if (seg.size < 2 || !java.security.MessageDigest.isEqual(seg[0].toByteArray(), token.toByteArray())) return null
        return items[seg[1]]
    }

    private fun bytes(out: OutputStream, b: ByteArray, mime: String, range: String?, head: Boolean) {
        val r = range?.let { parseRange(it, b.size.toLong()) }
        if (range != null && r == null && b.isNotEmpty()) return status(out, 416)
        val (s, e) = r ?: (0L to b.size - 1L)
        write(out, start(if (r != null) 206 else 200, mime, e - s + 1, r?.let { "bytes $s-$e/${b.size}" }))
        if (!head && b.isNotEmpty()) out.write(b, s.toInt(), (e - s + 1).toInt())
        out.flush()
    }

    private fun disk(out: OutputStream, item: Item.OnDisk, range: String?, head: Boolean) {
        val size = item.file.length()
        if (!item.file.isFile) return status(out, 404)
        val r = range?.let { parseRange(it, size) }
        if (range != null && r == null && size > 0) return status(out, 416)
        val (s, e) = r ?: (0L to size - 1)
        write(out, start(if (r != null) 206 else 200, item.mime, if (size == 0L) 0 else e - s + 1, r?.let { "bytes $s-$e/$size" }))
        if (!head && size > 0L) copy(item.file, s, e, out)
        out.flush()
    }

    private fun seekable(out: OutputStream, item: Item.Seekable, range: String?, head: Boolean) {
        val size = item.size
        val r = range?.let { parseRange(it, size) }
        if (range != null && r == null && size > 0) return status(out, 416)
        val (s, e) = r ?: (0L to size - 1)
        write(out, start(if (r != null) 206 else 200, item.mime, if (size <= 0L) 0 else e - s + 1, r?.let { "bytes $s-$e/$size" }))
        if (!head && size > 0L) item.open(s).use { pump(it, e - s + 1, out) }
        out.flush()
    }

    private fun copy(file: File, s: Long, e: Long, out: OutputStream) {
        java.io.RandomAccessFile(file, "r").use { f ->
            f.seek(s)
            pump(java.nio.channels.Channels.newInputStream(f.channel), e - s + 1, out)
        }
    }

    private fun pump(input: java.io.InputStream, length: Long, out: OutputStream) {
        val buf = ByteArray(BUF)
        var left = length
        while (left > 0) {
            val n = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (n < 0) break
            out.write(buf, 0, n)
            left -= n
        }
    }

    private fun relay(out: OutputStream, item: Item.Relayed, range: String?, head: Boolean) {
        val c = java.net.URI(item.url).toURL().openConnection() as java.net.HttpURLConnection
        c.requestMethod = if (head) "HEAD" else "GET"
        c.connectTimeout = READ_TIMEOUT_MS
        c.readTimeout = RELAY_TIMEOUT_MS
        range?.let { c.setRequestProperty("Range", it) }
        try {
            val code = c.responseCode
            if (code !in 200..299) return status(out, code)
            val length = c.getHeaderField("Content-Length")?.toLongOrNull() ?: -1
            write(out, start(code, item.mime, length, c.getHeaderField("Content-Range")))
            if (!head) c.inputStream.use { it.copyTo(out, BUF) }
            out.flush()
        } finally {
            c.disconnect()
        }
    }

    private fun start(code: Int, mime: String, length: Long, contentRange: String?): String = buildString {
        append("HTTP/1.1 ").append(code).append(if (code == 206) " Partial Content" else " OK").append("\r\n")
        append("Content-Type: ").append(mime).append("\r\n")
        if (length >= 0) append("Content-Length: ").append(length).append("\r\n")
        contentRange?.let { append("Content-Range: ").append(it).append("\r\n") }
        append("Accept-Ranges: bytes\r\n")
        // the Chromecast's receiver fetches subtitle tracks from a web page: it needs CORS
        append("Access-Control-Allow-Origin: *\r\n")
        // DLNA TVs want these to seek in a stream
        append("transferMode.dlna.org: Streaming\r\n")
        append("contentFeatures.dlna.org: DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000\r\n")
        append("Connection: close\r\n\r\n")
    }

    private fun status(out: OutputStream, code: Int) = write(out, "HTTP/1.1 $code $CRLF" + "Content-Length: 0$CRLF" + "Connection: close$CRLF$CRLF")

    private fun write(out: OutputStream, s: String) {
        out.write(s.toByteArray(Charsets.ISO_8859_1))
        out.flush()
    }

    private fun line(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        while (sb.length < MAX_LINE) {
            when (val c = input.read()) {
                -1 -> return null
                '\n'.code -> return sb.toString().trimEnd('\r')
                else -> sb.append(c.toChar())
            }
        }
        return null
    }

    companion object {
        private const val BACKLOG = 16
        private const val MAX_CONNECTIONS = 16
        private const val MAX_HEADERS = 64
        private const val MAX_LINE = 8 * 1024
        private const val READ_TIMEOUT_MS = 15_000
        private const val RELAY_TIMEOUT_MS = 180_000
        private const val BUF = 256 * 1024
        private val KEY = Regex("[A-Za-z0-9_-]{1,64}")
        private const val CRLF = "\r\n"

        fun loopback(url: String): Boolean = runCatching {
            val u = java.net.URI(url)
            u.scheme == "http" && InetAddress.getByName(u.host.trim('[', ']')).isLoopbackAddress
        }.getOrDefault(false)

        /** One `bytes=` range; null when it cannot be served. */
        fun parseRange(header: String, size: Long): Pair<Long, Long>? {
            if (!header.startsWith("bytes=") || size <= 0) return null
            val spec = header.removePrefix("bytes=").split(',')[0].trim()
            val dash = spec.indexOf('-')
            if (dash < 0) return null
            val a = spec.substring(0, dash).trim()
            val b = spec.substring(dash + 1).trim()
            if (a.isEmpty()) return b.toLongOrNull()?.takeIf { it > 0 }?.let { maxOf(0, size - it) to size - 1 }
            val s = a.toLongOrNull()
            val e = if (b.isEmpty()) size - 1 else b.toLongOrNull()?.coerceAtMost(size - 1)
            return if (s != null && e != null && s in 0..e) s to e else null
        }
    }
}
