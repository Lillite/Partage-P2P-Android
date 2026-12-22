package fr.lillite.partage.bittorrent.web

import java.io.OutputStream

/** An answer; [Writer] adds the length, the connection and the security headers (LE-9). */
class HttpResponse(
    val code: Int,
    val type: String? = null,
    val body: ByteArray = ByteArray(0),
    val headers: List<Pair<String, String>> = emptyList(),
    /** A file sent from the disk in pieces instead of [body] (torrents/downloadFile, big files). */
    val file: java.io.File? = null,
) {
    fun with(name: String, value: String) = HttpResponse(code, type, body, headers + (name to value), file)

    companion object {
        fun text(code: Int, s: String) = HttpResponse(code, "text/plain; charset=utf-8", s.toByteArray())
        fun json(s: String, code: Int = 200) = HttpResponse(code, "application/json", s.toByteArray())
        fun html(s: String) = HttpResponse(200, "text/html; charset=utf-8", s.toByteArray())
        fun bytes(type: String, b: ByteArray) = HttpResponse(200, type, b)
        fun empty(code: Int) = HttpResponse(code)
        fun file(type: String, f: java.io.File) = HttpResponse(200, type, headers = listOf("Content-Disposition" to "attachment"), file = f)
        fun redirect(to: String, code: Int = 303) = HttpResponse(code, headers = listOf("Location" to to))

        fun reason(code: Int): String = REASONS[code] ?: "Status"

        private val REASONS = mapOf(
            200 to "OK", 204 to "No Content", 206 to "Partial Content", 301 to "Moved Permanently", 303 to "See Other",
            304 to "Not Modified", 307 to "Temporary Redirect", 308 to "Permanent Redirect",
            400 to "Bad Request", 401 to "Unauthorized", 403 to "Forbidden", 404 to "Not Found", 405 to "Method Not Allowed",
            409 to "Conflict", 410 to "Gone", 413 to "Content Too Large", 415 to "Unsupported Media Type", 416 to "Range Not Satisfiable",
            421 to "Misdirected Request", 429 to "Too Many Requests", 431 to "Request Header Fields Too Large",
            500 to "Internal Server Error", 501 to "Not Implemented", 503 to "Service Unavailable",
        )
    }

    /** Writes responses on one connection, with the headers every answer carries. */
    class Writer(private val out: OutputStream, private val secure: Boolean) {
        fun write(r: HttpResponse, keepAlive: Boolean, head: Boolean = false) {
            val sb = StringBuilder("HTTP/1.1 ${r.code} ${reason(r.code)}\r\n")
            r.type?.let { sb.append("Content-Type: ").append(it).append("\r\n") }
            // the length is read once: the file is sent from that many bytes, never more
            val length = r.file?.length() ?: r.body.size.toLong()
            sb.append("Content-Length: ").append(length).append("\r\n")
            val own = r.headers.map { it.first.lowercase() }.toSet()
            for ((k, v) in SECURITY) if (k.lowercase() !in own) sb.append(k).append(": ").append(v).append("\r\n")
            if ("cache-control" !in own) sb.append("Cache-Control: no-store\r\n")
            if (secure) sb.append("Strict-Transport-Security: max-age=31536000\r\n")
            for ((k, v) in r.headers) {
                require('\r' !in v && '\n' !in v) { "en-tête invalide" }
                sb.append(k).append(": ").append(v).append("\r\n")
            }
            sb.append("Connection: ").append(if (keepAlive) "keep-alive" else "close").append("\r\n\r\n")
            out.write(sb.toString().toByteArray(Charsets.UTF_8))
            if (!head) if (r.file != null) copy(r.file, length) else out.write(r.body)
            out.flush()
        }

        private fun copy(f: java.io.File, length: Long) = f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            var left = length
            while (left > 0) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n < 0) break
                out.write(buf, 0, n)
                left -= n
            }
        }

        private companion object {
            /** LE-9: no outside source, never framed, no type guessing, no referrer leak. */
            val SECURITY = listOf(
                "Content-Security-Policy" to "default-src 'self'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'",
                "X-Frame-Options" to "DENY",
                "X-Content-Type-Options" to "nosniff",
                "Referrer-Policy" to "no-referrer",
            )
        }
    }
}
