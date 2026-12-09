package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** What eMule publishes about a media file on Kad (length, bitrate, codec, tags). */
data class MediaInfo(
    val lengthSec: Int = 0,
    val bitrateKbps: Int = 0,
    val codec: String = "",
    val artist: String = "",
    val album: String = "",
    val title: String = "",
) {
    val isEmpty: Boolean get() = lengthSec <= 0 && bitrateKbps <= 0 && codec.isEmpty() && artist.isEmpty() && album.isEmpty() && title.isEmpty()
}

/**
 * Media details of our shared files, read once per file (the app reads them with Android's
 * media retriever) and kept in media.tsv. eMule publishes them with the keywords, so that
 * searches filtered by length or bitrate find our files too.
 */
class MediaInfoStore(dataDir: File) {
    private val file = File(dataDir, "media.tsv")
    private val map = ConcurrentHashMap<String, MediaInfo>()
    /** Files read and found without media details: not read again this run. */
    private val tried = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var dirty = false

    init {
        runCatching {
            if (file.isFile) file.readLines().forEach { l ->
                val p = l.split('\t')
                if (p.size >= 7) map[p[0]] = MediaInfo(p[1].toIntOrNull() ?: 0, p[2].toIntOrNull() ?: 0, p[3], p[4], p[5], p[6])
            }
        }
    }

    fun get(md4Hex: String): MediaInfo? = map[md4Hex.lowercase()]

    /** Reads the details of up to [max] media files not seen yet with [extract]; returns how many were found. */
    fun fill(files: List<KnownFile>, extract: (KnownFile) -> MediaInfo?, max: Int = 20): Int {
        var found = 0
        files.asSequence()
            .filter { isMedia(it.name) && !map.containsKey(it.md4Hex) && it.md4Hex !in tried }
            .take(max)
            .forEach { f ->
                tried += f.md4Hex
                val info = runCatching { extract(f) }.getOrNull()?.let { clean(it) }
                if (info != null && !info.isEmpty) { map[f.md4Hex] = info; dirty = true; found++ }
            }
        if (dirty) save()
        return found
    }

    private fun clean(i: MediaInfo) = i.copy(
        codec = i.codec.take(16).filter { !it.isISOControl() && it != '\t' },
        artist = i.artist.take(128).filter { !it.isISOControl() && it != '\t' },
        album = i.album.take(128).filter { !it.isISOControl() && it != '\t' },
        title = i.title.take(128).filter { !it.isISOControl() && it != '\t' },
    )

    private fun save() {
        runCatching {
            val tmp = File(file.path + ".tmp")
            tmp.writeText(map.entries.joinToString("") { (k, v) -> listOf(k, v.lengthSec, v.bitrateKbps, v.codec, v.artist, v.album, v.title).joinToString("\t") + "\n" })
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
            dirty = false
        }.onFailure { Journal.w("eMule", "media.tsv non enregistré : ${it.message}") }
    }

    companion object {
        private val MEDIA = setOf("avi", "mkv", "mp4", "m4v", "mov", "webm", "mpg", "mpeg", "ts", "wmv", "flv", "3gp",
            "mp3", "m4a", "aac", "flac", "ogg", "opus", "wav", "wma")
        fun isMedia(name: String) = name.substringAfterLast('.', "").lowercase() in MEDIA
    }
}
