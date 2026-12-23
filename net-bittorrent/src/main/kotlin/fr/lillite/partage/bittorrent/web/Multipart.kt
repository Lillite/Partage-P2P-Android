package fr.lillite.partage.bittorrent.web

/** multipart/form-data (RFC 7578), as browsers and the qBittorrent clients send .torrent files (LE-1). */
internal object Multipart {
    fun parse(contentType: String, body: ByteArray): List<FormPart> {
        val boundary = contentType.split(';').map { it.trim() }.firstOrNull { it.startsWith("boundary=", ignoreCase = true) }
            ?.substringAfter('=')?.trim('"') ?: fail(400, "multipart sans boundary")
        val delimiter = "--$boundary".toByteArray(Charsets.ISO_8859_1)
        val parts = ArrayList<FormPart>()
        var at = indexOf(body, delimiter, 0)
        if (at < 0) fail(400, "multipart vide")
        while (true) {
            at += delimiter.size
            // "--" after the delimiter ends the body
            if (at + 1 < body.size && body[at] == '-'.code.toByte() && body[at + 1] == '-'.code.toByte()) break
            at = skipLineEnd(body, at)
            val headEnd = indexOf(body, CRLF2, at).takeIf { it >= 0 } ?: fail(400, "multipart coupé")
            val head = String(body, at, headEnd - at, Charsets.UTF_8)
            val start = headEnd + CRLF2.size
            val next = indexOf(body, delimiter, start).takeIf { it >= 0 } ?: fail(400, "multipart coupé")
            // the part ends before the CRLF that precedes the next delimiter
            val end = if (next >= 2 && body[next - 2] == '\r'.code.toByte() && body[next - 1] == '\n'.code.toByte()) next - 2 else next
            parts += part(head, body.copyOfRange(start, end))
            if (parts.size > MAX_PARTS) fail(413, "trop de parties")
            at = next
        }
        return parts
    }

    private fun part(head: String, bytes: ByteArray): FormPart {
        var name = ""
        var file: String? = null
        var type: String? = null
        for (line in head.split("\r\n")) {
            val k = line.substringBefore(':').trim().lowercase()
            val v = line.substringAfter(':', "").trim()
            when (k) {
                "content-disposition" -> {
                    name = attr(v, "name").orEmpty()
                    file = attr(v, "filename")
                }

                "content-type" -> type = v
            }
        }
        return FormPart(name, file, type, bytes)
    }

    private fun attr(v: String, key: String): String? = Regex("""(?:^|;)\s*$key=("([^"]*)"|[^;]*)""", RegexOption.IGNORE_CASE)
        .find(v)?.let { m -> m.groupValues[2].ifEmpty { m.groupValues[1].trim('"') } }

    private fun skipLineEnd(b: ByteArray, i: Int): Int = when {
        i + 1 < b.size && b[i] == '\r'.code.toByte() && b[i + 1] == '\n'.code.toByte() -> i + 2
        i < b.size && b[i] == '\n'.code.toByte() -> i + 1
        else -> i
    }

    fun indexOf(hay: ByteArray, needle: ByteArray, from: Int): Int {
        if (needle.isEmpty()) return from
        val last = hay.size - needle.size
        var i = from
        while (i <= last) {
            if (hay[i] == needle[0] && matchesAt(hay, needle, i)) return i
            i++
        }
        return -1
    }

    private fun matchesAt(hay: ByteArray, needle: ByteArray, i: Int): Boolean {
        for (j in 1 until needle.size) if (hay[i + j] != needle[j]) return false
        return true
    }

    private fun fail(code: Int, why: String): Nothing = throw HttpError(code, why)

    private val CRLF2 = "\r\n\r\n".toByteArray(Charsets.ISO_8859_1)
    private const val MAX_PARTS = 1_000
}
