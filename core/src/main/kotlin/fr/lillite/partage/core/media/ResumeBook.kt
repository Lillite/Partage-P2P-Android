package fr.lillite.partage.core.media

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * LG-5: where each media file was left. A file is known by its key (the torrent's info-hash and
 * file index, the eD2k hash, or the path of a file of « Mes fichiers »), so a renamed or moved
 * torrent file keeps its place. Plain Kotlin: the app stores [encode] in a file of its own.
 */
class ResumeBook(entries: List<Entry> = emptyList()) {
    @Serializable
    data class Entry(
        val key: String,
        val title: String,
        val positionMs: Long,
        val durationMs: Long,
        val updatedAt: Long,
        /** The source the « Reprendre » list opens again: a path, or an address of the local stream. */
        val source: String = "",
        val audioLanguage: String? = null,
        val subtitleLanguage: String? = null,
    ) {
        /** Share of the file already seen, 0 to 1. */
        val progress: Float get() = if (durationMs <= 0) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
    }

    private val byKey = LinkedHashMap<String, Entry>().apply { entries.sortedBy { it.updatedAt }.forEach { put(it.key, it) } }

    @Synchronized
    fun get(key: String): Entry? = byKey[key]

    /**
     * Keeps [e], or forgets the file when it was barely started or nearly finished ([worthKeeping]).
     * Returns true when the book changed.
     */
    @Synchronized
    fun put(e: Entry): Boolean {
        if (!worthKeeping(e.positionMs, e.durationMs)) return byKey.remove(e.key) != null
        byKey.remove(e.key)
        byKey[e.key] = e
        while (byKey.size > MAX_ENTRIES) byKey.remove(byKey.keys.first())
        return true
    }

    @Synchronized
    fun remove(key: String): Boolean = byKey.remove(key) != null

    /** LG-5: the « Reprendre » list, the most recent first. */
    @Synchronized
    fun recent(limit: Int = RECENT): List<Entry> = byKey.values.reversed().take(limit)

    @Synchronized
    fun encode(): ByteArray = JSON.encodeToString(Book.serializer(), Book(byKey.values.toList())).toByteArray()

    @Serializable
    private data class Book(val entries: List<Entry>)

    companion object {
        /** Under this position a file is « not started ». */
        const val MIN_POSITION_MS = 5_000L

        /** From this share on a file is « finished ». */
        const val FINISHED_SHARE = 0.95

        /** The last 30 s of a file count as finished too (credits). */
        const val FINISHED_TAIL_MS = 30_000L

        const val MAX_ENTRIES = 500
        const val RECENT = 20

        private val JSON = Json { ignoreUnknownKeys = true }

        fun worthKeeping(positionMs: Long, durationMs: Long): Boolean {
            if (positionMs < MIN_POSITION_MS) return false
            if (durationMs <= 0) return true
            return positionMs < durationMs * FINISHED_SHARE && positionMs < durationMs - FINISHED_TAIL_MS
        }

        /** A book read from [bytes]; an unreadable file gives an empty book (never an error at opening). */
        fun decode(bytes: ByteArray): ResumeBook = decodeOrNull(bytes) ?: ResumeBook()

        /** [decode], null when [bytes] cannot be read. */
        fun decodeOrNull(bytes: ByteArray): ResumeBook? =
            runCatching { ResumeBook(JSON.decodeFromString(Book.serializer(), bytes.decodeToString()).entries) }.getOrNull()

        /** The key of a torrent file: info-hash and index (stable through renames and moves). */
        fun torrentKey(infoHash: String, index: Int): String = "bt:${infoHash.lowercase()}:$index"

        /** The key of an eMule file: its eD2k hash. */
        fun ed2kKey(hash: String): String = "ed2k:${hash.lowercase()}"

        /** The key of any other file: its path. */
        fun fileKey(path: String): String = "file:$path"
    }
}
