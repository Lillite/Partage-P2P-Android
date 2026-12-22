package fr.lillite.partage.bittorrent

import java.util.BitSet

/**
 * Info-hashes already tried by the DHT crawler, so a hash seen again in other nodes' samples is
 * not fetched again and again (bitmagnet keeps a stable Bloom filter for the same reason). Two
 * generations of [bits] bits each (512 kB at the default): once the current one holds
 * [perGeneration] hashes it becomes the old one, so a hash is retried after a few hundred
 * thousand others. False positives (about 1 % when full) only skip a hash.
 */
class RecentHashes(private val bits: Int = 1 shl 22, private val perGeneration: Int = 300_000) {
    private var current = BitSet(bits)
    private var old = BitSet(bits)
    private var count = 0

    /** True when [hex] was probably seen already; records it either way. */
    @Synchronized
    fun testAndAdd(hex: String): Boolean {
        val idx = indexes(hex) ?: return true
        val inCurrent = idx.all { current[it] }
        val seen = inCurrent || idx.all { old[it] }
        if (!inCurrent) {
            idx.forEach { current.set(it) }
            if (++count >= perGeneration) { old = current; current = BitSet(bits); count = 0 }
        }
        return seen
    }

    /** True when [hex] was probably seen already, without recording it (RS-60: checked before a quota is spent). */
    @Synchronized
    fun mightContain(hex: String): Boolean {
        val idx = indexes(hex) ?: return true
        return idx.all { current[it] } || idx.all { old[it] }
    }

    /** An info-hash is already uniformly random: four slices of it are the Bloom positions. */
    private fun indexes(hex: String): IntArray? {
        if (hex.length < 40) return null
        return IntArray(4) { i -> (hex.substring(i * 8, i * 8 + 8).toLongOrNull(16) ?: return null).toInt().and(Int.MAX_VALUE) % bits }
    }
}
