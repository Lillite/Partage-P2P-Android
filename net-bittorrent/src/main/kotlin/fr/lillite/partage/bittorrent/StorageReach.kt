package fr.lillite.partage.bittorrent

import java.io.File

/** How a torrent was running when its storage went away, to start it again the same way. */
enum class AwayPause { NONE, QUEUED, FORCED }

/** A torrent larger than the room left where it goes: it starts, then waits for room. */
data class NoRoom(val name: String, val bytes: Long, val freeBytes: Long)

/** A file longer than the storage it goes to can hold ([limit]): a card or a key in FAT32. */
data class TooLarge(val file: String, val bytes: Long, val limit: Long)

/** A torrent left where it was: [folder] has files of the same names, which are not its own, or cannot hold one of its files ([tooLarge]). */
data class MoveRefused(val name: String, val folder: String, val tooLarge: TooLarge? = null)

/** Whether a download folder can be reached now: a memory card may be out, or not mounted yet after a reboot. */
internal object StorageReach {
    /** The dates of a card go by two seconds. */
    private const val CLOCK_STEP_MS = 2_000L

    /** Whether [copy] was made by a move begun at [since] and cut short: its [original] is still here, no shorter. */
    fun isCutCopy(copy: File, original: File, since: Long): Boolean =
        copy.isFile && original.isFile && original.length() >= copy.length() && copy.lastModified() >= since - CLOCK_STEP_MS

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
