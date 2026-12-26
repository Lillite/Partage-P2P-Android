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

    /**
     * The files of [dir] a removed torrent of [history] left there and that no path of [used]
     * names. A folder is given whole only when it holds nothing but such files: what the user
     * put beside them is never taken along.
     */
    fun find(dir: File, used: Set<String>, history: List<BtHistoryEntry>): List<File> {
        val root = dir.absolutePath + File.separator
        // the phone's storage ignores case: « Pack » and « pack » are the same folder
        val taken = used.mapTo(HashSet()) { key(File(it)) }
        val byTorrent = history.filter { it.removedAt > 0 }.map { e ->
            e.left.map { File(it).absoluteFile }.filter { f ->
                f.path.startsWith(root, ignoreCase = true) && key(f) !in taken &&
                    // a file written since then is another one, under the same name
                    f.isFile && f.lastModified() <= e.removedAt + LATE_WRITE_MS
            }
        }
        val free = byTorrent.flatten().mapTo(HashSet(), ::key)
        return byTorrent.flatMap { files -> wholeFolder(files, dir, taken, free)?.let(::listOf) ?: files }.distinctBy(::key)
    }

    private fun key(f: File) = f.absolutePath.lowercase(Locale.ROOT)

    /** The folder that holds all of [files] and nothing else, inside [dir] and used by nothing; null otherwise. */
    private fun wholeFolder(files: List<File>, dir: File, taken: Set<String>, free: Set<String>): File? {
        if (files.size < 2) return null
        val common = generateSequence(files.first().parentFile) { it.parentFile }.first { p -> files.all { it.startsWith(p) } }
        val path = key(common)
        val inside = common != dir.absoluteFile && common.startsWith(dir.absoluteFile)
        if (!inside || taken.any { it == path || it.startsWith(path + File.separator) }) return null
        return common.takeIf { c -> c.walkTopDown().filter { it.isFile }.all { key(it) in free } }
    }
}
