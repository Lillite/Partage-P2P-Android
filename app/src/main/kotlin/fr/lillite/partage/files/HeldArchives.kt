package fr.lillite.partage.files

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.decodeKeepingTheRest
import fr.lillite.partage.core.files.writeTextAtomically
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * « Delete after extraction » for an archive a torrent of the list still uses: moving it away would
 * break the sharing of that torrent. It waits here, across restarts, and goes to the trash once no
 * torrent uses it any more. Size and date go with the path: another file that takes the same name
 * later is never touched, and the archive is found again when its torrent is moved or renamed.
 */
class HeldArchives(
    private val file: File,
    /** Paths used by the torrents, null when they cannot be told now. */
    private val inUse: () -> Set<String>?,
    private val now: () -> Long = System::currentTimeMillis,
    /** False when the file could not be moved to the trash. */
    private val trash: (File) -> Boolean,
) {
    /** [lostAt]: when it was first not there, 0 while it is. */
    @Serializable
    private data class Held(val path: String, val size: Long, val date: Long, val lostAt: Long = 0) {
        fun isAt(f: File) = f.isFile && f.length() == size && f.lastModified() == date
    }

    private val json = Json { ignoreUnknownKeys = true }
    private var held: List<Held> = runCatching { json.decodeKeepingTheRest(ListSerializer(Held.serializer()), file.readText()) }.getOrNull().orEmpty()

    /** [archive] was unpacked and the user wants it deleted: now, or once its torrent is gone. */
    @Synchronized fun unpacked(archive: File) {
        if (inUse()?.uses(archive) == false) {
            trash(archive)
            return
        }
        Journal.i(TAG, "Archive gardée tant que son torrent est dans la liste : ${archive.name}")
        keep(held.filter { it.path != archive.absolutePath } + stamp(archive))
    }

    /** The archives whose torrent left the list go to the trash; none when [wanted] is off now (the user keeps them). */
    @Synchronized fun sweep(wanted: Boolean) {
        if (held.isEmpty()) return
        if (!wanted) return keep(emptyList())
        val used = inUse() ?: return
        keep(held.mapNotNull { next(it, used) })
    }

    /** The user took [path] back from the trash: it is theirs to keep. */
    @Synchronized fun forget(path: String) = keep(held.filter { it.path != path })

    /** What becomes of [h] at this look; null once nothing is left to do. */
    private fun next(h: Held, used: Set<String>): Held? {
        val f = File(h.path)
        return when {
            // still shared (its date changes when the torrent repairs it)
            f.isFile && used.uses(f) -> stamp(f)

            h.isAt(f) -> if (trash(f)) null else h

            else -> movedTo(h, used) ?: h.copy(lostAt = if (h.lostAt == 0L) now() else h.lostAt).takeIf { now() - it.lostAt < FORGET_MS }
        }
    }

    /** Its torrent was moved or renamed: the same file, elsewhere among those of the torrents. */
    private fun movedTo(h: Held, used: Set<String>): Held? =
        used.asSequence().map(::File).firstOrNull { it.length() == h.size && (it.name == File(h.path).name || it.lastModified() == h.date) }?.let(::stamp)

    private fun stamp(f: File) = Held(f.absolutePath, f.length(), f.lastModified())

    private fun keep(list: List<Held>) {
        if (list == held) return
        held = list
        runCatching { file.writeTextAtomically(json.encodeToString(ListSerializer(Held.serializer()), list)) }
            .onFailure { Journal.w(TAG, "Archives en attente non enregistrées", it) }
    }

    private fun Set<String>.uses(f: File) = f.absolutePath in this || runCatching { f.canonicalPath }.getOrNull() in this

    private companion object {
        const val TAG = "Fichiers"

        /** An archive not found for that long was deleted or taken elsewhere by the user. */
        const val FORGET_MS = 7 * 24 * 3_600_000L
    }
}
