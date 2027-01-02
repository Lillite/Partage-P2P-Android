package fr.lillite.partage.bittorrent.importer

import fr.lillite.partage.bittorrent.FilePriority

/**
 * LF-1 to LF-3: the clients whose torrent list can be taken over. RS-113: LIBTORRENT is the resume
 * data of another client built on libtorrent (Deluge's « state » folder, or « .resume » files).
 */
enum class ImportClient { QBITTORRENT, TRANSMISSION, UTORRENT, LIBTORRENT }

/**
 * A folder of another client, read without knowing where it comes from: a folder picked with the
 * system picker in the app, a plain folder in tests. Names are relative to the chosen folder
 * (« torrents/abc.torrent »).
 */
interface ImportFolder {
    /** Every file name directly in [dir] ("" = the chosen folder itself). */
    fun list(dir: String = ""): List<String>

    /** The file's bytes, or null when it is not there or larger than [max]. */
    fun read(path: String, max: Int): ByteArray?
}

/** Folder on the disk (tests, and a future desktop version). */
class DiskImportFolder(private val root: java.io.File) : ImportFolder {
    override fun list(dir: String): List<String> =
        java.io.File(root, dir).listFiles()?.filter { it.isFile }?.map { it.name }?.sorted().orEmpty()

    override fun read(path: String, max: Int): ByteArray? {
        val f = java.io.File(root, path)
        if (!f.isFile || f.length() > max) return null
        // never outside the chosen folder
        if (!f.canonicalPath.startsWith(root.canonicalPath + java.io.File.separator)) return null
        return f.readBytes()
    }
}

/**
 * One torrent as the other client kept it. [libtorrentResume] is the libtorrent resume data when the
 * client is built on libtorrent (qBittorrent): the pieces it had are then taken over without a check.
 */
data class ImportedTorrent(
    val client: ImportClient,
    val torrentBytes: ByteArray,
    val libtorrentResume: ByteArray? = null,
    /** The content's folder as the other client wrote it (may be a Windows path). */
    val savePath: String,
    val name: String = "",
    val comment: String = "",
    val category: String = "",
    val tags: Set<String> = emptySet(),
    val paused: Boolean = false,
    /** Place in the other client's queue, 0 = first; -1 = none. */
    val queuePosition: Int = -1,
    /** null = the general setting. */
    val ratioLimit: Float? = null,
    val seedMinutes: Int? = null,
    val inactiveSeedMinutes: Int? = null,
    val firstLast: Boolean? = null,
    val sequential: Boolean = false,
    /** One per file, null = all normal. */
    val filePriorities: List<FilePriority>? = null,
    /** Bytes per second, 0 = no limit of its own. */
    val downloadLimit: Int = 0,
    val uploadLimit: Int = 0,
    /** Seconds since 1970, 0 = not known. */
    val addedAt: Long = 0,
    val doneAt: Long = 0,
    val uploaded: Long = 0,
    val downloaded: Long = 0,
    val seedingSeconds: Long = 0,
    val activeSeconds: Long = 0,
    /** The content's top folder as the other client renamed it ("" = the torrent's own name). */
    val rootName: String = "",
    /** Extra trackers the other client had added. */
    val extraTrackers: List<String> = emptyList(),
    /** The client's own file name, for the report. */
    val origin: String = "",
) {
    override fun equals(other: Any?) = other is ImportedTorrent && origin == other.origin && torrentBytes.contentEquals(other.torrentBytes)
    override fun hashCode() = origin.hashCode() * 31 + torrentBytes.contentHashCode()
}

/** A file of the other client that could not be read, and why. */
data class ImportProblem(val origin: String, val reason: String)

data class ImportScan(val torrents: List<ImportedTorrent>, val problems: List<ImportProblem>)

/** LF-4: replaces the start of each path (« C:\Téléchargements » → « /storage/emulated/0/Download »). */
data class PathMapping(val from: String, val to: String) {
    /** [path] with [from] replaced, or null when it does not start with it. Case is ignored for Windows paths. */
    fun map(path: String): String? {
        val p = normal(path)
        val f = normal(from).trimEnd('/')
        if (f.isEmpty()) return null
        val windows = WINDOWS.matches(from) || from.contains('\\')
        val starts = if (windows) p.startsWith(f, ignoreCase = true) else p.startsWith(f)
        if (!starts) return null
        val rest = p.substring(f.length)
        if (rest.isNotEmpty() && !rest.startsWith("/")) return null
        return to.trimEnd('/') + rest
    }

    companion object {
        private val WINDOWS = Regex("^[A-Za-z]:.*")
        fun normal(path: String) = path.replace('\\', '/')

        /** The first mapping that applies, else [path] with its separators made « / ». */
        fun apply(path: String, maps: List<PathMapping>): String = maps.firstNotNullOfOrNull { it.map(path) } ?: normal(path)

        /** The folders the torrents share most often, proposed as « from » on the import screen. */
        fun commonRoots(paths: List<String>, max: Int = 5): List<String> =
            paths.map { normal(it).trimEnd('/') }.filter { it.isNotEmpty() }
                .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(max).map { it.key }
    }
}
