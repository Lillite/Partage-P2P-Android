package fr.lillite.partage.core.backup

import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.core.i18n.Texts
import java.io.File
import java.io.IOException

/**
 * The files another phone sends (PN-2, PN-12). They wait in a hidden folder beside the downloads
 * until everything arrived, then take their place: one of this phone with the same name stays, the
 * one that arrived gets « (1) ». Nothing of a passage that did not end stays on the phone, even
 * when the app was killed: [marker] keeps what to delete, until [done]. With [kept] (PN-25), what was
 * received waits for the next passage instead.
 */
@Suppress("TooManyFunctions") // one function per step of a file, from its first byte to its place
class Arrivals(
    private val marker: File,
    private val kept: KeptParts? = null,
    private val write: (File, String) -> Unit = { f, text -> f.writeTextAtomically(text) },
    private val freeBytes: (File) -> Long = File::getUsableSpace,
) {
    /** One file received: [waiting] here, wanted at [target] (inside [base]). */
    private class Arrived(val name: String, val waiting: File, val target: File, val base: File)

    private val arrived = ArrayList<Arrived>()
    private val folders = LinkedHashMap<File, File>()
    private val placed = LinkedHashMap<String, File>()

    /** Files of this phone renamed for one received: where they are, and their name. */
    private val aside = ArrayList<Pair<File, File>>()

    /**
     * How many bytes are missing for [sizes] (folder → bytes to come), 0 when everything fits with
     * [MARGIN] left. [storageOf] tells which folders share the same storage.
     */
    fun missing(sizes: Map<File, Long>, storageOf: (File) -> Any = { it }): Long =
        sizes.entries.groupBy { storageOf(it.key) }.values.sumOf { same ->
            val free = same.minOf { freeBytes(it.key) }
            (same.sumOf { it.value } + MARGIN - free).coerceAtLeast(0)
        }

    /** Where to write the file that will go to [target]; [name] is its name in the offer. One kept from a cut passage is given back. */
    fun waiting(name: String, target: File, base: File): File {
        val before = kept?.get(name)
        if (before != null) {
            before.file.parentFile?.let { folders[base] = it }
            return before.file.also { arrived += Arrived(name, it, target, base) }
        }
        val dir = folders.getOrPut(base) {
            kept?.all?.firstOrNull { it.base == base.path }?.file?.parentFile ?: File(base, FOLDER + java.util.UUID.randomUUID()).also { d ->
                note(d)
                if (!d.mkdirs()) throw IOException(Texts.get("handover.noFolder", d.path))
            }
        }
        // never a file already there: one forgotten by a power cut is not the start of this one
        val used = arrived.mapTo(HashSet()) { it.waiting }
        val file = generateSequence(arrived.size) { it + 1 }.map { File(dir, it.toString()) }.first { it !in used && !it.exists() }
        return file.also { arrived += Arrived(name, it, target, base) }
    }

    /** [waiting], for an [item] received by pieces: noted in [kept] before its first byte. */
    fun waiting(item: Handover.Item, target: File, base: File): File {
        val known = checkNotNull(kept)[item.name] != null
        val file = waiting(item.name, target, base)
        if (!known) {
            if (!file.createNewFile()) throw IOException(Texts.get("files.renameFailed", file, file))
            kept.put(KeptParts.Part(item.name, base.path, file.path, item.size, item.stamp))
        }
        return file
    }

    /** What is left of a cut passage stays for the next one. Without anything received, nothing stays. */
    fun leave() {
        if (kept == null || kept.bytes == 0L) clear()
    }

    /**
     * Everything arrived: each file takes its place. Returns where each went, by its name in the
     * offer. A failure takes back those already placed: nothing half done. A file whose name cannot
     * change ([keepsItsName]) keeps it: the one of this phone is renamed instead.
     */
    fun settle(unfinishedSuffix: String = "", keepsItsName: (File) -> Boolean = { false }): Map<String, File> {
        try {
            arrived.forEach { place(it, unfinishedSuffix, keepsItsName(it.target)) }
        } catch (e: IOException) {
            undo()
            throw e
        }
        return placed
    }

    /** Takes back what [settle] did: the files received go, or wait again, those of this phone have their names again. */
    fun undo() {
        val waited = arrived.associate { it.name to it.waiting }
        placed.forEach { (name, f) ->
            // a name only taken, its file still waiting: never put over it
            val back = waited[name]?.takeIf { kept != null && !it.exists() }
            if (back == null || !f.renameTo(back)) f.delete()
        }
        placed.clear()
        // no longer to delete: a file of this phone may take its name back
        done()
        aside.forEach { (here, name) -> here.renameTo(name) }
    }

    private fun place(a: Arrived, unfinishedSuffix: String, fixed: Boolean) {
        a.target.parentFile?.mkdirs()
        checkInside(a.target, a.base)
        val to = if (fixed) a.target else claim(a.target, unfinishedSuffix).also { placed[a.name] = it }
        // checked on the name really used too, once it exists
        checkInside(to, a.base)
        if (fixed) {
            if (to.exists()) {
                val other = freeName(to)
                move(to, other)
                aside += other to to
            }
            note(to)
        }
        kept?.get(a.name)?.let { kept.put(it.copy(placed = to.path)) }
        move(a.waiting, to)
        placed[a.name] = to
    }

    private fun checkInside(f: File, base: File) {
        if (!f.canonicalPath.startsWith(base.canonicalPath + File.separator)) throw IOException(Texts.get("handover.outside", f.path))
    }

    private fun move(from: File, to: File) {
        if (!from.renameTo(to)) throw IOException(Texts.get("files.renameFailed", from, to))
    }

    /** A free name taken at once, by an empty file: a download of this phone may be running beside. */
    private fun claim(target: File, unfinishedSuffix: String): File {
        while (true) {
            val to = freeName(target, unfinishedSuffix)
            note(to)
            if (to.createNewFile()) return to
            // taken in between: that file is not ours
            marker.writeTextAtomically(marker.readLines().dropLast(1).joinToString("") { it + "\n" })
        }
    }

    /** Known before it exists: a kill never leaves it forgotten. */
    private fun note(f: File) {
        marker.parentFile?.mkdirs()
        java.io.FileOutputStream(marker, true).use {
            it.write((f.absolutePath + "\n").toByteArray())
            it.fd.sync()
        }
    }

    /** The files placed belong to the downloads of this phone from now on. */
    fun done() = rewrite(marker, folders.values.map { it.absolutePath }, write)

    /** Deletes what still waits. */
    fun clear() {
        clean(marker)
        kept?.forget()
    }

    companion object {
        const val FOLDER = ".passage-"

        /** Room always left on the phone. */
        const val MARGIN = 256L * 1024 * 1024

        /** What the end of the app left in its place, before any download knew it, waits again for the next passage. */
        fun takeBack(marker: File, kept: KeptParts) {
            val lines = if (marker.isFile) marker.readLines() else emptyList()
            val back = kept.takeBack(lines.toSet())
            // their names are free: a file of this phone may take them
            if (back.isNotEmpty()) rewrite(marker, lines - back)
        }

        /**
         * Only [lines] stay in [marker]. A storage too full for that: the old list goes first. It would name
         * files that are no longer those of a passage, to be deleted at the next start.
         */
        private fun rewrite(marker: File, lines: List<String>, write: (File, String) -> Unit = { f, text -> f.writeTextAtomically(text) }) {
            if (!marker.isFile) return
            val text = lines.joinToString("") { it + "\n" }
            try {
                write(marker, text)
            } catch (_: IOException) {
                marker.delete()
                runCatching { write(marker, text) }
            }
        }

        /** [done], by a start that comes after the end of the app. */
        fun keepPlaced(marker: File) {
            if (marker.isFile) marker.writeTextAtomically(marker.readLines().filter { File(it).name.startsWith(FOLDER) }.joinToString("") { it + "\n" })
        }

        /** Deletes what a passage left behind, here or before the app was killed; not what waits for the next one in [kept]. */
        @Synchronized fun clean(marker: File, kept: Set<File> = emptySet()) {
            if (!marker.isFile) return
            // what could not be deleted yet, a card taken out: later. The rest is forgotten: another file may take its name
            val left = marker.readLines().filter { it.isNotBlank() }.map(::File).filter { it in kept || it.parentFile?.exists() != true || !delete(it) }
            if (left.isEmpty()) marker.delete() else marker.writeTextAtomically(left.joinToString("") { it.absolutePath + "\n" })
        }

        /** True when nothing is left to do for [f]; a folder not made by [waiting] is never touched. */
        private fun delete(f: File): Boolean = when {
            !f.exists() -> true
            !f.isDirectory -> f.delete()
            else -> !f.name.startsWith(FOLDER) || f.deleteTree()
        }

        /**
         * [target], or « name (1).ext » when a file has that name. A file still marked unfinished by
         * [unfinishedSuffix] loses that mark once complete: its name without it must be free too.
         * [taken] tells other names already promised.
         */
        fun freeName(target: File, unfinishedSuffix: String = "", taken: (File) -> Boolean = { false }): File {
            val mark = if (unfinishedSuffix.isNotEmpty() && target.name.endsWith(unfinishedSuffix)) unfinishedSuffix else ""
            val whole = target.name.removeSuffix(mark)
            val dot = whole.lastIndexOf('.').takeIf { it > 0 } ?: whole.length
            return generateSequence(0) { it + 1 }
                .map { n -> if (n == 0) whole else whole.substring(0, dot) + " ($n)" + whole.substring(dot) }
                .map { name -> File(target.parentFile, name + mark) to File(target.parentFile, name) }
                .first { (a, b) -> !a.exists() && !b.exists() && !taken(a) }.first
        }
    }
}
