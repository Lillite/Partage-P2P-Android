package fr.lillite.partage.files

import fr.lillite.partage.ArchiveAfter
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.decodeKeepingTheRest
import fr.lillite.partage.core.files.writeTextAtomically
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * What becomes of an archive once unpacked (CF-91), by the user's choice for its torrent, public or
 * private. Moving away one that a torrent of the list still uses would break its sharing: with « while
 * the torrent is in the list », it waits here, across restarts, and goes to the trash once no torrent
 * uses it any more. Size and date go with the path: another file that takes the same name later is never
 * touched, and the archive is found again when its torrent is moved or renamed.
 */
class HeldArchives(
    private val file: File,
    /** Paths used by the torrents, each with whether a private one uses it; null when they cannot be told now. */
    private val inUse: () -> Map<String, Boolean>?,
    /** The user's choice for a private torrent (true), a public one (false), no torrent (null). */
    private val choice: (Boolean?) -> ArchiveAfter,
    private val now: () -> Long = System::currentTimeMillis,
    /** False when the file could not be moved to the trash. */
    private val trash: (File) -> Boolean,
) {
    /**
     * [lostAt]: when it was first not there, 0 while it is. [private]: its torrent, null while not known.
     */
    @Serializable
    private data class Held(val path: String, val size: Long, val date: Long, val lostAt: Long = 0, val private: Boolean? = null) {
        fun isAt(f: File) = f.isFile && f.length() == size && f.lastModified() == date
    }

    private val json = Json { ignoreUnknownKeys = true }
    private var held: List<Held> = runCatching { json.decodeKeepingTheRest(ListSerializer(Held.serializer()), file.readText()) }.getOrNull().orEmpty()

    /** [archive] was just unpacked. */
    @Synchronized fun unpacked(archive: File) {
        val others = held.filter { it.path != archive.absolutePath }
        val used = inUse()
        val private = used?.owner(archive)
        val after = choice(private)
        when {
            // whose it is will be known later: nothing is decided before
            used == null -> keep(others + stamp(archive, null))

            after == ArchiveAfter.DELETE -> trash(archive)

            after == ArchiveAfter.WITH_TORRENT -> {
                Journal.i(TAG, "Archive gardée tant que son torrent est dans la liste : ${archive.name}")
                keep(others + stamp(archive, private))
            }
        }
    }

    /** The archives whose torrent left the list go to the trash. */
    @Synchronized fun sweep() {
        if (held.isEmpty()) return
        val used = inUse() ?: return
        keep(held.mapNotNull { next(it, used) })
    }

    /** The user took [path] back from the trash: it is theirs to keep. */
    @Synchronized fun forget(path: String) = keep(held.filter { it.path != path })

    /** What becomes of [h] at this look; null once nothing is left to do. */
    private fun next(h: Held, used: Map<String, Boolean>): Held? {
        val f = File(h.path)
        val owner = used.owner(f)
        val after = choice(owner ?: h.private)
        // kept from now on, or unpacked while its torrent could not be read and deleted at once by the user's choice
        if (after == ArchiveAfter.KEEP) return null
        val waits = after == ArchiveAfter.WITH_TORRENT || h.private != null
        return when {
            // still shared (its date changes when the torrent repairs it)
            f.isFile && owner != null && waits -> stamp(f, owner)

            h.isAt(f) -> if (trash(f)) null else h

            else -> movedTo(h, used) ?: h.copy(lostAt = if (h.lostAt == 0L) now() else h.lostAt).takeIf { now() - it.lostAt < FORGET_MS }
        }
    }

    /** Its torrent was moved or renamed: the same file, elsewhere among those of the torrents. */
    private fun movedTo(h: Held, used: Map<String, Boolean>): Held? = used.entries.asSequence()
        .map { (path, private) -> File(path) to private }
        .firstOrNull { (f, _) -> f.length() == h.size && (f.name == File(h.path).name || f.lastModified() == h.date) }
        ?.let { (f, private) -> stamp(f, private) }

    private fun stamp(f: File, private: Boolean?) = Held(f.absolutePath, f.length(), f.lastModified(), private = private)

    private fun keep(list: List<Held>) {
        if (list == held) return
        held = list
        runCatching { file.writeTextAtomically(json.encodeToString(ListSerializer(Held.serializer()), list)) }
            .onFailure { Journal.w(TAG, "Archives en attente non enregistrées", it) }
    }

    /** Whether the torrent that uses [f] is private; null when none does. */
    private fun Map<String, Boolean>.owner(f: File): Boolean? = this[f.absolutePath] ?: runCatching { f.canonicalPath }.getOrNull()?.let { this[it] }

    private companion object {
        const val TAG = "Fichiers"

        /** An archive not found for that long was deleted or taken elsewhere by the user. */
        const val FORGET_MS = 7 * 24 * 3_600_000L
    }
}
