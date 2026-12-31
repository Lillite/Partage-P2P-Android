package fr.lillite.partage.player

import fr.lillite.partage.core.media.PlayQueue
import fr.lillite.partage.core.media.ResumeBook
import fr.lillite.partage.core.media.SubtitleNeighbours
import java.io.File

/** LG-4: a subtitle file the player loads next to the film. */
data class SubFile(
    val uri: String,
    val mime: String,
    val language: String?,
    val label: String,
    val forced: Boolean = false,
    val ext: String = "srt",
    /** A file added by hand: chosen at once (LG-4), whatever its language. */
    val added: Boolean = false,
)

/**
 * One file the built-in player plays: a finished file (file:// of the downloads folder or a
 * content:// of « Mes fichiers ») or a torrent file still downloading (the local stream).
 */
data class PlayItem(
    /** LG-5: the key the position is kept under ([ResumeBook.torrentKey], [ResumeBook.fileKey]…). */
    val key: String,
    val title: String,
    val uri: String,
    val mime: String? = null,
    val subtitles: List<SubFile> = emptyList(),
    /** LG-2: the torrent and file a stream comes from (null for a finished local file). */
    val torrentId: String? = null,
    val fileIndex: Int = -1,
    /** The file on disk when there is one (the inspector, the contact sheet, « Ouvrir avec »). */
    val path: String? = null,
    val sizeBytes: Long = -1,
) {
    val isVideo: Boolean get() = SubtitleNeighbours.isVideo(title) || mime?.startsWith("video/") == true
    val isStream: Boolean get() = torrentId != null

    /** Read through the local stream: parts of it may still be missing (a finished torrent file is read from disk). */
    val downloading: Boolean get() = torrentId != null && uri.startsWith("http")
}

/** Builds the queues the player opens (LG-4 subtitles found next to the film, LG-5 files that follow). */
object PlayItems {
    /** A finished file of the downloads folder, with its subtitles and the media files after it in its folder. */
    fun ofFile(file: File, nearby: Boolean): List<PlayItem> {
        val dir = file.parentFile ?: return listOf(item(file, emptyList()))
        val names = listing(dir)
        val queue = listOf(file.name) + PlayQueue.after(file.name, names.filter { '/' !in it })
        return queue.map { n ->
            val f = File(dir, n)
            item(f, if (nearby) subtitles(dir, n, names) else emptyList())
        }
    }

    /** One file alone, for its media sheet or its contact sheet (LG-8, LG-9). No disk listing. */
    fun single(f: File): PlayItem = item(f, emptyList())

    private fun item(f: File, subs: List<SubFile>) = PlayItem(
        key = ResumeBook.fileKey(f.absolutePath), title = f.name, uri = android.net.Uri.fromFile(f).toString(),
        subtitles = subs, path = f.absolutePath, sizeBytes = f.length(),
    )

    private fun subtitles(dir: File, film: String, names: List<String>): List<SubFile> =
        SubtitleNeighbours.find(film, names).map { s ->
            val f = File(dir, s.path)
            SubFile(android.net.Uri.fromFile(f).toString(), s.mime, s.language, s.path.substringAfterLast('/'), s.forced, s.path.substringAfterLast('.'))
        }

    /** Names in [dir] and its subtitle folders (two levels: « Subs/Film/2_English.srt »). */
    private fun listing(dir: File): List<String> {
        val all = dir.listFiles().orEmpty()
        val subs = all.filter { it.isDirectory && it.name.lowercase() in SUB_DIRS }.flatMap { s -> below(s, s.name, 2) }
        return all.filter { it.isFile }.map { it.name } + subs
    }

    /** The files under [dir] as « prefix/name », [levels] folders deep at most. */
    private fun below(dir: File, prefix: String, levels: Int): List<String> = dir.listFiles().orEmpty().flatMap { f ->
        when {
            f.isFile -> listOf("$prefix/${f.name}")
            f.isDirectory && levels > 1 -> below(f, "$prefix/${f.name}", levels - 1)
            else -> emptyList()
        }
    }

    private val SUB_DIRS = setOf("subs", "sub", "subtitles", "subtitle", "sous-titres", "st")

    /** A torrent file seen through the local stream: its files give the subtitles and the next episodes. */
    data class TorrentFile(val index: Int, val path: String, val size: Long, val done: Boolean)

    /**
     * LG-2: the queue of a torrent: [current] then the media files after it, each through the
     * local stream ([url]) unless finished on disk under [savePath].
     */
    fun ofTorrent(id: String, current: TorrentFile, files: List<TorrentFile>, savePath: String, nearby: Boolean, url: (Int) -> String?): List<PlayItem> {
        val folder = current.path.substringBeforeLast('/', "")
        fun rel(p: String) = if (folder.isEmpty()) p else p.removePrefix("$folder/")
        val inFolder = files.filter { folder.isEmpty() || it.path.startsWith("$folder/") }
        val names = inFolder.map { rel(it.path) }
        val byName = inFolder.associateBy { rel(it.path) }
        val queue = listOf(rel(current.path)) + PlayQueue.after(rel(current.path), names.filter { '/' !in it })
        val all = queue.map { n ->
            val f = byName[n] ?: return@map null
            val onDisk = File(savePath, f.path)
            val uri = if (f.done && onDisk.isFile) android.net.Uri.fromFile(onDisk).toString() else url(f.index) ?: return@map null
            val subs = if (!nearby) emptyList() else SubtitleNeighbours.find(n, names).mapNotNull { s ->
                val sf = byName[s.path] ?: return@mapNotNull null
                val sd = File(savePath, sf.path)
                val su = if (sd.isFile && sf.done) android.net.Uri.fromFile(sd).toString() else url(sf.index) ?: return@mapNotNull null
                SubFile(su, s.mime, s.language, s.path.substringAfterLast('/'), s.forced, s.path.substringAfterLast('.'))
            }
            PlayItem(
                key = ResumeBook.torrentKey(id, f.index), title = f.path.substringAfterLast('/'), uri = uri, subtitles = subs,
                torrentId = id, fileIndex = f.index, path = onDisk.absolutePath, sizeBytes = f.size,
            )
        }
        // the file asked for comes first or nothing plays: never the next episode in its place
        return if (all.firstOrNull() == null) emptyList() else all.filterNotNull()
    }
}
