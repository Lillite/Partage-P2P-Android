package fr.lillite.partage.ed2k

import java.net.Inet4Address
import java.net.InetAddress

/**
 * IPv4 ranges typed by the user (ScarAngel's white list and static filter): one per entry,
 * "1.2.3.4", "1.2.3.0/24" or "1.2.3.4-1.2.3.200". Bad entries are ignored (see [invalid]).
 */
class IpRanges(entries: List<String>) {
    private val ranges: List<LongArray> = entries.mapNotNull { parse(it) }
    val invalid: List<String> = entries.filter { it.isNotBlank() && parse(it) == null }
    val isEmpty: Boolean get() = ranges.isEmpty()

    fun contains(a: InetAddress?): Boolean {
        if (a !is Inet4Address || ranges.isEmpty()) return false
        val v = toLong(a.address)
        return ranges.any { v >= it[0] && v <= it[1] }
    }

    companion object {
        fun parse(raw: String): LongArray? = runCatching {
            val s = raw.trim()
            when {
                s.isEmpty() -> null
                '/' in s -> {
                    val bits = s.substringAfter('/').toInt().takeIf { it in 0..32 } ?: return null
                    val base = ip(s.substringBefore('/')) ?: return null
                    val mask = if (bits == 0) 0L else (0xFFFFFFFFL shl (32 - bits)) and 0xFFFFFFFFL
                    longArrayOf(base and mask, (base and mask) or (mask.inv() and 0xFFFFFFFFL))
                }
                '-' in s -> {
                    val a = ip(s.substringBefore('-')) ?: return null
                    val b = ip(s.substringAfter('-')) ?: return null
                    longArrayOf(minOf(a, b), maxOf(a, b))
                }
                else -> ip(s)?.let { longArrayOf(it, it) }
            }
        }.getOrNull()

        private fun ip(s: String): Long? {
            val p = s.trim().split('.')
            if (p.size != 4) return null
            var v = 0L
            for (x in p) { val n = x.toIntOrNull()?.takeIf { it in 0..255 } ?: return null; v = (v shl 8) or n.toLong() }
            return v
        }

        private fun toLong(b: ByteArray): Long = b.fold(0L) { acc, x -> (acc shl 8) or (x.toLong() and 0xFF) }
    }
}
