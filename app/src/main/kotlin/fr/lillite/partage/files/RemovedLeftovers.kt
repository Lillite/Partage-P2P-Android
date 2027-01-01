package fr.lillite.partage.files

import fr.lillite.partage.bittorrent.BtHistoryEntry
import java.io.File
import java.util.Locale

/**
 * « Restes inutilisés » (CF-53): what removed torrents left on the disk. The BitTorrent folder is the
 * phone's own Download folder by default, so nothing there is guessed: only the files the history
 * noted when a torrent was removed ([BtHistoryEntry.left]) can be listed.
 */
internal object RemovedLeftovers {
    /** The last blocks of a torrent can reach the disk a little after its removal. */
    private const val LATE_WRITE_MS = 60_000L

    /** What one torrent left: [files] to clean, shown as [shown] (the only file, or the folder they are in). */
    data class Left(val shown: File, val files: List<File>)

    /**
     * The files of [dir] a removed torrent of [history] left there and that no path of [used]
     * names. A folder is given whole only when it holds nothing but such files: what the user
     * put beside them is never taken along.
     */
    fun find(dir: File, used: Set<String>, history: List<BtHistoryEntry>): List<Left> {
        val root = dir.absolutePath + File.separator
        // the phone's storage ignores case: « Pack » and « pack » are the same folder
        val taken = used.mapTo(HashSet()) { key(File(it)) }
        val byTorrent = history.filter { it.removedAt > 0 }.map { e ->
            stillThere(e).filter { f -> f.path.startsWith(root, ignoreCase = true) && key(f) !in taken }
        }
        val free = byTorrent.flatten().mapTo(HashSet(), ::key)
        val whole = byTorrent.mapNotNull { files -> commonFolder(files, dir)?.takeIf { isFree(it, taken, free) } }.distinctBy(::key)
            .let { all -> all.filter { f -> all.none { it != f && f.startsWith(it) } } }
        val listed = HashSet<String>()
        return whole.map { Left(it, listOf(it)) } + byTorrent.flatMap { all ->
            // never twice: not inside a folder already given whole, nor with another torrent
            val files = all.filter { f -> whole.none { f.startsWith(it) } && listed.add(key(f)) }
            commonFolder(files, dir)?.let { listOf(Left(it, files)) } ?: files.map { Left(it, listOf(it)) }
        }
    }

    /** The files the removed torrent [e] left that are still there: with another date, it is another file under the same name. */
    fun stillThere(e: BtHistoryEntry): List<File> = if (e.removedAt <= 0) emptyList() else e.left.mapNotNull { l ->
        val f = File(l.path).absoluteFile
        val at = f.lastModified()
        f.takeIf { it.isFile && (at == l.modified || at in e.removedAt..e.removedAt + LATE_WRITE_MS) }
    }

    private fun key(f: File) = f.absolutePath.lowercase(Locale.ROOT)

    /** The folder of [dir] that holds all of [files]; null for a single file, or when that is [dir] itself. */
    private fun commonFolder(files: List<File>, dir: File): File? {
        if (files.size < 2) return null
        val common = generateSequence(files.first().parentFile) { it.parentFile }.first { p -> files.all { it.startsWith(p) } }
        return common.takeIf { it != dir.absoluteFile && it.startsWith(dir.absoluteFile) }
    }

    /** Whether nothing uses [folder] and it holds only [free] files. */
    private fun isFree(folder: File, taken: Set<String>, free: Set<String>): Boolean {
        val path = key(folder)
        if (taken.any { it == path || it.startsWith(path + File.separator) }) return false
        return folder.walkTopDown().filter { it.isFile }.all { key(it) in free }
    }
}
