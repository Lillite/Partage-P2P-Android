package fr.lillite.partage.files

import android.graphics.Bitmap
import android.media.ThumbnailUtils
import android.os.Build
import android.util.LruCache
import android.util.Size
import fr.lillite.partage.Engines
import fr.lillite.partage.R
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.diag.trimmable
import fr.lillite.partage.i18n.appText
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
        val bt = e.torrent.torrents.value
            // nothing wanted in it any more (archives let go once unpacked): nothing under way
            .filter { it.progress < 1f && !(it.totalWanted == 0L && it.totalSize > 0) }.map { File(it.savePath, it.name).absolutePath }
        return ed2k + bt
    }

    /**
     * Every finished file (hidden folders, the trash among them, left out): all of the app's own folder, and
     * elsewhere only what the app is known to have written. The phone's Download folder, where downloads go by
     * default, also holds the user's own files: they are never listed, since a listed file can be deleted.
     */
    fun scan(e: Engines, limit: Int = 50_000): List<Item> {
        val bt = runCatching { e.torrent.finishedFiles() }.getOrDefault(emptyList()) + e.torrent.history.entries.value.filter { it.finishedAt > 0 }.flatMap(RemovedLeftovers::stillThere)
        return list(
            e.downloadRoot, busy(e),
            mapOf(NetworkId.ED2K to runCatching { e.ed2k.finishedFiles() }.getOrDefault(emptyList()), NetworkId.BITTORRENT to bt),
            e.files.extracted.present(), limit,
        )
    }

    /** [own]: the app's folder; [known]: the files each network wrote, wherever they are; [extracted]: the files unpacked from archives. */
    internal fun list(own: File, busy: Set<String>, known: Map<NetworkId, List<File>>, extracted: List<File>, limit: Int = 50_000): List<Item> {
        val from = HashMap<String, NetworkId>()
        known.forEach { (net, files) -> files.forEach { from.putIfAbsent(it.absolutePath, net) } }
        val folders = mapOf("eMule" to NetworkId.ED2K, "BitTorrent" to NetworkId.BITTORRENT).mapKeys { File(own, it.key).absolutePath + File.separator }
        fun networkOf(path: String) = from[path] ?: folders.entries.firstOrNull { path.startsWith(it.key) }?.value
        return (finishedIn(own, busy) + known.values.asSequence().flatten() + extracted)
            .filter { isFinished(it, busy) }.distinctBy { it.absolutePath }.take(limit)
            .map { Item(it, it.length(), it.lastModified(), typeOf(it.name), networkOf(it.absolutePath)) }.toList()
    }

    /** The files below [d], without going into hidden folders nor those still downloading. */
    private fun finishedIn(d: File, busy: Set<String>, depth: Int = 0): Sequence<File> = d.listFiles().orEmpty().asSequence()
        .filterNot { it.name.startsWith(".") || it.absolutePath in busy }
        .flatMap { if (!it.isDirectory) sequenceOf(it) else if (depth < 24) finishedIn(it, busy, depth + 1) else emptySequence() }

    private fun isFinished(f: File, busy: Set<String>): Boolean =
        !f.name.startsWith(".") && f.isFile && generateSequence(f.absoluteFile) { it.parentFile }.none { it.path in busy }

    /**
     * What to move to the trash for [files]: a folder below one of [roots] is taken whole, to come back in one go,
     * when it holds nothing else; else the files alone, and what the user put beside them stays.
     */
    internal fun groups(files: List<File>, roots: List<File>): List<File> {
        val ours = files.mapTo(HashSet()) { it.absolutePath }
        val tops = roots.map { it.absoluteFile }
        val whole = HashMap<File, Boolean>()
        fun free(d: File) = whole.getOrPut(d) { d.walkTopDown().filter { !it.isDirectory }.all { it.absolutePath in ours } }
        return files.map { f ->
            val root = tops.filter { f.absoluteFile.startsWith(it) }.maxByOrNull { it.path.length } ?: return@map f
            generateSequence(f.absoluteFile.parentFile) { it.parentFile }.takeWhile { it != root }
                .filter { d -> tops.none { it.startsWith(d) } }.toList().lastOrNull(::free) ?: f
        }.distinctBy { it.absolutePath }
    }

    /** How « Place occupée » names the folder of [f]: two levels under the downloads folder it is in. */
    internal fun folderLabel(f: File, own: File, folders: List<File>): String {
        val dir = f.absoluteFile.parentFile ?: return ""
        if (dir.startsWith(own)) return dir.relativeTo(own).path.split(File.separator).take(3).joinToString("/")
        val base = folders.filter { dir.startsWith(it) }.maxByOrNull { it.path.length } ?: return dir.path
        return (listOf(base.name) + dir.relativeTo(base).path.split(File.separator).filter { it.isNotEmpty() }.take(2)).joinToString("/")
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

    /** [file] is what is shown, [files] what is cleaned. */
    data class Leftover(val file: File, val bytes: Long, val why: String, val files: List<File> = listOf(file))

    data class Space(
        val parts: List<Usage>, val folders: List<Usage>, val leftovers: List<Leftover>, val trash: Long, val free: Long, val total: Long,
        /** False while BitTorrent is stopped or its files cannot be read: which ones are unused cannot be told, none is listed. */
        val torrentsKnown: Boolean = true,
    )

    fun space(e: Engines, trash: Trash): Space {
        val items = scan(e)
        val busy = busy(e)
        val parts = listOf(
            Usage(appText(R.string.sv_place_emule), items.filter { it.network == NetworkId.ED2K }.sumOf { it.size }, items.count { it.network == NetworkId.ED2K }),
            Usage(appText(R.string.sv_place_bt), items.filter { it.network == NetworkId.BITTORRENT }.sumOf { it.size }, items.count { it.network == NetworkId.BITTORRENT }),
            Usage(appText(R.string.sv_place_en_cours), busy.sumOf { p -> File(p).let { if (it.isDirectory) Trash.size(it) else it.length() } }, busy.size),
            Usage(appText(R.string.fichiers_ecran_corbeille), trash.bytes, trash.items.value.size),
        )
        // Biggest folders, two levels under the downloads folder.
        val folders = items.groupBy { folderLabel(it.file, e.downloadRoot, listOf(e.btDownloadDir, e.ed2k.downloadDir)) }
            .map { (k, v) -> Usage(k.ifEmpty { appText(R.string.sv_place_racine) }, v.sumOf { it.size }, v.size) }
            .sortedByDescending { it.bytes }.take(30)
        val used = e.torrent.pathsInUse()
        return Space(
            parts, folders, leftovers(e, used, busy, e.files.extractedFolders), trash.bytes, e.files.freeBytes(e.downloadRoot), e.downloadRoot.totalSpace,
            torrentsKnown = used != null,
        )
    }

    /**
     * What nothing uses any more: extraction folders left by a stopped extraction, empty
     * folders, and in the BitTorrent folder the files that torrents removed from the list
     * left there (nothing seeds them; an eMule file is always shared, so it is never listed here).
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
            val others = listOf(e.downloadRoot.absolutePath, e.ed2k.downloadDir.absolutePath) + e.ed2k.shared.files.value.map { it.known.path }
            RemovedLeftovers.find(e.btDownloadDir, used + busy + kept + folders + others, e.torrent.history.entries.value).forEach { l ->
                out += Leftover(l.shown, l.files.sumOf(Trash::size), "torrent retiré de la liste", l.files)
            }
        }
        return out.sortedByDescending { it.bytes }
    }
}
