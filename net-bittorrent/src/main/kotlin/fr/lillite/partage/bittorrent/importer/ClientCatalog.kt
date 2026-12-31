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
 * A private torrent (flag, or a private tracker's announce) is counted and kept out, as for any list.
 */
object ClientCatalog {
    /** The chosen folder itself, then where each client keeps its torrents. */
    val FOLDERS = listOf("", "torrents", "state", "BT_backup")

    /** Each file the catalogue reads, by its name in the chosen folder, read only when its turn comes. */
    fun files(folder: ImportFolder): Sequence<Pair<String, () -> ByteArray?>> = sequence {
        for (dir in FOLDERS) {
            val names = runCatching { folder.list(dir) }.getOrDefault(emptyList())
            val torrents = names.filter { it.endsWith(".torrent") }.toSet()
            val prefix = if (dir.isEmpty()) "" else "$dir/"
            for (n in names.sorted()) {
                when {
                    n in torrents -> yield(prefix + n to { folder.read(prefix + n, TorrentFiles.MAX_SIZE) })
                    // resume data without a .torrent beside it: its metadata may be inside
                    isResume(n) && "${n.substringBeforeLast('.')}.torrent" !in torrents ->
                        yield(prefix + n to { folder.read(prefix + n, TorrentFiles.MAX_SIZE)?.let(::inlineTorrent) })
                }
            }
        }
    }

    /** The rows of the catalogue, private torrents and unreadable files counted in [tally]. */
    fun rows(folder: ImportFolder, now: Long = System.currentTimeMillis(), tally: DataSetFormats.Tally = DataSetFormats.Tally()): Sequence<IndexedTorrent> =
        files(folder).flatMap { (name, read) ->
            val bytes = runCatching { read() }.getOrNull()
            // a .torrent too big or gone is told; resume data without metadata is no torrent
            if (bytes == null && name.endsWith(".torrent")) tally.unreadable++
            if (bytes == null) emptySequence() else DataSetFormats.torrent(bytes.inputStream(), now, tally)
        }

    private fun isResume(name: String) = (name.endsWith(".fastresume") || name.endsWith(".resume")) && name != LibtorrentResumeImport.DELUGE_RESUME

    /** The « info » of resume data as a .torrent, byte for byte (its hash stays the torrent's); null without it. */
    private fun inlineTorrent(resume: ByteArray): ByteArray? = runCatching { QbtBackup.inlineTorrent(Bencoding.decodeSpanned(resume)) }.getOrNull()
}
