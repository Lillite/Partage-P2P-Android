package fr.lillite.partage.ed2k

import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** What the network knows of one of our shared files. */
data class RarityInfo(val sources: Int, val checkedAt: Long) {
    /** Few other copies: we may be one of the last to share it. */
    val rare: Boolean get() = sources <= RARE_SOURCES

    companion object { const val RARE_SOURCES = 2 }
}

/**
 * Rarity of the shared files (mods' "rare file" column and PowerShare of rare files): one
 * Kad source lookup at a time, at most one every [gapSec], each file again after
 * [maxAgeSec]. Kad lookups are the cheap kind eMule itself runs for every download, never a
 * server request (servers ban clients that ask too often). Kept in rarete.tsv: "md4 \t sources \t checkedAt".
 */
class Rarity(
    dataDir: File,
    /** Other sources Kad returns for (md4, size) (ourselves left out), or null if Kad is not ready. */
    private val lookup: suspend (String, Long) -> Int?,
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
    private val gapSec: Long = 180,
    private val maxAgeSec: Long = 24 * 3600L,
) {
    private val file = File(dataDir, "rarete.tsv")
    private val known = ConcurrentHashMap<String, RarityInfo>()
    @Volatile private var lastLookup = 0L
    @Volatile private var busy = false
    @Volatile private var dirty = false

    init {
        runCatching {
            if (file.isFile) file.forEachLine { l ->
                val p = l.split('\t')
                if (p.size >= 3) {
                    val s = p[1].toIntOrNull(); val t = p[2].toLongOrNull()
                    if (s != null && t != null && p[0].length == 32) known[p[0].lowercase()] = RarityInfo(s, t)
                }
            }
        }
    }

    fun get(md4Hex: String): RarityInfo? = known[md4Hex.lowercase()]

    /** Copies what we know onto the entries (for the upload score). */
    fun apply(files: List<SharedEntry>) {
        for (e in files) e.networkSources = known[e.known.md4Hex.lowercase()]?.sources ?: -1
    }

    /** The file to look up now, if any: never looked up first, then the oldest. */
    fun due(files: List<SharedEntry>): SharedEntry? {
        val t = now()
        if (busy || t - lastLookup < gapSec) return null
        return files.filter { (known[it.known.md4Hex.lowercase()]?.checkedAt ?: 0L) <= t - maxAgeSec }
            .minByOrNull { known[it.known.md4Hex.lowercase()]?.checkedAt ?: 0L }
    }

    /** One step: looks up the due file. Returns true if a lookup was made. */
    suspend fun tick(files: List<SharedEntry>): Boolean {
        val e = due(files) ?: return false
        busy = true
        lastLookup = now()
        try {
            val n = lookup(e.known.md4Hex, e.known.size) ?: return false
            val info = RarityInfo(n.coerceAtLeast(0), now())
            known[e.known.md4Hex.lowercase()] = info
            e.networkSources = info.sources
            dirty = true
            return true
        } finally {
            busy = false
        }
    }

    /** Forgets files no longer shared and writes the file if it changed. */
    fun save(files: List<SharedEntry>) {
        val keep = files.map { it.known.md4Hex.lowercase() }.toSet()
        if (known.keys.retainAll(keep)) dirty = true
        if (!dirty) return
        dirty = false
        runCatching {
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(known.entries.joinToString("") { "${it.key}\t${it.value.sources}\t${it.value.checkedAt}\n" })
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }
    }
}
