package fr.lillite.partage.core.search

import fr.lillite.partage.core.ContentId
import fr.lillite.partage.core.HitCheck
import fr.lillite.partage.core.HitInspector
import fr.lillite.partage.core.HitMark
import java.io.File

/**
 * Files downloaded to the end on this phone, kept after they are deleted (CF-38): a result that
 * is one of them, and not here any more, shows « Supprimé depuis ». One line per file in a
 * private file (« btih:… » or « ed2k:… », the date, the name); never in a diagnostic.
 */
class DownloadLog(private val file: File, private val max: Int = 20_000) {
    data class Entry(val key: String, val at: Long, val name: String)

    private val entries = LinkedHashMap<String, Entry>()
    private var loaded = false

    @Synchronized private fun load() {
        if (loaded) return
        loaded = true
        runCatching {
            if (file.isFile) file.forEachLine { l ->
                val p = l.split('\t', limit = 3)
                if (p.size == 3) p[1].toLongOrNull()?.let { entries[p[0]] = Entry(p[0], it, p[2]) }
            }
        }
    }

    /** Records a file finished here; a file already recorded keeps its first date. */
    @Synchronized fun record(id: ContentId, name: String, at: Long = System.currentTimeMillis()) {
        load()
        // The first time counts: an engine can announce a file finished again at start-up.
        if (id.key in entries) return
        val e = Entry(id.key, at, name.replace('\t', ' ').replace('\n', ' '))
        entries[e.key] = e
        while (entries.size > max) entries.remove(entries.keys.first())
        runCatching {
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.printWriter().use { w -> entries.values.forEach { w.print("${it.key}\t${it.at}\t${it.name}\n") } }
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }
    }

    @Synchronized fun get(id: ContentId): Entry? { load(); return entries[id.key] }

    @Synchronized fun clear() { entries.clear(); loaded = true; file.delete() }

    /** Marks a result downloaded before and not here any more ([present] marks win). */
    fun inspector(present: HitInspector): HitInspector = HitInspector { links ->
        val here = runCatching { present.inspect(links) }.getOrDefault(HitCheck())
        val have = setOf(HitMark.SHARED, HitMark.DOWNLOADING, HitMark.DOWNLOADED)
        if (here.marks.any { it in have }) return@HitInspector here
        val past = links.firstNotNullOfOrNull { l -> l.id?.let(::get) } ?: return@HitInspector here
        here + HitCheck(setOf(HitMark.DELETED), listOf("Téléchargé ici le ${day(past.at)}, plus dans tes transferts ni tes fichiers partagés"))
    }

    private fun day(t: Long) = java.time.Instant.ofEpochMilli(t).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        .format(java.time.format.DateTimeFormatter.ofPattern("d MMMM yyyy", java.util.Locale.FRENCH))
}
