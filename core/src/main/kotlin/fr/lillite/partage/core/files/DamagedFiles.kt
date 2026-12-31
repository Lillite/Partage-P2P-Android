package fr.lillite.partage.core.files

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.security.PrivateStore
import java.io.File

/**
 * PN-6, PN-8: a state file the app could not read is never lost: it stays beside the new one as
 * « <name>.illisible-<time> ». Its date is the moment it was put aside, so that the user can be
 * told for a while ([recent]).
 */
object DamagedFiles {
    private const val MARK = ".illisible-"
    private const val DEPTH = 3

    /** A damaged base whose rows are still to be taken back (BaseRepair). */
    private val PENDING = Regex("""\.abimee(-\d+)?$""")
    private const val TOLD_MS = 7 * 24 * 3_600_000L

    /** [f] renamed as the damaged version of [name]; with [last], the earlier ones of the same name go (large bases). */
    fun keep(f: File, name: String, last: Boolean = false) {
        val now = System.currentTimeMillis()
        if (last) f.parentFile?.listFiles { c -> c.name.startsWith(name + MARK) }.orEmpty().forEach { it.delete() }
        val to = generateSequence(0) { it + 1 }.map { File(f.parentFile, "$name$MARK$now" + if (it == 0) "" else "-$it") }.first { !it.exists() }
        if (f.renameTo(to)) to.setLastModified(now)
    }

    /** A copy of [f] beside it, before its owner, which could not read all of it, writes over it. */
    fun copy(f: File) {
        if (!f.isFile || f.length() == 0L) return
        PrivateStore.keepCopy(f)
        Journal.w("Données", "${f.name} abîmé, copie gardée à côté")
    }

    /** The names of the files of [dir] put aside in the last seven days, each once. */
    fun recent(dir: File, now: Long = System.currentTimeMillis()): List<String> =
        dir.walkTopDown().maxDepth(DEPTH).filter { it.isFile && (MARK in it.name || PENDING.containsMatchIn(it.name)) && now - it.lastModified() in -TOLD_MS..TOLD_MS }
            .map { it.name.substringBefore(MARK).replace(PENDING, "") }.distinct().sorted().toList()
}
