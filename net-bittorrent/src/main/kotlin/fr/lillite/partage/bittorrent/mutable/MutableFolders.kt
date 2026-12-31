package fr.lillite.partage.bittorrent.mutable

import fr.lillite.partage.core.Due
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.decodeStored
import fr.lillite.partage.core.files.writeTextAtomically
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/**
 * LF-12: a folder shared as a mutable torrent. [saltHex] is its publication (LF-11): each change of
 * the folder makes a new torrent published under the same link.
 */
@Serializable
data class MutableFolder(
    val saltHex: String,
    val path: String,
    val name: String,
    /** The state of the folder the published torrent was made from (paths, sizes, dates), hashed. */
    val published: String = "",
    /** A state seen once, waiting to be seen again unchanged before it is published. */
    val seen: String = "",
    val seenAt: Long = 0,
    val checkedAt: Long = 0,
    val problem: String = "",
)

/** What a pass over one folder found (see [MutableFolders.look]). */
sealed interface FolderLook {
    /** Nothing new since the published torrent. */
    data object Same : FolderLook

    /** Changed, or files still being written: looked at again later. */
    data object Settling : FolderLook

    /** Gone, empty or unreadable: said on the page. */
    data class Unusable(val problem: String) : FolderLook

    /** Changed and stable: a new version is to be made from it. */
    data class Changed(val state: String) : FolderLook
}

/**
 * LF-12: the folders shared as mutable torrents, kept in « mutable-dossiers.json ». A folder is
 * looked at every [FOLDER_PACE_MS] (sooner when the app sees a change); a new version is made only
 * from a state seen twice unchanged, with no file written in the last [STABLE_MS] (a file being
 * copied is never shared half-way).
 */
class MutableFolders(private val file: File, private val clock: () -> Long = System::currentTimeMillis) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val lock = Any()
    private val state = MutableStateFlow(load())
    val list: StateFlow<List<MutableFolder>> = state.asStateFlow()

    private fun load(): List<MutableFolder> = runCatching {
        if (file.isFile) json.decodeStored(ListSerializer(MutableFolder.serializer()), file.readText(), file) else null
    }.getOrNull().orEmpty()

    private fun save(list: List<MutableFolder>) {
        state.value = list
        runCatching { file.writeTextAtomically(json.encodeToString(list)) }
            .onFailure { Journal.w("BitTorrent", "Dossiers partagés non enregistrés", it) }
    }

    fun update(saltHex: String, change: (MutableFolder) -> MutableFolder) = synchronized(lock) {
        save(state.value.map { if (it.saltHex == saltHex) change(it) else it })
    }

    fun add(folder: MutableFolder) = synchronized(lock) { save(state.value.filterNot { it.saltHex == folder.saltHex } + folder) }

    fun remove(saltHex: String) = synchronized(lock) { save(state.value.filterNot { it.saltHex == saltHex }) }

    /** The app saw a change in [path]: looked at again at the next pass. */
    fun poke(path: String) = synchronized(lock) {
        // a copy of thousands of files pokes thousands of times: written once
        if (state.value.any { it.path == path && it.checkedAt != 0L }) save(state.value.map { if (it.path == path) it.copy(checkedAt = 0) else it })
    }

    /** The folders whose last look is older than [FOLDER_PACE_MS]. */
    fun due(): List<MutableFolder> {
        val now = clock()
        return state.value.filter { Due.passed(it.checkedAt, FOLDER_PACE_MS, now) }
    }

    /** One pass over [f]: what to do, the pass noted. */
    fun look(f: MutableFolder): FolderLook {
        val now = clock()
        val dir = File(f.path)
        val files = if (dir.isDirectory) walk(dir) else null
        val look = when {
            files == null -> FolderLook.Unusable(GONE)

            files.isEmpty() -> FolderLook.Unusable(EMPTY)

            files.size > MAX_FILES -> FolderLook.Unusable(TOO_MANY)

            else -> {
                val st = stateOf(dir, files)
                val writing = files.any { now - it.lastModified() < STABLE_MS }
                when {
                    st == f.published -> FolderLook.Same
                    writing || st != f.seen -> FolderLook.Settling.also { update(f.saltHex) { it.copy(seen = st, seenAt = now) } }
                    else -> FolderLook.Changed(st)
                }
            }
        }
        val problem = (look as? FolderLook.Unusable)?.problem.orEmpty()
        // a folder still settling is looked at again a minute later, not at the usual pace
        val checked = if (look == FolderLook.Settling) now - FOLDER_PACE_MS + RESETTLE_MS else now
        update(f.saltHex) { it.copy(checkedAt = checked, problem = problem) }
        return look
    }

    /** Noted once the new version is published. */
    fun published(saltHex: String, st: String) = update(saltHex) { it.copy(published = st, problem = "") }

    companion object {
        const val FOLDER_PACE_MS = 5 * 60_000L
        const val STABLE_MS = 60_000L
        private const val RESETTLE_MS = 60_000L
        const val MAX_FILES = 100_000

        /** Problems the page translates. */
        const val GONE = "gone"
        const val EMPTY = "empty"
        const val TOO_MANY = "tooMany"

        /** The files of [dir], hidden ones left out (as the torrent made from it), at most one more than [MAX_FILES] (too many: said). */
        fun walk(dir: File): List<File> =
            dir.walkTopDown().onEnter { it == dir || !it.name.startsWith(".") }.filter { it.isFile && !it.name.startsWith(".") }.take(MAX_FILES + 1).toList()

        /** The state of the folder: every file's path, size and date, hashed (SHA-256, hex). */
        fun stateOf(dir: File, files: List<File>): String {
            val md = MessageDigest.getInstance("SHA-256")
            files.map { "${it.relativeTo(dir).invariantSeparatorsPath}\u0000${it.length()}\u0000${it.lastModified()}" }.sorted().forEach {
                md.update(it.toByteArray(Charsets.UTF_8))
                md.update(0x0A)
            }
            return Bep44.hex(md.digest())
        }
    }
}
