package fr.lillite.partage.core.net

import fr.lillite.partage.core.files.writeTextAtomically
import java.io.File

/**
 * How fast each peer sent us each file, the last times we met it (CX-22): at the next start, the
 * peers that were fast are contacted first. It only changes the order of the contacts, never what
 * is sent or to whom, and no peer is ever left out because of it.
 *
 * Bounded: at most [max] entries (file, peer), the least recently seen go first. Kept in [file]
 * (one line per entry, written atomically) when given; in memory only otherwise.
 */
class PeerSpeedMemory(
    private val file: File? = null,
    private val max: Int = MAX_ENTRIES,
    /** Start of this run: a speed seen before it is replaced by the first one seen in this run. */
    private val runStart: Long = System.currentTimeMillis(),
) {
    private class Entry(var bytesPerSecond: Long, var seenAt: Long)

    // access order: the eldest entry is the one not seen for the longest time
    private val map = object : LinkedHashMap<String, Entry>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean = size > max
    }
    private var dirty = false


    init {
        file?.takeIf { it.isFile }?.let { f -> runCatching { load(f.readLines()) } }
    }

    val size: Int get() = synchronized(map) { map.size }

    /**
     * [peer] sent [fileKey] at [bytesPerSecond]: the best of this run is kept (a new run starts from
     * what it really gets, so an old peak does not stay forever).
     */
    fun record(fileKey: String, peer: String, bytesPerSecond: Long, now: Long = System.currentTimeMillis()) {
        if (bytesPerSecond <= 0 || fileKey.isBlank() || peer.isBlank()) return
        val key = key(fileKey, peer)
        synchronized(map) {
            val e = map[key]
            when {
                e == null -> map[key] = Entry(bytesPerSecond, now)
                e.seenAt < runStart || bytesPerSecond > e.bytesPerSecond -> { e.bytesPerSecond = bytesPerSecond; e.seenAt = now }
                else -> e.seenAt = now
            }
            dirty = true
        }
    }

    /** Speed [peer] reached for [fileKey], 0 when unknown. */
    fun speed(fileKey: String, peer: String): Long = synchronized(map) { map[key(fileKey, peer)]?.bytesPerSecond ?: 0L }

    /** The [n] fastest peers known for [fileKey], fastest first. */
    fun fastest(fileKey: String, n: Int): List<Pair<String, Long>> {
        val prefix = fileKey + TAB
        return synchronized(map) {
            map.entries.asSequence().filter { it.key.startsWith(prefix) }
                .map { it.key.substring(prefix.length) to it.value.bytesPerSecond }.toList()
        }.sortedByDescending { it.second }.take(n)
    }

    /** Forgets everything known for [fileKey] (the torrent or download was removed). */
    fun forget(fileKey: String) {
        val prefix = fileKey + TAB
        synchronized(map) { if (map.keys.removeIf { it.startsWith(prefix) }) dirty = true }
    }

    /** Writes the memory when it changed since the last save. */
    fun save() {
        val f = file ?: return
        // one save at a time: an older snapshot never lands after a newer one
        synchronized(saveLock) { saveLocked(f) }
    }

    private val saveLock = Any()

    private fun saveLocked(f: File) {
        val text = synchronized(map) {
            if (!dirty) return
            dirty = false
            map.entries.joinToString(separator = "\n", postfix = "\n") { (k, e) -> listOf(k, e.bytesPerSecond, e.seenAt).joinToString(TAB) }
        }
        runCatching { f.writeTextAtomically(text) }.onFailure { synchronized(map) { dirty = true } }
    }

    private fun load(lines: List<String>) {
        synchronized(map) {
            for (line in lines) parse(line)?.let { (k, e) -> map[k] = e }
        }
    }

    /** One saved line (file, peer, speed, date), or null when it is damaged. */
    private fun parse(line: String): Pair<String, Entry>? {
        val p = line.split('\t')
        val speed = p.getOrNull(2)?.toLongOrNull()?.takeIf { it > 0 }
        val seen = p.getOrNull(3)?.toLongOrNull()
        return if (p.size == 4 && speed != null && seen != null) key(p[0], p[1]) to Entry(speed, seen) else null
    }

    private fun key(fileKey: String, peer: String) = fileKey.replace('\t', ' ').replace('\n', ' ') + TAB +
        peer.replace('\t', ' ').replace('\n', ' ')

    companion object {
        /** Entries kept at most (file, peer): about 1 MB on disk at the very most. */
        const val MAX_ENTRIES = 10_000

        private const val TAB = "\t"
    }
}
