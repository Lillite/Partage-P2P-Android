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
    /** Whether their torrent brought these files (one the user had before the add is never taken from them); null when it cannot be told now. */
    private val received: (List<File>) -> Boolean? = { true },
    /** False when the file could not be moved to the trash. */
    private val trash: (File) -> Boolean,
) {
    /**
     * [lostAt]: when it was first not there, 0 while it is. [private]: its torrent, null while not known.
     * [waiting]: it waits for its torrent to leave; false when it only could not be dealt with at once.
     * [brought]: its torrent brought it ([received]), null while not known.
     */
    @Serializable
    private data class Held(
        val path: String, val size: Long, val date: Long, val lostAt: Long = 0, val private: Boolean? = null, val waiting: Boolean = true,
        val brought: Boolean? = null,
    ) {
        fun isAt(f: File) = f.isFile && f.length() == size && f.lastModified() == date
    }

    private val json = Json { ignoreUnknownKeys = true }
    private var held: List<Held> = runCatching { json.decodeKeepingTheRest(ListSerializer(Held.serializer()), file.readText()) }.getOrNull().orEmpty()

    /**
     * An archive was just unpacked: all its [volumes]. [private]: the torrent it came from, when known. [brought]: what
     * [received] said before the unpacking, which may last longer than its torrent.
     */
    @Synchronized fun unpacked(volumes: List<File>, private: Boolean? = null, brought: Boolean? = null) {
        val others = held.filter { h -> volumes.none { it.absolutePath == h.path } }
        val used = inUse()
        keep(others + if (used == null) undecided(volumes, private, brought ?: received(volumes)) else waiting(volumes, private, brought, used))
    }

    /** Whose it is will be known later: nothing is decided before, unless it is already known to be the user's ([mine] false). */
    private fun undecided(volumes: List<File>, private: Boolean?, mine: Boolean?): List<Held> =
        if (mine == false) emptyList() else volumes.map { stamp(it, private, waiting = false, brought = mine) }

    /** Those of [volumes] that wait here, the others being the user's to keep or gone to the trash. */
    private fun waiting(volumes: List<File>, private: Boolean?, brought: Boolean?, used: Map<String, Boolean>): List<Held> {
        val owner = volumes.firstNotNullOfOrNull { used.owner(it) }
        val after = choice(owner ?: private)
        val mine = brought ?: broughtBy(volumes, owner ?: private)
        return when {
            after == ArchiveAfter.KEEP -> emptyList()

            // its torrent is gone: whose it was will never be known
            mine == null && owner == null -> emptyList()

            mine != true -> undecided(volumes, owner, mine)

            after == ArchiveAfter.WITH_TORRENT && owner != null -> {
                Journal.i(TAG, "Archive gardée tant que son torrent est dans la liste : ${Journal.hidden(volumes.first().name)}")
                volumes.map { stamp(it, owner, waiting = true, brought = true) }
            }

            // tried again later when it could not go
            else -> volumes.filterNot { drop(it, used) }.map { stamp(it, owner ?: private, waiting = false, brought = true) }
        }
    }

    /** Whether these files may go: brought by their torrent, or of no torrent at all ([private] null); null when it cannot be told. */
    private fun broughtBy(files: List<File>, private: Boolean?): Boolean? = if (private == null) true else received(files)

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
        val mine = h.brought ?: broughtBy(listOf(f), owner ?: h.private)
        if (after == ArchiveAfter.KEEP || mine == false) return null
        val stillShared = f.isFile && owner != null && (after == ArchiveAfter.WITH_TORRENT || h.waiting)
        return when {
            // its date changes when the torrent repairs it
            stillShared -> stamp(f, owner, waiting = true, brought = mine)

            !h.isAt(f) -> elsewhere(h, used)

            // not known yet; or never, its torrent being gone: then it stays
            mine == null -> h.takeIf { owner != null }

            else -> if (drop(f, used)) null else h
        }
    }

    /** Its torrent was moved or renamed: the same file, elsewhere among those of the torrents; else looked for a while ([FORGET_MS]). */
    private fun elsewhere(h: Held, used: Map<String, Boolean>): Held? = used.entries.asSequence()
        .map { (path, private) -> File(path) to private }
        .firstOrNull { (f, _) -> f.length() == h.size && (f.name == File(h.path).name || f.lastModified() == h.date) }
        ?.let { (f, private) -> stamp(f, private, h.waiting, received(listOf(f))) } // asked again: it may be another copy, the user's
        ?: h.copy(lostAt = if (h.lostAt == 0L) now() else h.lostAt).takeIf { now() - it.lostAt < FORGET_MS }

    /** To the trash, once the torrents that use [f] have let it go. */
    private fun drop(f: File, used: Map<String, Boolean>): Boolean {
        val paths = setOf(f.absolutePath, runCatching { f.canonicalPath }.getOrDefault(f.absolutePath)).filterTo(HashSet()) { it in used }
        return (paths.isEmpty() || letGo(paths)) && trash(f)
    }

    private fun stamp(f: File, private: Boolean?, waiting: Boolean, brought: Boolean?) =
        Held(f.absolutePath, f.length(), f.lastModified(), private = private, waiting = waiting, brought = brought)

    private fun keep(list: List<Held>) {
        if (list == held) return
        held = list
        runCatching { file.writeTextAtomically(json.encodeToString(ListSerializer(Held.serializer()), list)) }
            .onFailure { Journal.w(TAG, "Archives en attente non enregistrées", it) }
    }

    private companion object {
        const val TAG = "Fichiers"

        /** An archive not found for that long was deleted or taken elsewhere by the user. */
        const val FORGET_MS = 7 * 24 * 3_600_000L
    }
}

/** Whether the torrent that uses [f] is private; null when none does. */
private fun Map<String, Boolean>.owner(f: File): Boolean? = this[f.absolutePath] ?: runCatching { f.canonicalPath }.getOrNull()?.let { this[it] }
