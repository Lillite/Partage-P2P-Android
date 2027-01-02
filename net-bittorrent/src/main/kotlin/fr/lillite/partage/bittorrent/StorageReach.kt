package fr.lillite.partage.bittorrent

import java.io.File
import java.io.RandomAccessFile

/** How a torrent was running when its storage went away, to start it again the same way. */
enum class AwayPause { NONE, QUEUED, FORCED }

/** A torrent larger than the room left where it goes: it starts, then waits for room. */
data class NoRoom(val name: String, val bytes: Long, val freeBytes: Long)

/** A file longer than the storage it goes to can hold ([limit]): a card or a key in FAT32. */
data class TooLarge(val file: String, val bytes: Long, val limit: Long)

/**
 * A torrent left where it was: [folder] has files of the same names, which are not its own, or cannot hold one of its files ([tooLarge]),
 * or not [missing] bytes more of room.
 */
data class MoveRefused(val name: String, val folder: String, val tooLarge: TooLarge? = null, val missing: Long = 0)

/** Whether a download folder can be reached now: a memory card may be out, or not mounted yet after a reboot. */
internal object StorageReach {
    /** Whether a move from [a] to [b] copies; null when the system does not say. */
    fun sameStorage(a: File, b: File): Boolean? = runCatching { device(a) == device(b) }.getOrNull()

    private fun device(f: File): Any = java.nio.file.Files.getAttribute(generateSequence(f.absoluteFile) { it.parentFile }.first { it.exists() }.toPath(), "unix:dev")

    /** The dates of a card go by two seconds. */
    private const val CLOCK_STEP_MS = 2_000L

    private const val PIECE = 65_536
    private const val PIECES = 16
    private const val WHOLE = PIECE * PIECES

    /**
     * Whether [copy] was made by a move begun at [since] and cut short, its complete [original] still here:
     * nothing is in it that is not in the original. libtorrent gives the copy its full size first: what it
     * had no time to write is zeros.
     */
    fun isCutCopy(copy: File, original: File, since: Long): Boolean {
        if (!copy.isFile || !original.isFile || copy.length() > original.length()) return false
        if (copy.lastModified() < since - CLOCK_STEP_MS) return false
        // in doubt (the same file under two names, unreadable): not ours
        return runCatching { !java.nio.file.Files.isSameFile(copy.toPath(), original.toPath()) && partOf(copy, original) }.getOrDefault(false)
    }

    /** [copy], or for a large one pieces spread over it, the first and the last ones included: as in [original], or still empty. */
    private fun partOf(copy: File, original: File): Boolean = RandomAccessFile(copy, "r").use { c ->
        RandomAccessFile(original, "r").use { o ->
            val size = if (c.length() <= WHOLE) c.length().toInt() else PIECE
            val last = c.length() - size
            (0 until PIECES).map { last * it / (PIECES - 1) }.distinct().all { at ->
                val mine = ByteArray(size)
                val theirs = ByteArray(mine.size)
                c.seek(at)
                c.readFully(mine)
                o.seek(at)
                o.readFully(theirs)
                mine.indices.all { mine[it] == theirs[it] || mine[it] == 0.toByte() }
            }
        }
    }

    /**
     * True when [dir] is there, or can be made (a folder the user deleted, a new one): libtorrent would
     * make it too. A card that is out leaves neither.
     */
    fun reachable(dir: File): Boolean {
        if (dir.exists()) return dir.isDirectory && dir.canRead()
        val above = generateSequence(dir.absoluteFile.parentFile) { it.parentFile }.firstOrNull { it.exists() }
        if (above != null && above.isDirectory && above.canWrite()) return true
        return dir.mkdirs() || dir.isDirectory
    }
}
