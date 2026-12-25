package fr.lillite.partage.bittorrent.mutable

/**
 * LF-10, LF-11: the value of a BEP 46 item, « d2:ih20:<info-hash>e ». Read strictly: a dictionary
 * whose « ih » is 20 bytes; other keys a publisher may add are left alone.
 */
object MutableValue {
    fun encode(infoHashV1: ByteArray): ByteArray {
        require(infoHashV1.size == 20)
        return "d2:ih20:".toByteArray(Charsets.US_ASCII) + infoHashV1 + "e".toByteArray(Charsets.US_ASCII)
    }

    /** The 20-byte info-hash of a bencoded value, or null when it is not a BEP 46 value. */
    fun infoHash(value: ByteArray): ByteArray? {
        if (value.size < 2 || value[0] != 'd'.code.toByte() || value.last() != 'e'.code.toByte()) return null
        var i = 1
        while (i in 1 until value.size - 1) {
            val (key, afterKey) = string(value, i) ?: return null
            if (key.toString(Charsets.ISO_8859_1) == "ih") return string(value, afterKey)?.first?.takeIf { it.size == 20 }
            i = skip(value, afterKey) ?: -1
        }
        return null
    }

    /** A bencoded string at [at]: its bytes and the index after it. */
    private fun string(b: ByteArray, at: Int): Pair<ByteArray, Int>? {
        var i = at
        var len = 0L
        while (i < b.size && b[i] in '0'.code.toByte()..'9'.code.toByte()) {
            len = len * 10 + (b[i] - '0'.code.toByte())
            if (len > b.size) return null
            i++
        }
        if (i == at || i >= b.size || b[i] != ':'.code.toByte()) return null
        val end = i + 1 + len.toInt()
        if (end > b.size) return null
        return b.copyOfRange(i + 1, end) to end
    }

    /** Index after the bencoded element at [at] (a few levels deep at most: a value is 1000 bytes). */
    private fun skip(b: ByteArray, at: Int, depth: Int = 0): Int? {
        if (at >= b.size || depth > MAX_DEPTH) return null
        return when (b[at]) {
            'i'.code.toByte() -> (at + 1 until b.size).firstOrNull { b[it] == 'e'.code.toByte() }?.plus(1)

            'l'.code.toByte(), 'd'.code.toByte() -> {
                var i = at + 1
                while (i < b.size && b[i] != 'e'.code.toByte()) i = skip(b, i, depth + 1) ?: return null
                if (i >= b.size) null else i + 1
            }

            else -> string(b, at)?.second
        }
    }

    private const val MAX_DEPTH = 16
}
