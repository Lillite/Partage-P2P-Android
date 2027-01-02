package fr.lillite.partage.bittorrent.importer

import fr.lillite.partage.bittorrent.FilePriority
import fr.lillite.partage.bittorrent.qbtapi.QbtJson
import fr.lillite.partage.core.Bencoding
import fr.lillite.partage.core.TorrentFiles
import fr.lillite.partage.core.bList
import fr.lillite.partage.core.bLong
import fr.lillite.partage.core.bText
import fr.lillite.partage.core.i18n.Texts

/**
 * LF-1, LF-5: qBittorrent's « BT_backup » folder, read and written as qBittorrent 4.4 to 5.x do
 * (src/base/bittorrent/bencoderesumedatastorage.cpp): « <id>.fastresume » holds libtorrent's resume
 * data plus « qBt-* » keys, « <id>.torrent » the metadata, « queue » one id per line.
 */
object QbtBackup {
    /** qBittorrent's « use the general setting » for ratio and times (DEFAULT_*_LIMIT) and « no limit ». */
    private const val USE_GLOBAL = -2L
    private const val NO_LIMIT = -1L
    const val MAX_FILE = TorrentFiles.MAX_SIZE
    private const val MIN_RATIO = 0.001f

    /** LF-5: the exact priorities, « low » included, in a list exported by this app; qBittorrent, which has no « low », ignores it. */
    private const val OUR_PRIORITIES = "partage-file_priority"

    fun scan(folder: ImportFolder): ImportScan {
        val names = folder.list()
        val queue = folder.read("queue", 4 * 1024 * 1024)?.toString(Charsets.ISO_8859_1)
            ?.lineSequence()?.map { it.trim().lowercase() }?.filter { it.isNotEmpty() }?.toList().orEmpty()
        val torrents = ArrayList<ImportedTorrent>()
        val problems = ArrayList<ImportProblem>()
        names.filter { it.endsWith(".fastresume") }.forEach { name ->
            val id = name.removeSuffix(".fastresume")
            runCatching { read(folder, id, queue.indexOf(id.lowercase())) }
                .onSuccess { t -> if (t != null) torrents += t else problems += ImportProblem(name, Texts.get("bt.import.noTorrent")) }
                .onFailure { problems += ImportProblem(name, it.message ?: it.javaClass.simpleName) }
        }
        return ImportScan(torrents.sortedWith(compareBy({ if (it.queuePosition < 0) Int.MAX_VALUE else it.queuePosition }, { it.origin })), problems)
    }

    private fun read(folder: ImportFolder, id: String, queuePos: Int): ImportedTorrent? {
        val resume = folder.read("$id.fastresume", MAX_FILE) ?: return null
        return fromResume(resume, folder.read("$id.torrent", MAX_FILE), ImportClient.QBITTORRENT, "$id.fastresume", queuePos)
    }

    /**
     * One torrent from libtorrent's resume data [resume] (with qBittorrent's « qBt-* » keys when it
     * has them) and its metadata [torrentFile]; null when neither holds the metadata.
     * RS-113: also read for the other clients built on libtorrent ([LibtorrentResumeImport]).
     */
    internal fun fromResume(resume: ByteArray, torrentFile: ByteArray?, client: ImportClient, origin: String, queuePos: Int = -1): ImportedTorrent? {
        val top = Bencoding.decodeSpanned(resume)
        val m = top.values
        // qBittorrent 4.4+ keeps the metadata apart; older ones left it in the resume data (« info »),
        // copied byte for byte so that its hash stays the torrent's
        val torrent = torrentFile ?: inlineTorrent(top) ?: return null
        TorrentFiles.inspect(torrent)
        val flags = m.bLong("paused") == 1L
        val autoManaged = m.bLong("auto_managed") == 1L
        // libtorrent's « save_path » is where the data is now (qBittorrent's temporary folder while
        // it downloads); « qBt-savePath » is only the folder it moves to at the end
        val savePath = m.bText("save_path").orEmpty().ifBlank { m.bText("qBt-downloadPath").orEmpty() }.ifBlank { m.bText("qBt-savePath").orEmpty() }
        return ImportedTorrent(
            client = client,
            torrentBytes = torrent,
            libtorrentResume = resume,
            savePath = savePath,
            name = m.bText("qBt-name").orEmpty(),
            comment = m.bText("qBt-comment").orEmpty(),
            category = m.bText("qBt-category").orEmpty(),
            tags = m.bList("qBt-tags")?.mapNotNull { Bencoding.text(it)?.trim()?.takeIf(String::isNotEmpty) }?.toSet().orEmpty(),
            // qBittorrent's « stopped » is paused and out of the queue
            paused = flags && !autoManaged,
            queuePosition = queuePos,
            ratioLimit = ratio(m),
            seedMinutes = minutes(m.bLong("qBt-seedingTimeLimit")),
            inactiveSeedMinutes = minutes(m.bLong("qBt-inactiveSeedingTimeLimit")),
            firstLast = m.bLong("qBt-firstLastPiecePriority")?.let { it == 1L },
            sequential = m.bLong("sequential_download") == 1L,
            filePriorities = priorities(m),
            downloadLimit = m.long0("download_rate_limit").coerceIn(0, Int.MAX_VALUE.toLong()).toInt(),
            uploadLimit = m.long0("upload_rate_limit").coerceIn(0, Int.MAX_VALUE.toLong()).toInt(),
            addedAt = m.long0("added_time"),
            doneAt = m.long0("completed_time"),
            uploaded = m.long0("total_uploaded"),
            downloaded = m.long0("total_downloaded"),
            seedingSeconds = m.long0("seeding_time"),
            activeSeconds = m.long0("active_time"),
            origin = origin,
        )
    }

    /** qBittorrent's own scale: 1 is « normal » there (« low » here); a value it does not know is normal too. */
    private fun priorities(m: Map<String, Any>): List<FilePriority>? =
        m.bList(OUR_PRIORITIES)?.map { FilePriority.of((it as? Long ?: 4L).toInt()) }
            ?: m.bList("file_priority")?.map { QbtJson.priorityOf((it as? Long ?: 1L).toInt()) ?: FilePriority.NORMAL }

    private fun Map<String, Any>.long0(key: String): Long = bLong(key) ?: 0L

    internal fun inlineTorrent(top: Bencoding.Spanned): ByteArray? = top.raw("info")?.let { Bencoding.encode(mapOf("info" to Bencoding.Raw(it))) }

    /** « qBt-ratioLimit » is the ratio × 1000 (or, in some versions, the ratio as text). */
    private fun ratio(m: Map<String, Any>): Float? {
        val r = when (val v = m["qBt-ratioLimit"]) {
            is Long -> v / 1000.0
            is ByteArray -> Bencoding.text(v)?.trim()?.toDoubleOrNull() ?: return null
            else -> return null
        }
        return when {
            r <= USE_GLOBAL + 0.0005 -> null

            r < 0 -> 0f

            // a limit of 0 in qBittorrent stops at once: the smallest ratio here, never « no limit »
            r == 0.0 -> MIN_RATIO

            else -> r.toFloat()
        }
    }

    /** -2 = the general setting (null), -1 = no limit (0 here), else minutes. */
    private fun minutes(v: Long?): Int? = when {
        v == null || v == USE_GLOBAL -> null
        v < 0 -> 0
        else -> v.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    /** What this app knows of a torrent, written into qBittorrent's keys at export. */
    data class Labels(
        val name: String = "",
        val comment: String = "",
        val category: String = "",
        val tags: Set<String> = emptySet(),
        val savePath: String = "",
        val ratioLimit: Float? = null,
        val seedMinutes: Int? = null,
        val firstLast: Boolean = false,
        val finished: Boolean = false,
        val stopped: Boolean = false,
    )

    /**
     * LF-5: libtorrent resume data made into a qBittorrent « .fastresume »: the « qBt-* » keys are
     * added and the metadata is left out (qBittorrent keeps it in « <id>.torrent »). Every libtorrent
     * key is copied byte for byte.
     */
    fun fastresume(libtorrentResume: ByteArray, l: Labels): ByteArray {
        val top = Bencoding.decodeSpanned(libtorrentResume)
        val out = linkedMapOf<String, Any>()
        top.spans.keys.filter { it !in METADATA_KEYS && !it.startsWith("qBt-") }.forEach { out[it] = Bencoding.Raw(top.raw(it)!!) }
        top.raw("file_priority")?.let { out[OUR_PRIORITIES] = Bencoding.Raw(it) }
        if (l.stopped) {
            out["paused"] = 1L
            out["auto_managed"] = 0L
        }
        out["qBt-ratioLimit"] = l.ratioLimit?.let { if (it <= 0f) NO_LIMIT * 1000 else kotlin.math.round(it * 1000.0).toLong() } ?: (USE_GLOBAL * 1000)
        out["qBt-seedingTimeLimit"] = l.seedMinutes?.let { if (it <= 0) NO_LIMIT else it.toLong() } ?: USE_GLOBAL
        out["qBt-inactiveSeedingTimeLimit"] = USE_GLOBAL
        out["qBt-shareLimitsMode"] = "Default"
        out["qBt-shareLimitAction"] = "Default"
        out["qBt-category"] = l.category
        out["qBt-tags"] = l.tags.sorted()
        out["qBt-name"] = l.name
        out["qBt-comment"] = l.comment
        out["qBt-seedStatus"] = if (l.finished) 1L else 0L
        out["qBt-contentLayout"] = "Original"
        out["qBt-firstLastPiecePriority"] = if (l.firstLast) 1L else 0L
        out["qBt-stopCondition"] = "None"
        if (l.savePath.isNotBlank()) {
            out["qBt-savePath"] = l.savePath
            out["qBt-downloadPath"] = ""
        }
        return Bencoding.encode(out)
    }

    /** The « queue » file: one id per line, in queue order. */
    fun queueFile(ids: List<String>): ByteArray = ids.joinToString("") { "$it\n" }.toByteArray(Charsets.ISO_8859_1)

    private val METADATA_KEYS = setOf("info", "creation date", "created by", "comment")
}
