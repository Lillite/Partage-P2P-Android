package fr.lillite.partage.bittorrent.vuze.chat

/**
 * LF-18: the bloom filter of a chat synchronisation, bit for bit BiglyBT's BloomFilterAddOnly
 * (core/util/bloom/impl): a value becomes an Int (h = 0x51f7ac81, then h·191 + each byte), five
 * functions of it give five bits (v, v², 2v+51, 3v+145, 5v+216, with Int overflow kept: the filters
 * cross the network) and an index is |(int) result % size|. [size] is always odd.
 */
class MsgSyncBloom private constructor(val size: Int, private val bits: ByteArray, count: Int) {
    /** Values added that set at least one bit (BloomFilterImpl.entry_count). */
    var count: Int = count
        private set

    constructor(wanted: Int) : this(oddSize(wanted), ByteArray((oddSize(wanted) + 7) / 8), 0)

    fun add(value: ByteArray) {
        val v = valueOf(value)
        var smallest = 1
        for (f in 0 until FUNCTIONS) {
            val i = index(f, v)
            if (!bit(i)) {
                smallest = 0
                bits[i / 8] = (bits[i / 8].toInt() or (1 shl (i % 8))).toByte()
            }
        }
        if (smallest == 0) count++
    }

    operator fun contains(value: ByteArray): Boolean {
        val v = valueOf(value)
        return (0 until FUNCTIONS).all { bit(index(it, v)) }
    }

    private fun bit(i: Int) = (bits[i / 8].toInt() shr (i % 8)) and 1 == 1

    private fun index(function: Int, v: Int): Int {
        // Int arithmetic on purpose: BiglyBT computes these in int, then widens to long
        val res = when (function) {
            0 -> v
            1 -> v * v
            2 -> v * A2 + B2
            3 -> v * A3 + B3
            else -> v * A4 + B4
        }
        return Math.abs(res % size)
    }

    /** The bencodable form (BloomFilterImpl.serialiseToMap). */
    fun toMap(): Map<String, Any> = mapOf("_impl" to IMPL, "_max" to size.toLong(), "_count" to count.toLong(), "map" to bits.copyOf())

    companion object {
        const val IMPL = ".BloomFilterAddOnly"
        private const val FUNCTIONS = 5
        private const val SEED = 0x51f7ac81
        private const val MULTIPLIER = 191
        private const val A2 = 2
        private const val A3 = 3
        private const val A4 = 5
        private const val B2 = 51
        private const val B3 = 145
        private const val B4 = 216

        /** Never bigger: 128 messages and 128 nodes need about 3 000 bits. */
        const val MAX_SIZE = 1 shl 20

        private fun oddSize(n: Int) = (n / 2) * 2 + 1

        fun valueOf(data: ByteArray): Int {
            var h = SEED
            for (b in data) h = h * MULTIPLIER + (b.toInt() and 0xff)
            return h
        }

        /** A filter received from another node, or null when it is not an add-only filter of a sane size. */
        fun fromMap(m: Map<*, *>): MsgSyncBloom? {
            if ((m["_impl"] as? ByteArray)?.toString(Charsets.UTF_8) != IMPL) return null
            val size = (m["_max"] as? Long)?.takeIf { it in 1..MAX_SIZE.toLong() && it % 2 == 1L }?.toInt() ?: return null
            val count = (m["_count"] as? Long)?.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toInt()
            val bits = (m["map"] as? ByteArray)?.takeIf { it.size == (size + 7) / 8 }
            return if (count != null && bits != null) MsgSyncBloom(size, bits.copyOf(), count) else null
        }
    }
}
