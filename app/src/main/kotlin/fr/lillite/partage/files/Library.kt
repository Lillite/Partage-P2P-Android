package fr.lillite.partage.files

import android.graphics.Bitmap
import android.media.ThumbnailUtils
import android.os.Build
import android.util.LruCache
import android.util.Size
import fr.lillite.partage.Engines
import fr.lillite.partage.bittorrent.BtHistoryEntry
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.diag.trimmable
import java.io.File

/**
 * « Mes fichiers » (CF-46): every finished file of both networks, by type, and the space each
 * part of the downloads folder takes (CF-53). Files still downloading are left out.
 */
object Library {
    enum class Type(val label: String) {
        VIDEO("Vidéos"), MUSIC("Musique"), IMAGE("Images"), DOCUMENT("Documents"), ARCHIVE("Archives"), PROGRAM("Programmes"), OTHER("Autres"),
    }

    data class Item(val file: File, val size: Long, val modified: Long, val type: Type, val network: NetworkId?) {
        val name: String get() = file.name
    }

    private val TYPES: Map<String, Type> = buildMap {
        listOf("mp4", "mkv", "avi", "mov", "wmv", "flv", "m4v", "mpg", "mpeg", "ts", "m2ts", "vob", "webm", "divx", "ogm", "3gp").forEach { put(it, Type.VIDEO) }
        listOf("mp3", "flac", "aac", "ogg", "opus", "m4a", "m4b", "wav", "wma", "alac", "ape", "dsf", "mid").forEach { put(it, Type.MUSIC) }
        listOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "tif", "tiff", "svg", "avif").forEach { put(it, Type.IMAGE) }
        listOf("pdf", "epub", "mobi", "azw", "azw3", "djvu", "cbz", "cbr", "cb7", "doc", "docx", "odt", "rtf", "txt", "xls", "xlsx", "ods", "ppt", "pptx", "odp", "srt", "nfo", "fb2", "md").forEach { put(it, Type.DOCUMENT) }
        listOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "tgz", "iso", "cab", "lzh", "lha", "zst").forEach { put(it, Type.ARCHIVE) }
        listOf("apk", "xapk", "apks", "exe", "msi", "dmg", "deb", "rpm", "appimage", "jar", "bat", "sh").forEach { put(it, Type.PROGRAM) }
    }

    fun typeOf(name: String): Type {
        val ext = name.substringAfterLast('.', "").lowercase()
        return TYPES[ext] ?: if (Regex("(?i)\\.(7z\\.\\d{3}|r\\d{2}|part\\d+\\.rar)$").containsMatchIn(name)) Type.ARCHIVE else Type.OTHER
    }

    /** Paths of what is still downloading, files or torrent folders. */
    fun busy(e: Engines): Set<String> {
        val ed2k = runCatching { e.ed2k.unfinishedFiles() }.getOrDefault(emptySet())
        val bt = e.torrent.torrents.value.filter { it.progress < 1f }.map { File(it.savePath, it.name).absolutePath }
        return ed2k + bt
    }

    /** Every finished file under the downloads folder (hidden folders, the trash among them, left out). */
    fun scan(e: Engines, limit: Int = 50_000): List<Item> {
        val busy = busy(e)
        val ed2kDir = File(e.downloadRoot, "eMule").absolutePath
        val btDir = e.btDownloadDir.absolutePath
        val out = ArrayList<Item>()
        fun walk(d: File, depth: Int) {
            val list = d.listFiles() ?: return
            for (f in list) {
                if (out.size >= limit) return
                if (f.name.startsWith(".")) continue
                val p = f.absolutePath
                if (p in busy) continue
                if (f.isDirectory) { if (depth < 24) walk(f, depth + 1); continue }
                if (!f.isFile) continue
                val net = when {
                    p.startsWith(ed2kDir + File.separator) -> NetworkId.ED2K
                    p.startsWith(btDir + File.separator) -> NetworkId.BITTORRENT
                    else -> null
                }
                out += Item(f, f.length(), f.lastModified(), typeOf(f.name), net)
            }
        }
        walk(e.downloadRoot, 0)
        return out
    }

    // ---- Thumbnails ----

    private val thumbs = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }.also {
        // PF-E2: given back when Android asks for memory, read again from the file when shown.
        fr.lillite.partage.diag.DisplayCaches.register("miniatures", it.trimmable())
    }

    /** A small picture of a video, an image or an album cover (Android 10 and later), or null. */
    fun thumbnail(item: Item): Bitmap? {
        if (Build.VERSION.SDK_INT < 29) return null
        val key = item.file.path + ":" + item.modified
        thumbs.get(key)?.let { return it }
        val size = Size(192, 192)
        val b = runCatching {
            when (item.type) {
                Type.VIDEO -> ThumbnailUtils.createVideoThumbnail(item.file, size, null)
                Type.IMAGE -> ThumbnailUtils.createImageThumbnail(item.file, size, null)
                Type.MUSIC -> ThumbnailUtils.createAudioThumbnail(item.file, size, null)
                else -> null
            }
        }.getOrNull() ?: return null
        thumbs.put(key, b)
        return b
    }

    // ---- Space (CF-53) ----

    data class Usage(val label: String, val bytes: Long, val files: Int)

    data class Leftover(val file: File, val bytes: Long, val why: String)

    data class Space(
        val parts: List<Usage>, val folders: List<Usage>, val leftovers: List<Leftover>, val trash: Long, val free: Long, val total: Long,
        /** False while BitTorrent is stopped: which of its files are unused cannot be told, none is listed. */
        val torrentsKnown: Boolean = true,
    )

    fun space(e: Engines, trash: Trash): Space {
        val items = scan(e)
        val busy = busy(e)
        val parts = listOf(
            Usage("eMule (terminés)", items.filter { it.network == NetworkId.ED2K }.sumOf { it.size }, items.count { it.network == NetworkId.ED2K }),
            Usage("BitTorrent (terminés)", items.filter { it.network == NetworkId.BITTORRENT }.sumOf { it.size }, items.count { it.network == NetworkId.BITTORRENT }),
            Usage("En cours de téléchargement", busy.sumOf { p -> File(p).let { if (it.isDirectory) Trash.size(it) else it.length() } }, busy.size),
            Usage("Corbeille", trash.bytes, trash.items.value.size),
        )
        // Biggest folders, two levels under the downloads folder.
        val folders = items.groupBy { it.file.parentFile?.relativeTo(e.downloadRoot)?.path?.split(File.separator)?.take(3)?.joinToString("/").orEmpty() }
            .map { (k, v) -> Usage(k.ifEmpty { "(racine)" }, v.sumOf { it.size }, v.size) }
            .sortedByDescending { it.bytes }.take(30)
        val used = e.torrent.pathsInUse()
        return Space(
            parts, folders, leftovers(e, used, busy, e.files.extractedFolders()), trash.bytes, e.files.freeBytes(e.downloadRoot), e.downloadRoot.totalSpace,
            torrentsKnown = used != null,
        )
    }

    /**
     * What nothing uses any more: extraction folders left by a stopped extraction, empty
     * folders, and in the BitTorrent folder the files of torrents that were removed from the
     * list (nothing seeds them; an eMule file is always shared, so it is never listed here).
     * [used]: every path a torrent of the list uses, or null when it cannot be told.
     */
    private fun leftovers(e: Engines, used: Set<String>?, busy: Set<String>, kept: Set<String>): List<Leftover> {
        val out = ArrayList<Leftover>()
        e.downloadRoot.walkTopDown().maxDepth(8).forEach { f ->
            if (f.isDirectory && f.name.startsWith(".") && f.name.endsWith(".extraction")) out += Leftover(f, Trash.size(f), "extraction interrompue")
            else if (f.isDirectory && f != e.downloadRoot && !f.name.startsWith(".") && f.list()?.isEmpty() == true) out += Leftover(f, 0, "dossier vide")
        }
        if (used != null) {
            // the folders of the torrents too: one that has no file yet will write there
            val folders = e.torrent.torrents.value.mapNotNull { t -> t.savePath.ifBlank { null }?.let { File(it).absolutePath } }
            val empty = out.mapTo(HashSet()) { it.file.absolutePath }
            val others = listOf(e.downloadRoot.absolutePath, e.ed2k.downloadDir.absolutePath) + e.ed2k.shared.files.value.map { it.known.path }
            unusedEntries(e.btDownloadDir, used + busy + kept + folders + others, e.torrent.history.entries.value).filter { it.absolutePath !in empty }.forEach { f ->
                out += Leftover(f, if (f.isDirectory) Trash.size(f) else f.length(), "torrent retiré de la liste")
            }
        }
        return out.sortedByDescending { it.bytes }
    }

    /**
     * The direct entries of [dir] that a removed torrent of [history] left there and that no path of
     * [used] is, or is inside of. [dir] is the phone's own Download folder by default: a file the
     * history does not know is the user's, and is never listed.
     */
    internal fun unusedEntries(dir: File, used: Set<String>, history: List<BtHistoryEntry>): List<File> {
        val root = dir.absolutePath + File.separator
        val taken = used.filter { it.startsWith(root) }.mapTo(HashSet()) { it.substring(root.length).substringBefore(File.separatorChar) }
        val removed = history.filter { it.removedAt > 0 && it.name.isNotBlank() && it.savePath.isNotBlank() && File(it.savePath).absolutePath == dir.absolutePath }
            .groupBy { it.name }
        return dir.listFiles().orEmpty().filter { f ->
            val was = removed[f.name].orEmpty()
            // a single file larger than the torrent of that name is another file
            !f.name.startsWith(".") && f.name !in taken && was.any { if (f.isDirectory) it.files != 1 else it.size <= 0 || f.length() <= it.size }
        }
    }
}
