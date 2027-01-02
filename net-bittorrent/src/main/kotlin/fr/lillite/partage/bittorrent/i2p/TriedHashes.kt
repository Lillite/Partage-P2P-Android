package fr.lillite.partage.bittorrent.i2p

import fr.lillite.partage.core.Journal
import java.io.File

/**
 * IP-1: the hashes the I2P catalogue already tried and when (ms), so a dead or private torrent is
 * not asked again, even after a restart; forgotten after [I2pCatalogue.TRIED_DAYS], at most
 * [I2pCatalogue.TRIED_MAX] kept. Not thread-safe: [I2pCatalogue] uses it under its queue's lock.
 */
internal class TriedHashes(private val file: File, private val now: () -> Long) {
    private val map = object : LinkedHashMap<String, Long>(I2pCatalogue.TRIED_MAX, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > I2pCatalogue.TRIED_MAX
    }

    /** Lines in [file], so that it is rewritten once it is mostly stale. */
    private var lines = 0

    @Volatile var loaded = false
        private set

    fun contains(h: String) = map.containsKey(h)

    fun add(h: String, at: Long) { map[h] = at }

    fun keys(): Set<String> = map.keys

    /** Reads [file] once; true the first time (the caller then drops these hashes from its queue). */
    fun load(): Boolean {
        if (loaded) return false
        loaded = true
        val oldest = now() - I2pCatalogue.TRIED_DAYS * DAY_MS
        runCatching {
            if (file.isFile) file.forEachLine { line -> read(line, oldest) }
        }.onFailure { Journal.w(TAG, "Catalogue I2P : liste des empreintes essayées illisible (${it.javaClass.simpleName})") }
        // rewritten when mostly stale, so the file never grows past about twice the kept list
        if (lines > 2 * map.size + SLACK) rewrite()
        return true
    }

    private fun read(line: String, oldest: Long) {
        lines++
        val h = line.substringBefore('\t')
        val at = line.substringAfter('\t', "").toLongOrNull()
        if (at != null && at >= oldest && HEX.matches(h)) map[h] = at
    }

    /** Adds [hashes], tried at [at], to the end of [file]. */
    fun save(hashes: List<String>, at: Long) {
        if (hashes.isEmpty()) return
        runCatching {
            file.parentFile?.mkdirs()
            file.appendText(hashes.joinToString("") { "$it\t$at\n" })
            lines += hashes.size
        }.onFailure { Journal.w(TAG, "Catalogue I2P : empreintes essayées non enregistrées (${it.javaClass.simpleName})") }
    }

    private fun rewrite() {
        runCatching {
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.bufferedWriter().use { w -> map.forEach { (h, at) -> w.write("$h\t$at\n") } }
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
            lines = map.size
        }.onFailure { Journal.w(TAG, "Catalogue I2P : liste des empreintes essayées non écrite (${it.javaClass.simpleName})") }
    }

    private companion object {
        const val TAG = "I2pCatalogue"
        const val SLACK = 1_000
        const val DAY_MS = 86_400_000L
        val HEX = Regex("^[0-9a-f]{40}$")
    }
}
