package fr.lillite.partage.core

import fr.lillite.partage.core.i18n.Texts
import java.io.ByteArrayOutputStream

/**
 * General bencoding (BEP 3) for files of other clients and .torrent editing: dictionaries come back
 * as `Map<String, Any>` (keys as ISO-8859-1, so that every byte comes back unchanged at encoding),
 * strings as [ByteArray], integers as [Long], lists as `List<Any>`.
 *
 * [Raw] values are written as they are: an info dictionary copied byte for byte keeps its hash.
 */
object Bencoding {
    /** Already bencoded bytes, written unchanged. */
    class Raw(val bytes: ByteArray)

    class Malformed(msg: String) : IllegalArgumentException(msg)

    /** A top-level dictionary with where each of its values sits in the input. */
    class Spanned(val values: Map<String, Any>, val spans: Map<String, IntRange>, private val source: ByteArray) {
        /** The value of [key] as its own bytes, or null. */
        fun raw(key: String): ByteArray? = spans[key]?.let { source.copyOfRange(it.first, it.last + 1) }
    }

    const val MAX_DEPTH = 64

    fun decode(bytes: ByteArray, maxDepth: Int = MAX_DEPTH): Any {
        val r = Reader(bytes, maxDepth)
        val v = r.value(0)
        if (r.pos != bytes.size) throw Malformed(Texts.get("torrent.file.invalid"))
        return v
    }

    /** Decodes a dictionary and keeps the place of each of its values (to copy some unchanged). */
    fun decodeSpanned(bytes: ByteArray, maxDepth: Int = MAX_DEPTH): Spanned {
        if (bytes.isEmpty() || bytes[0] != 'd'.code.toByte()) throw Malformed(Texts.get("torrent.file.notTorrent"))
        val r = Reader(bytes, maxDepth)
        val values = linkedMapOf<String, Any>()
        val spans = linkedMapOf<String, IntRange>()
        r.pos = 1
        while (r.peek() != 'e'.code) {
            val key = String(r.string(), Charsets.ISO_8859_1)
            val start = r.pos
            values[key] = r.value(1)
            spans[key] = start until r.pos
        }
        r.pos++
        if (r.pos != bytes.size) throw Malformed(Texts.get("torrent.file.invalid"))
        return Spanned(values, spans, bytes)
    }

    fun encode(v: Any): ByteArray = ByteArrayOutputStream().also { write(it, v) }.toByteArray()

    /** A text value (UTF-8), for keys written by other clients. */
    fun text(v: Any?): String? = (v as? ByteArray)?.toString(Charsets.UTF_8)

    fun utf8(s: String): ByteArray = s.toByteArray(Charsets.UTF_8)

    private fun write(out: ByteArrayOutputStream, v: Any?) {
        when (v) {
            is Raw -> out.write(v.bytes)

            is ByteArray -> {
                out.write("${v.size}:".toByteArray())
                out.write(v)
            }

            is String -> write(out, utf8(v))

            is Long, is Int -> out.write("i${v}e".toByteArray())

            is Boolean -> write(out, if (v) 1L else 0L)

            is List<*> -> {
                out.write('l'.code)
                v.forEach { write(out, it) }
                out.write('e'.code)
            }

            is Map<*, *> -> {
                out.write('d'.code)
                v.entries.map { (it.key as String).toByteArray(Charsets.ISO_8859_1) to it.value }
                    .sortedWith { a, b -> compare(a.first, b.first) }
                    .forEach { (k, x) ->
                        write(out, k)
                        write(out, x)
                    }
                out.write('e'.code)
            }

            else -> throw Malformed(Texts.get("torrent.file.notEncodable"))
        }
    }

    private fun compare(a: ByteArray, b: ByteArray): Int {
        for (i in 0 until minOf(a.size, b.size)) {
            val d = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
            if (d != 0) return d
        }
        return a.size - b.size
    }

    private class Reader(val b: ByteArray, val maxDepth: Int) {
        var pos = 0
        fun peek(): Int = if (pos < b.size) b[pos].toInt() and 0xFF else throw Malformed(Texts.get("torrent.file.truncated"))

        fun value(depth: Int): Any {
            if (depth > maxDepth) throw Malformed(Texts.get("torrent.file.tooNested"))
            return when (peek().toChar()) {
                'i' -> integer()
                'l' -> list(depth)
                'd' -> dict(depth)
                in '0'..'9' -> string()
                else -> throw Malformed(Texts.get("torrent.file.invalid"))
            }
        }

        private fun integer(): Long {
            pos++
            val end = indexOf('e')
            val n = String(b, pos, end - pos, Charsets.US_ASCII).toLongOrNull()
            pos = end + 1
            return n ?: throw Malformed(Texts.get("torrent.file.invalid"))
        }

        private fun list(depth: Int): List<Any> {
            pos++
            val l = ArrayList<Any>()
            while (peek() != 'e'.code) l += value(depth + 1)
            pos++
            return l
        }

        private fun dict(depth: Int): Map<String, Any> {
            pos++
            val m = linkedMapOf<String, Any>()
            while (peek() != 'e'.code) {
                val k = String(string(), Charsets.ISO_8859_1)
                m[k] = value(depth + 1)
            }
            pos++
            return m
        }

        fun string(): ByteArray {
            val colon = indexOf(':')
            val len = String(b, pos, colon - pos, Charsets.US_ASCII).toIntOrNull() ?: throw Malformed(Texts.get("torrent.file.invalid"))
            if (len < 0 || colon + 1L + len > b.size) throw Malformed(Texts.get("torrent.file.truncated"))
            pos = colon + 1 + len
            return b.copyOfRange(colon + 1, colon + 1 + len)
        }

        private fun indexOf(c: Char): Int {
            var i = pos
            while (i < b.size && b[i] != c.code.toByte()) {
                if (i - pos >= 32) throw Malformed(Texts.get("torrent.file.invalid"))
                i++
            }
            if (i >= b.size) throw Malformed(Texts.get("torrent.file.truncated"))
            return i
        }
    }
}

@Suppress("UNCHECKED_CAST")
fun Map<String, Any>.bDict(k: String): Map<String, Any>? = this[k] as? Map<String, Any>

@Suppress("UNCHECKED_CAST")
fun Map<String, Any>.bList(k: String): List<Any>? = this[k] as? List<Any>

fun Map<String, Any>.bLong(k: String): Long? = this[k] as? Long

fun Map<String, Any>.bText(k: String): String? = Bencoding.text(this[k])
