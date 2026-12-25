package fr.lillite.partage.bittorrent.social

import java.io.ByteArrayOutputStream

/**
 * Bencoding for the small BEP 44 values of PP-09 (1000 bytes at most): integers, byte strings,
 * lists and dictionaries with sorted keys. The reader is strict (canonical integers, sorted keys,
 * no trailing bytes, depth bounded): a value read and written again gives the same bytes, which is
 * what the signature covers.
 */
internal object MiniBencode {
    private const val MAX_DEPTH = 8

    fun encode(v: Any): ByteArray = ByteArrayOutputStream().also { write(v, it) }.toByteArray()

    private fun write(v: Any, out: ByteArrayOutputStream) {
        when (v) {
            is Long -> out.write("i${v}e".toByteArray(Charsets.US_ASCII))

            is Int -> write(v.toLong(), out)

            is ByteArray -> {
                out.write("${v.size}:".toByteArray(Charsets.US_ASCII))
                out.write(v)
            }

            is String -> write(v.toByteArray(Charsets.UTF_8), out)

            is List<*> -> {
                out.write('l'.code)
                v.forEach { write(requireNotNull(it), out) }
                out.write('e'.code)
            }

            is Map<*, *> -> {
                out.write('d'.code)
                v.entries.map { (k, x) -> (k as String) to requireNotNull(x) }.sortedBy { it.first }.forEach { (k, x) ->
                    write(k, out)
                    write(x, out)
                }
                out.write('e'.code)
            }

            else -> throw IllegalArgumentException("type non bencodable : ${v.javaClass.simpleName}")
        }
    }

    /** Long, ByteArray, List or Map<String, Any>; throws on anything malformed. */
    fun decode(b: ByteArray): Any {
        val r = Reader(b)
        val v = r.value(0)
        require(r.pos == b.size) { "octets en trop" }
        return v
    }

    private class Reader(val b: ByteArray) {
        var pos = 0

        fun value(depth: Int): Any {
            require(depth <= MAX_DEPTH && pos < b.size) { "valeur tronquée" }
            return when (val c = b[pos].toInt().toChar()) {
                'i' -> int()
                'l' -> list(depth)
                'd' -> dict(depth)
                in '0'..'9' -> bytes()
                else -> throw IllegalArgumentException("octet inattendu $c")
            }
        }

        private fun int(): Long {
            pos++
            val end = indexOf('e')
            val s = String(b, pos, end - pos, Charsets.US_ASCII)
            require(s.matches(Regex("0|-?[1-9][0-9]{0,18}"))) { "entier non canonique" }
            pos = end + 1
            return s.toLong()
        }

        private fun list(depth: Int): List<Any> {
            pos++
            val out = ArrayList<Any>()
            while (peek() != 'e') out += value(depth + 1)
            pos++
            return out
        }

        private fun dict(depth: Int): Map<String, Any> {
            pos++
            val out = LinkedHashMap<String, Any>()
            var last: String? = null
            while (peek() != 'e') {
                val k = String(bytes(), Charsets.UTF_8)
                require(last == null || k > last) { "clés non triées" }
                last = k
                out[k] = value(depth + 1)
            }
            pos++
            return out
        }

        fun bytes(): ByteArray {
            val colon = indexOf(':')
            val s = String(b, pos, colon - pos, Charsets.US_ASCII)
            require(s.matches(Regex("0|[1-9][0-9]{0,6}"))) { "longueur non canonique" }
            val n = s.toInt()
            require(colon + 1 + n <= b.size) { "chaîne tronquée" }
            pos = colon + 1 + n
            return b.copyOfRange(colon + 1, pos)
        }

        private fun peek(): Char {
            require(pos < b.size) { "valeur tronquée" }
            return b[pos].toInt().toChar()
        }

        private fun indexOf(c: Char): Int {
            var i = pos
            while (i < b.size && b[i] != c.code.toByte()) i++
            require(i < b.size) { "valeur tronquée" }
            return i
        }
    }
}
