package fr.lillite.partage.core.trackers

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI

/**
 * A plain HTTP GET to an address already checked, with the name only in the Host header: no
 * second lookup of the name between the check and the connection (DNS rebinding). HTTP/1.0, so
 * the reply ends with the connection; a chunked reply is still read. 64 KiB at most.
 */
internal object PinnedHttp {
    class Reply(val code: Int, val contentType: String?, val location: String?, val body: ByteArray)

    private const val MAX = 64 * 1024

    fun get(address: InetAddress, uri: URI, timeoutMs: Int, userAgent: String): Reply {
        require(uri.scheme == "http") { "HTTP seulement" }
        val port = if (uri.port > 0) uri.port else 80
        val path = (uri.rawPath?.ifEmpty { "/" } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
        val host = uri.host + if (uri.port > 0 && uri.port != 80) ":${uri.port}" else ""
        fr.lillite.partage.core.net.NetGuard.check()
        Socket().use { s ->
            s.soTimeout = timeoutMs
            s.connect(InetSocketAddress(address, port), timeoutMs)
            val req = "GET $path HTTP/1.0\r\nHost: $host\r\nUser-Agent: $userAgent\r\nAccept-Encoding: identity\r\nConnection: close\r\n\r\n"
            s.getOutputStream().apply { write(req.toByteArray(Charsets.ISO_8859_1)); flush() }
            val input = s.getInputStream()
            val status = line(input) ?: error("réponse vide")
            val code = status.split(' ').getOrNull(1)?.toIntOrNull() ?: error("statut HTTP illisible")
            val headers = HashMap<String, String>()
            while (true) {
                val l = line(input) ?: break
                if (l.isEmpty()) break
                val i = l.indexOf(':')
                if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
                if (headers.size > 100) error("trop d'en-têtes")
            }
            val raw = read(input, MAX + 1)
            val body = if (headers["transfer-encoding"]?.contains("chunked", true) == true) dechunk(raw) else raw
            return Reply(code, headers["content-type"], headers["location"], body.copyOf(minOf(body.size, MAX)))
        }
    }

    private fun line(input: InputStream): String? {
        val b = ByteArrayOutputStream()
        while (true) {
            val c = input.read()
            if (c < 0) return if (b.size() == 0) null else b.toString(Charsets.ISO_8859_1.name())
            if (c == '\n'.code) return b.toString(Charsets.ISO_8859_1.name()).trimEnd('\r')
            if (b.size() > 8192) error("ligne trop longue")
            b.write(c)
        }
    }

    private fun read(input: InputStream, max: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (out.size() < max) {
            val n = input.read(buf, 0, minOf(buf.size, max - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun dechunk(b: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var i = 0
        while (i < b.size) {
            val eol = (i until b.size).firstOrNull { b[it] == '\n'.code.toByte() } ?: break
            val size = String(b, i, eol - i, Charsets.ISO_8859_1).trim().substringBefore(';').toIntOrNull(16) ?: break
            if (size <= 0) break
            val start = eol + 1
            out.write(b, start, minOf(size, b.size - start))
            i = start + size + 2
        }
        return out.toByteArray()
    }
}
