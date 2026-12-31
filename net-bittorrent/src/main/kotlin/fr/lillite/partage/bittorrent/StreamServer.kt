package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.net.Loopback
import fr.lillite.partage.core.net.WhileOpen
import java.io.BufferedInputStream
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLEncoder
import java.security.SecureRandom

/** One file of a torrent as it lies on disk, for streaming. */
data class StreamFile(val path: File, val size: Long, val offset: Long, val pieceLength: Int, val name: String)

/** What the stream server needs from the engine; a fake one is used in tests. */
interface StreamSource {
    fun file(id: String, index: Int): StreamFile?
    fun have(id: String, piece: Int): Boolean
    /** Ask for [count] pieces from [first] urgently, nearest first. */
    fun want(id: String, first: Int, count: Int)
}

/**
 * Plays a file while it downloads: a small HTTP server on 127.0.0.1 that any video player
 * can open. Range requests (seeking) are served; each read waits for its piece and asks
 * libtorrent for the pieces just ahead. A random token in the path keeps other apps out.
 */
class StreamServer(
    private val source: StreamSource,
    /** Bytes requested ahead of the read position. */
    private val readAheadBytes: Long = 32L * 1024 * 1024,
    private val pieceTimeoutMs: Long = 120_000,
) : AutoCloseable {
    private val token = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private val server = ServerSocket(0, 50, Loopback.IPV4)
    // Players open a few connections at a time (seeking): 64 leaves plenty of room, and another
    // app on the phone flooding the port cannot create threads without end.
    private val pool = java.util.concurrent.ThreadPoolExecutor(0, MAX_CONNECTIONS, 60, java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.SynchronousQueue()) { r -> Thread(r, "flux-http").apply { isDaemon = true } }
    @Volatile private var open = true

    val port: Int get() = server.localPort

    init {
        Thread({ acceptLoop() }, "flux-accept").apply { isDaemon = true }.start()
    }

    /** Address a player can open for file [index] of torrent [id]. */
    fun url(id: String, index: Int, name: String): String =
        "http://127.0.0.1:$port/$token/$id/$index/" + URLEncoder.encode(name.substringAfterLast('/'), "UTF-8").replace("+", "%20")

    override fun close() {
        open = false
        runCatching { server.close() }
        pool.shutdownNow()
    }

    private fun acceptLoop() {
        while (open) {
            val s = WhileOpen.next("Lecture des torrents", { !open || server.isClosed }) { server.accept() } ?: break
            try {
                pool.execute { s.use { runCatching { serve(it) } } }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                runCatching { s.close() }
            }
        }
    }

    private fun serve(socket: Socket) {
        socket.soTimeout = 30_000
        val input = BufferedInputStream(socket.getInputStream())
        val out = socket.getOutputStream()
        val requestLine = readLine(input) ?: return
        val headers = HashMap<String, String>()
        var headBytes = 0
        while (true) {
            val l = readLine(input) ?: return
            if (l.isEmpty()) break
            headBytes += l.length + 2
            if (headBytes > 64 * 1024) return
            if (headers.size >= 100) continue
            val c = l.indexOf(':')
            if (c > 0) headers[l.substring(0, c).trim().lowercase()] = l.substring(c + 1).trim()
        }
        val parts = requestLine.split(' ')
        if (parts.size < 2) return status(out, 400, "Bad Request")
        val method = parts[0]
        if (method != "GET" && method != "HEAD") return status(out, 405, "Method Not Allowed")
        val seg = parts[1].substringBefore('?').trim('/').split('/')
        if (seg.size < 3 || !java.security.MessageDigest.isEqual(seg[0].toByteArray(), token.toByteArray())) return status(out, 404, "Not Found")
        val id = seg[1]
        val index = seg[2].toIntOrNull() ?: return status(out, 404, "Not Found")
        val f = source.file(id, index) ?: return status(out, 404, "Not Found")

        val range = headers["range"]?.let { parseRange(it, f.size) }
        if (headers.containsKey("range") && range == null) {
            return write(out, "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */${f.size}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
        }
        val (start, end) = range ?: (0L to f.size - 1)
        val length = if (f.size == 0L) 0 else end - start + 1
        val head = StringBuilder()
        head.append(if (range != null) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
        head.append("Content-Type: ${mimeOf(f.name)}\r\n")
        head.append("Accept-Ranges: bytes\r\n")
        head.append("Content-Length: $length\r\n")
        if (range != null) head.append("Content-Range: bytes $start-$end/${f.size}\r\n")
        head.append("Connection: close\r\n\r\n")
        write(out, head.toString())
        if (method == "HEAD" || length == 0L) return
        body(out, id, f, start, end)
    }

    private fun body(out: OutputStream, id: String, f: StreamFile, start: Long, end: Long) {
        val ahead = (readAheadBytes / f.pieceLength).toInt().coerceIn(2, 256)
        // nothing past this file: its neighbour in the torrent is not what plays
        val lastPiece = ((f.offset + f.size - 1) / f.pieceLength).toInt()
        val buf = ByteArray(256 * 1024)
        var pos = start
        var lastWanted = -1
        var raf: RandomAccessFile? = null
        try {
            while (pos <= end) {
                val piece = ((f.offset + pos) / f.pieceLength).toInt()
                if (piece != lastWanted) {
                    source.want(id, piece, minOf(ahead, lastPiece - piece + 1))
                    lastWanted = piece
                }
                waitFor(id, piece)
                if (raf == null) {
                    waitFile(f.path)
                    raf = RandomAccessFile(f.path, "r")
                }
                val pieceEnd = (piece + 1L) * f.pieceLength - f.offset // first byte after this piece, in file coordinates
                val n = minOf(buf.size.toLong(), end - pos + 1, pieceEnd - pos).toInt()
                raf.seek(pos)
                val r = raf.read(buf, 0, n)
                if (r <= 0) { Thread.sleep(50); continue } // the bytes are hashed but not yet flushed
                out.write(buf, 0, r)
                pos += r
            }
            out.flush()
        } finally {
            raf?.close()
        }
    }

    private fun waitFor(id: String, piece: Int) {
        val deadline = System.currentTimeMillis() + pieceTimeoutMs
        while (!source.have(id, piece)) {
            if (!open || System.currentTimeMillis() > deadline) throw SocketException(Texts.get("bt.streamServer.pieceIndisponible", piece))
            Thread.sleep(100)
        }
    }

    private fun waitFile(path: File) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!path.isFile) {
            if (System.currentTimeMillis() > deadline) throw SocketException(Texts.get("bt.streamServer.fichierAbsent"))
            Thread.sleep(50)
        }
    }

    private fun status(out: OutputStream, code: Int, text: String) =
        write(out, "HTTP/1.1 $code $text\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")

    private fun write(out: OutputStream, s: String) { out.write(s.toByteArray(Charsets.ISO_8859_1)); out.flush() }

    private fun readLine(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c == -1) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            if (sb.length > 8192) return null
            sb.append(c.toChar())
        }
    }

    companion object {
        private const val MAX_CONNECTIONS = 64

        /** Parses one `bytes=` range; null when it cannot be served. */
        fun parseRange(header: String, size: Long): Pair<Long, Long>? {
            if (!header.startsWith("bytes=") || size <= 0) return null
            val spec = header.removePrefix("bytes=").split(',')[0].trim()
            val dash = spec.indexOf('-')
            if (dash < 0) return null
            val a = spec.substring(0, dash).trim()
            val b = spec.substring(dash + 1).trim()
            return when {
                a.isEmpty() -> b.toLongOrNull()?.takeIf { it > 0 }?.let { maxOf(0, size - it) to size - 1 }
                else -> {
                    val s = a.toLongOrNull() ?: return null
                    val e = if (b.isEmpty()) size - 1 else (b.toLongOrNull() ?: return null).coerceAtMost(size - 1)
                    if (s >= size || s > e) null else s to e
                }
            }
        }

        fun mimeOf(name: String): String = when (PartSuffix.remove(name).substringAfterLast('.', "").lowercase()) {
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "avi" -> "video/x-msvideo"
            "mov" -> "video/quicktime"
            "ts", "m2ts" -> "video/mp2t"
            "mp3" -> "audio/mpeg"
            "flac" -> "audio/flac"
            "ogg", "oga" -> "audio/ogg"
            "opus" -> "audio/opus"
            "m4a", "aac" -> "audio/mp4"
            "wav" -> "audio/wav"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "pdf" -> "application/pdf"
            "txt", "srt", "nfo" -> "text/plain; charset=utf-8"
            else -> "application/octet-stream"
        }

        val playable = setOf("mp4", "m4v", "mkv", "webm", "avi", "mov", "ts", "m2ts", "mp3", "flac", "ogg", "oga", "opus", "m4a", "aac", "wav")
    }
}
