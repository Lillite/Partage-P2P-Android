package fr.lillite.partage.bittorrent.i2p

import fr.lillite.partage.core.i18n.Texts
import java.io.ByteArrayOutputStream

/**
 * Minimal bencoding for the I2P DHT messages. Strings stay raw bytes ([ByteArray]); dictionaries
 * are written with sorted keys, as BEP 3 requires.
 */
object Bencode {
    class Malformed(msg: String) : Exception(msg)

    fun encode(v: Any): ByteArray = ByteArrayOutputStream().also { write(it, v) }.toByteArray()

    private fun write(out: ByteArrayOutputStream, v: Any) {
        when (v) {
            is ByteArray -> { out.write("${v.size}:".toByteArray()); out.write(v) }
            is String -> write(out, v.toByteArray(Charsets.UTF_8))
            is Int, is Long -> out.write("i${v}e".toByteArray())
            is Boolean -> write(out, if (v) 1 else 0)
            is List<*> -> { out.write('l'.code); v.forEach { write(out, it!!) }; out.write('e'.code) }
            is Map<*, *> -> {
                out.write('d'.code)
                v.entries.map { it.key as String to it.value!! }.sortedWith { a, b -> compareBytes(a.first, b.first) }.forEach { (k, x) ->
                    write(out, k); write(out, x)
                }
                out.write('e'.code)
            }
            else -> throw IllegalArgumentException(Texts.get("bt.bencode.typeNonBencodable", v::class))
        }
    }

    private fun compareBytes(a: String, b: String): Int {
        val x = a.toByteArray(); val y = b.toByteArray()
        for (i in 0 until minOf(x.size, y.size)) {
            val c = (x[i].toInt() and 0xFF) - (y[i].toInt() and 0xFF)
            if (c != 0) return c
        }
        return x.size - y.size
    }

    /** Decodes one value; dictionaries come back as Map<String, Any>, strings as ByteArray. */
    fun decode(b: ByteArray, maxDepth: Int = 16): Any {
        val p = Parser(b, maxDepth)
        val v = p.value(0)
        if (p.pos != b.size) throw Malformed(Texts.get("bt.bencode.octetsTrop"))
        return v
    }

    /** Decodes the value at the start of [b] and gives where it ends (BEP 9 data messages carry raw bytes after it). */
    fun decodePrefix(b: ByteArray, maxDepth: Int = 16): Pair<Any, Int> {
        val p = Parser(b, maxDepth)
        val v = p.value(0)
        return v to p.pos
    }

    private class Parser(val b: ByteArray, val maxDepth: Int) {
        var pos = 0

        fun value(depth: Int): Any {
            if (depth > maxDepth) throw Malformed(Texts.get("bt.bencode.tropImbrique"))
            if (pos >= b.size) throw Malformed("fin inattendue")
            return when (val c = b[pos].toInt().toChar()) {
                'i' -> { pos++; val end = find('e'); val s = String(b, pos, end - pos); pos = end + 1; s.toLongOrNull() ?: throw Malformed("entier") }
                'l' -> { pos++; val l = ArrayList<Any>(); while (peek() != 'e') l += value(depth + 1); pos++; l }
                'd' -> {
                    pos++; val m = LinkedHashMap<String, Any>()
                    while (peek() != 'e') {
                        val k = value(depth + 1) as? ByteArray ?: throw Malformed(Texts.get("bt.bencode.cle"))
                        m[String(k, Charsets.ISO_8859_1)] = value(depth + 1)
                    }
                    pos++; m
                }
                in '0'..'9' -> {
                    val colon = find(':')
                    val n = String(b, pos, colon - pos).toIntOrNull() ?: throw Malformed("longueur")
                    if (n < 0 || colon + 1L + n > b.size) throw Malformed(Texts.get("bt.fullScrape.chaineTropLongue"))
                    pos = colon + 1 + n
                    b.copyOfRange(colon + 1, colon + 1 + n)
                }
                else -> throw Malformed("octet inattendu ${c.code}")
            }
        }

        fun peek(): Char = if (pos < b.size) b[pos].toInt().toChar() else throw Malformed("fin inattendue")

        fun find(ch: Char): Int {
            var i = pos
            while (i < b.size && b[i].toInt().toChar() != ch) i++
            if (i >= b.size || i - pos > 20) throw Malformed(Texts.get("bt.bencode.separateur"))
            return i
        }
    }
}

internal fun Map<String, Any>.bytes(k: String): ByteArray? = this[k] as? ByteArray
internal fun Map<String, Any>.str(k: String): String? = bytes(k)?.toString(Charsets.ISO_8859_1)
internal fun Map<String, Any>.long(k: String): Long? = this[k] as? Long
@Suppress("UNCHECKED_CAST") internal fun Map<String, Any>.dict(k: String): Map<String, Any>? = this[k] as? Map<String, Any>
@Suppress("UNCHECKED_CAST") internal fun Map<String, Any>.list(k: String): List<Any>? = this[k] as? List<Any>
