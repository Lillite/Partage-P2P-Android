package fr.lillite.partage.bittorrent

import java.net.InetAddress

/**
 * RS-60: anti-poisoning of the index. A node that floods us with made-up hashes (or many nodes of
 * one network block, the usual Sybil set-up) cannot fill the metadata queue: at most [perNode] new
 * hashes per [windowMs] from one address, and [perBlock] from one block (/24 in IPv4, /48 in
 * IPv6). Only hashes new to the index count, so an honest node, even a big one asked every minute,
 * stays far below. Bounded: the least recently used addresses are forgotten first.
 */
class SampleQuota(
    private val perNode: Int = PER_NODE,
    private val perBlock: Int = PER_BLOCK,
    private val windowMs: Long = WINDOW_MS,
    private val maxKeys: Int = MAX_KEYS,
) {
    private class Count(var since: Long, var n: Int)

    private val counts = object : java.util.LinkedHashMap<String, Count>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Count>?) = size > maxKeys
    }

    /** One new hash from [ip] at [now]: true if it may enter the queue (and counted), false over the quota. */
    @Synchronized fun take(ip: String, now: Long = System.currentTimeMillis()): Boolean {
        val block = blockOf(ip) ?: return true // not a literal address: nothing to count it by
        val node = count("n:$ip", now)
        val net = count("b:$block", now)
        if (node.n >= perNode || net.n >= perBlock) return false
        node.n++
        net.n++
        return true
    }

    /** A hash counted by [take] that did not enter the queue after all (full, or a race): given back. */
    @Synchronized fun refund(ip: String) {
        val block = blockOf(ip) ?: return
        listOf("n:$ip", "b:$block").forEach { k -> counts[k]?.let { if (it.n > 0) it.n-- } }
    }

    private fun count(key: String, now: Long): Count {
        val c = counts.getOrPut(key) { Count(now, 0) }
        if (now - c.since >= windowMs) {
            c.since = now
            c.n = 0
        }
        return c
    }

    companion object {
        const val PER_NODE = 2_000
        const val PER_BLOCK = 5_000
        const val WINDOW_MS = 3_600_000L
        const val MAX_KEYS = 50_000

        /** The /24 (IPv4) or /48 (IPv6) of a literal address; null for a name or anything else. */
        fun blockOf(ip: String): String? {
            val literal = ip.trim().removePrefix("/").removeSurrounding("[", "]")
            val looksLiteral = literal.isNotEmpty() && (literal.contains(':') || literal.all { it.isDigit() || it == '.' })
            if (!looksLiteral) return null
            // A literal is parsed without any DNS lookup.
            val bytes = runCatching { InetAddress.getByName(literal).address }.getOrNull() ?: return null
            val keep = if (bytes.size == 4) 3 else 6
            return bytes.take(keep).joinToString(".") { (it.toInt() and 0xff).toString() } + "/" + keep * 8
        }
    }
}
