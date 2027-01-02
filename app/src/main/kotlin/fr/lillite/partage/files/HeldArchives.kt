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
    /** Has the torrents stop using these paths, for a file deleted at once; false when they cannot now. */
    private val letGo: (Set<String>) -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
    /** Whether its torrent brought this file; one the user had before the add is never taken from them. */
    private val received: (File) -> Boolean = { true },
    /** False when the file could not be moved to the trash. */
    private val trash: (File) -> Boolean,
) {
    /**
     * [lostAt]: when it was first not there, 0 while it is. [private]: its torrent, null while not known.
     * [waiting]: it waits for its torrent to leave; false when it only could not be dealt with at once.
     */
    @Serializable
    private data class Held(
        val path: String, val size: Long, val date: Long, val lostAt: Long = 0, val private: Boolean? = null, val waiting: Boolean = true,
    ) {
        fun isAt(f: File) = f.isFile && f.length() == size && f.lastModified() == date
    }

    private val json = Json { ignoreUnknownKeys = true }
    private var held: List<Held> = runCatching { json.decodeKeepingTheRest(ListSerializer(Held.serializer()), file.readText()) }.getOrNull().orEmpty()

    /** An archive was just unpacked: all its [volumes]. [private]: the torrent it came from, when known. */
    @Synchronized fun unpacked(volumes: List<File>, private: Boolean? = null) {
        val others = held.filter { h -> volumes.none { it.absolutePath == h.path } }
        val used = inUse()
        val owner = used?.let { u -> volumes.firstNotNullOfOrNull { u.owner(it) } }
        val after = choice(owner ?: private)
        when {
            used != null && (after == ArchiveAfter.KEEP || users(volumes, owner)) -> keep(others)

            // whose it is will be known later: nothing is decided before
            used == null -> keep(others + volumes.map { stamp(it, private, waiting = false) })

            after == ArchiveAfter.WITH_TORRENT && owner != null -> {
                Journal.i(TAG, "Archive gardée tant que son torrent est dans la liste : ${Journal.hidden(volumes.first().name)}")
                keep(others + volumes.map { stamp(it, owner, waiting = true) })
            }

            // tried again later when it could not go
            else -> keep(others + volumes.filterNot { drop(it, used) }.map { stamp(it, owner ?: private, waiting = false) })
        }
    }

    /** Whether a torrent ([owner] known) uses these files without having brought them: they are the user's. */
    private fun users(files: List<File>, owner: Boolean?): Boolean = owner != null && !files.all(received)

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
        val stays = after == ArchiveAfter.KEEP || (!h.waiting && users(listOf(f), owner))
        if (stays) return null
        return when {
            // still shared (its date changes when the torrent repairs it)
            f.isFile && owner != null && (after == ArchiveAfter.WITH_TORRENT || h.waiting) -> stamp(f, owner, waiting = true)

            h.isAt(f) -> if (drop(f, used)) null else h

            else -> movedTo(h, used) ?: h.copy(lostAt = if (h.lostAt == 0L) now() else h.lostAt).takeIf { now() - it.lostAt < FORGET_MS }
        }
    }

    /** Its torrent was moved or renamed: the same file, elsewhere among those of the torrents. */
    private fun movedTo(h: Held, used: Map<String, Boolean>): Held? = used.entries.asSequence()
        .map { (path, private) -> File(path) to private }
        .firstOrNull { (f, _) -> f.length() == h.size && (f.name == File(h.path).name || f.lastModified() == h.date) }
        ?.let { (f, private) -> stamp(f, private, h.waiting) }

    /** To the trash, once the torrents that use [f] have let it go. */
    private fun drop(f: File, used: Map<String, Boolean>): Boolean {
        val paths = setOf(f.absolutePath, runCatching { f.canonicalPath }.getOrDefault(f.absolutePath)).filterTo(HashSet()) { it in used }
        return (paths.isEmpty() || letGo(paths)) && trash(f)
    }

    private fun stamp(f: File, private: Boolean?, waiting: Boolean) = Held(f.absolutePath, f.length(), f.lastModified(), private = private, waiting = waiting)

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
