package fr.lillite.partage.bittorrent.importer

import fr.lillite.partage.core.Bencoding
import fr.lillite.partage.core.TorrentFiles
import fr.lillite.partage.core.index.DataSetFormats
import fr.lillite.partage.core.index.IndexedTorrent

/**
 * RS-113: every torrent another client keeps, made into rows of the catalogue (the index), whatever
 * the client: the « .torrent » files of the chosen folder and of the sub-folders where the clients
 * keep them (Transmission « torrents », Deluge « state », qBittorrent « BT_backup »), and the
 * metadata kept inside resume data that has no « .torrent » beside it (older qBittorrent, libtorrent).
 * A private torrent (flag, or a private tracker's announce) is counted and kept out, as for any list:
 * qBittorrent and Deluge keep a torrent's trackers in its resume data, not in its .torrent, so they
 * are added to it before it is judged (its hash, taken on « info » alone, does not change).
 */
object ClientCatalog {
    /** The chosen folder itself, then where each client keeps its torrents. */
    val FOLDERS = listOf("", "torrents", "state", "BT_backup")

    /** The lists' names: the same in every language, so that the same client gives one list. */
    const val QBITTORRENT = "qBittorrent"
    const val TRANSMISSION = "Transmission"
    const val UTORRENT = "µTorrent"
    const val DELUGE = "Deluge"
    const val LIBTORRENT = "libtorrent"

    fun nameOf(c: ImportClient) = when (c) {
        ImportClient.QBITTORRENT -> QBITTORRENT
        ImportClient.TRANSMISSION -> TRANSMISSION
        ImportClient.UTORRENT -> UTORRENT
        ImportClient.LIBTORRENT -> LIBTORRENT
    }

    /** The client whose folder this is, by what it holds; the one [chosen] when nothing tells. */
    fun originOf(folder: ImportFolder, chosen: ImportClient): String {
        val names = FOLDERS.associateWith { runCatching { folder.list(it).toSet() }.getOrDefault(emptySet()) }
        val transmission = runCatching { folder.list("resume").any { it.endsWith(".resume") } }.getOrDefault(false)
        fun any(dir: String, suffix: String) = names[dir].orEmpty().any { it.endsWith(suffix) }
        val rootResume = any("", ".fastresume") || any("", ".resume")
        return when {
            listOf("", "state").any { d -> names[d].orEmpty().any { it == LibtorrentResumeImport.DELUGE_RESUME || it == LibtorrentResumeImport.DELUGE_BACKUP } } -> DELUGE
            "resume.dat" in names[""].orEmpty() -> UTORRENT
            any("BT_backup", ".fastresume") || (any("", ".fastresume") && "queue" in names[""].orEmpty()) -> QBITTORRENT
            transmission -> TRANSMISSION
            rootResume -> if (chosen == ImportClient.QBITTORRENT) QBITTORRENT else LIBTORRENT
            else -> nameOf(chosen)
        }
    }

    /**
     * Each file the catalogue reads, by its name in the chosen folder, read only when its turn comes:
     * the torrent with the trackers its resume data holds, null when there is no metadata (a magnet
     * never resolved); it throws for a file that cannot be read.
     */
    fun files(folder: ImportFolder): Sequence<Pair<String, () -> ByteArray?>> = sequence {
        for (dir in FOLDERS) {
            val names = runCatching { folder.list(dir) }.getOrDefault(emptyList())
            val prefix = if (dir.isEmpty()) "" else "$dir/"
            val torrents = names.filter { it.endsWith(".torrent") }.toSet()
            val resumes = names.filter(::isResume).associateBy { it.substringBeforeLast('.') }
            // Deluge: one file for all, by hash, read once and only if a torrent of this folder needs it
            val deluge = lazy { if (LibtorrentResumeImport.DELUGE_RESUME in names || LibtorrentResumeImport.DELUGE_BACKUP in names) LibtorrentResumeImport.delugeResumes(folder, prefix) else emptyMap() }
            for (n in names.sorted()) {
                val path = prefix + n
                val stem = n.substringBeforeLast('.')
                if (n in torrents) {
                    yield(path to {
                        folder.read(path, TorrentFiles.MAX_SIZE)?.let { t ->
                            val resume = resumes[stem]?.let { folder.read(prefix + it, TorrentFiles.MAX_SIZE) } ?: deluge.value[stem.lowercase()]
                            withTrackers(t, resume)
                        }
                    })
                }
                // resume data without a .torrent beside it: its metadata may be inside
                if (isResume(n) && "$stem.torrent" !in torrents) {
                    yield(path to { folder.read(path, TorrentFiles.MAX_SIZE)?.let { r -> inlineTorrent(r)?.let { withTrackers(it, r) } } })
                }
            }
        }
    }

    /** The rows of the catalogue, private torrents and unreadable files counted in [tally]. */
    fun rows(folder: ImportFolder, now: Long = System.currentTimeMillis(), tally: DataSetFormats.Tally = DataSetFormats.Tally()): Sequence<IndexedTorrent> =
        files(folder).flatMap { (name, read) ->
            val got = runCatching { read() }
            val bytes = got.getOrNull()
            // a file that cannot be read is told; resume data without metadata is no torrent
            if (got.isFailure || (bytes == null && name.endsWith(".torrent"))) tally.unreadable++
            if (bytes == null) emptySequence() else DataSetFormats.torrent(bytes.inputStream(), now, tally)
        }

    private fun isResume(name: String) = (name.endsWith(".fastresume") || name.endsWith(".resume")) && name != LibtorrentResumeImport.DELUGE_RESUME

    /** The « info » of resume data as a .torrent, byte for byte (its hash stays the torrent's); null without it. */
    private fun inlineTorrent(resume: ByteArray): ByteArray? = QbtBackup.inlineTorrent(Bencoding.decodeSpanned(resume))

    /**
     * [torrent] with the trackers of its libtorrent resume data added to its « announce-list »
     * (every other key, « info » first, kept byte for byte); as it is when there are none.
     */
    internal fun withTrackers(torrent: ByteArray, resume: ByteArray?): ByteArray {
        val extra = resume?.let { runCatching { trackersOf(it) }.getOrNull() }.orEmpty()
        if (extra.isEmpty()) return torrent
        val top = Bencoding.decodeSpanned(torrent)
        val out = linkedMapOf<String, Any>()
        top.spans.keys.forEach { k -> out[k] = Bencoding.Raw(top.raw(k)!!) }
        val tiers = (top.values["announce-list"] as? List<*>).orEmpty().mapNotNull { tier ->
            (tier as? List<*>)?.mapNotNull { Bencoding.text(it) }?.takeIf { it.isNotEmpty() }
        }
        out["announce-list"] = tiers + extra.map { listOf(it) }
        return Bencoding.encode(out)
    }

    /** libtorrent's « trackers »: a list of tiers, each a list of addresses. */
    private fun trackersOf(resume: ByteArray): List<String> {
        val m = Bencoding.decode(resume) as? Map<*, *> ?: return emptyList()
        return (m["trackers"] as? List<*>).orEmpty().flatMap { tier -> (tier as? List<*>).orEmpty().mapNotNull { Bencoding.text(it) } }
    }
}
