package fr.lillite.partage

import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The « Créer un torrent » window (CT-2): one full-screen window opened from the Torrents tab, the
 * home screen, the app icon, the Android share menu or the banner, whatever screen is shown.
 * Closing it never stops a creation in progress: that one lives in the view model.
 */
class CreateTorrentWindow {
    /** [source]: a file or folder already chosen; [keep]: only these files of that folder are checked. */
    data class Launch(val source: String?, val keep: Set<String>?, val serial: Long)

    private val _open = MutableStateFlow<Launch?>(null)
    val open: StateFlow<Launch?> = _open.asStateFlow()
    private var serial = 0L
    private var last: Launch? = null

    /**
     * Opens the window. [resume] (the banner, CT-7): with nothing new, the last file or folder comes
     * back, and the creation in progress shows on it; the other fields come from the last choices.
     */
    fun open(source: String? = null, keep: Set<String>? = null, resume: Boolean = false) {
        val current = _open.value
        if (source == null && current != null) return
        val prev = last
        _open.value = (if (source == null && resume && prev != null) Launch(prev.source, prev.keep, ++serial) else Launch(source, keep, ++serial))
            .also { last = it }
    }

    fun close() { _open.value = null }

    /** Every place that opens the window, in the order the cahier lists them (CT-1, CT-4, CT-5, CT-6, CT-7). */
    enum class Entry(val label: String, @androidx.annotation.StringRes private val labelRes: Int) {
        TORRENTS_MENU("Créer un torrent", R.string.raccourci_creer_torrent),
        HOME("Créer un torrent", R.string.raccourci_creer_torrent),
        ICON_SHORTCUT("Créer un torrent", R.string.raccourci_creer_torrent),
        SHARE_SHEET("Créer un torrent avec ces fichiers", R.string.nt_creer_torrent_fichiers),
        BANNER("Création en cours", R.string.nt_creation_cours),
        ;

        /** Lot L3: [label] in the app's language ([label] stays the French reference). */
        val shownLabel: String get() = appText(labelRes)
    }
}

/**
 * The last choices of the creation screen (CT-21), brought back the next time. The chosen file and
 * the comment are never kept: they belong to one torrent only.
 */
@Serializable
data class CreateTorrentMemory(
    val trackers: String = "",
    val webSeeds: String = "",
    val version: String = "HYBRID",
    val pieceSize: Int = 0,
    val isPrivate: Boolean = false,
    val publicTrackers: Boolean = true,
    val seed: Boolean = true,
    val sourceTag: String = "",
    val creator: String = "Partage P2P",
    val creationDate: Boolean = true,
    val skipHidden: Boolean = true,
    val modificationTimes: Boolean = false,
    val symlinks: Boolean = false,
    val canonicalFiles: Boolean = false,
    val noAttributes: Boolean = false,
    val dhtNodes: String = "",
    val similar: String = "",
    val collections: String = "",
    val superSeeding: Boolean = false,
    val category: String = "",
    val tags: String = "",
    /** LF-7: name patterns left out, one per line, kept for the next creation. */
    val excludePatterns: String = "",
) {
    fun toJson(): String = json.encodeToString(serializer(), this)

    companion object {
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        /** A damaged or older saved text gives the defaults (or what can be read of it). */
        fun fromJson(text: String?): CreateTorrentMemory =
            text?.let { runCatching { json.decodeFromString(serializer(), it) }.getOrNull() } ?: CreateTorrentMemory()
    }
}

/** Real paths of files shared by another app (CT-6, CT-8), without Android: tested on the computer. */
object SharedPaths {
    /**
     * A document id of Android's storage provider ("primary:Download/a.mkv", "1234-ABCD:Films",
     * "raw:/storage/emulated/0/x") → its path, null for a provider without real files (Drive…).
     */
    /**
     * Whether [path] (canonical) is one of the app's own folders: a file shared by another app from
     * there (file:///data/data/…, « .. ») must never become a public torrent.
     */
    fun isPrivateToApp(path: String, privateRoots: List<String>): Boolean {
        val p = path.trimEnd('/')
        return privateRoots.map { it.trimEnd('/') }.filter { it.isNotEmpty() }.any { r -> p == r || p.startsWith("$r/") }
    }

    /**
     * Whether [path] (canonical) is in a place only Android and the apps themselves use: never a file the
     * user could mean. Android gives the same private folder several names (/data/data, /data/user/0…).
     */
    fun isSystemPlace(path: String): Boolean =
        SYSTEM.any { path == it || path.startsWith("$it/") } || MOVED.containsMatchIn(path)

    private val SYSTEM = listOf("/data", "/data_mirror", "/proc", "/sys", "/dev")

    /** The private folders of an app moved to an adopted memory card. */
    private val MOVED = Regex("^/mnt/expand/[^/]+/(user|user_de)/")

    fun fromDocumentId(docId: String, primaryRoot: String): String? {
        if (docId.startsWith("raw:")) return docId.removePrefix("raw:").takeIf { it.startsWith("/") }
        val volume = docId.substringBefore(':', "")
        if (volume.isEmpty()) return null
        val rel = docId.substringAfter(':').trim('/')
        val root = if (volume.equals("primary", ignoreCase = true)) primaryRoot.trimEnd('/') else "/storage/$volume"
        if (!volume.equals("primary", ignoreCase = true) && !volume.matches(Regex("[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}"))) return null
        return if (rel.isEmpty()) root else "$root/$rel"
    }

    const val STORAGE_AUTHORITY = "com.android.externalstorage.documents"
}

/** The files a torrent of [source] would hold: itself, or the folder's files (hidden ones left out when asked). */
fun listForCreation(source: File, skipHidden: Boolean, limit: Int = 50_000): List<Pair<String, Long>> =
    listForCreationEx(source, skipHidden, limit).files

/**
 * What the creation screen shows of [source] (CT-9, CT-11, CT-22): its files sorted by path, whether
 * the [limit] cut the list (then only the listed, checked files go in the torrent), whether it is a
 * folder, and whether the app may read it at all (no « all files » access: nothing readable).
 */
data class CreationListing(val files: List<Pair<String, Long>>, val truncated: Boolean, val isFolder: Boolean, val readable: Boolean)

fun listForCreationEx(source: File, skipHidden: Boolean, limit: Int = 50_000): CreationListing {
    if (source.isFile) return CreationListing(listOf(source.absolutePath to source.length()), false, false, source.canRead())
    if (!source.isDirectory) return CreationListing(emptyList(), false, false, false)
    val all = source.walkTopDown()
        .onEnter { d -> d == source || !(skipHidden && d.name.startsWith(".")) }
        .filter { it.isFile && !(skipHidden && it.name.startsWith(".")) }
        .take(limit + 1)
        .map { it.absolutePath to it.length() }
        .toList()
    val files = all.take(limit).sortedBy { it.first.lowercase() }
    return CreationListing(files, all.size > limit, true, source.canRead() && source.list() != null)
}
