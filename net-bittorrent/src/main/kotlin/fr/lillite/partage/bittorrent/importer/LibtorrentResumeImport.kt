package fr.lillite.partage.bittorrent.importer

import fr.lillite.partage.core.Bencoding
import fr.lillite.partage.core.TorrentFiles
import fr.lillite.partage.core.i18n.Texts

/**
 * RS-113: the torrents of another client built on libtorrent, with the pieces it had (its resume
 * data is libtorrent's own, taken over without a check, as for qBittorrent):
 * - Deluge's « state » folder: « torrents.fastresume » holds the resume data of every torrent, by
 *   its hash, and « <hash>.torrent » its metadata (deluge/core/torrentmanager.py);
 * - a folder of « <name>.resume » or « <name>.fastresume » files (libtorrent's write_resume_data),
 *   each with « <name>.torrent » beside it or its metadata inside (« info »).
 */
object LibtorrentResumeImport {
    const val DELUGE_RESUME = "torrents.fastresume"

    /** Deluge keeps them all in one file: room for many thousands of torrents. */
    private const val MAX_DELUGE = 256 * 1024 * 1024

    private val HASH = Regex("[0-9a-fA-F]{40}")

    fun scan(folder: ImportFolder): ImportScan {
        val names = folder.list().toSet()
        val torrents = ArrayList<ImportedTorrent>()
        val problems = ArrayList<ImportProblem>()
        val take = { origin: String, resume: ByteArray, torrent: ByteArray? ->
            runCatching { QbtBackup.fromResume(resume, torrent, ImportClient.LIBTORRENT, origin) }
                .onSuccess { t -> if (t != null) torrents += t else problems += ImportProblem(origin, Texts.get("bt.import.noTorrent")) }
                .onFailure { problems += ImportProblem(origin, it.message ?: it.javaClass.simpleName) }
            Unit
        }
        names.filter { (it.endsWith(".resume") || it.endsWith(".fastresume")) && it != DELUGE_RESUME }.sorted().forEach { name ->
            val stem = name.substringBeforeLast('.')
            val resume = folder.read(name, TorrentFiles.MAX_SIZE)
            if (resume == null) problems += ImportProblem(name, Texts.get("torrent.file.tooBig")) else take(name, resume, folder.read("$stem.torrent", TorrentFiles.MAX_SIZE))
        }
        if (DELUGE_RESUME in names) deluge(folder, problems, take)
        return ImportScan(torrents.sortedWith(compareBy({ it.addedAt }, { it.origin })), problems)
    }

    /** Deluge's one file: a dictionary of hash to resume data (bencoded text in Deluge 2, a dictionary in some older ones). */
    private fun deluge(folder: ImportFolder, problems: MutableList<ImportProblem>, take: (String, ByteArray, ByteArray?) -> Unit) {
        val all = folder.read(DELUGE_RESUME, MAX_DELUGE)
        val top = runCatching { all?.let { Bencoding.decode(it) as? Map<*, *> } }.getOrNull()
        if (top == null) {
            problems += ImportProblem(DELUGE_RESUME, Texts.get("torrent.file.invalid"))
            return
        }
        top.entries.sortedBy { it.key.toString() }.forEach { (key, value) ->
            val hash = key.toString().takeIf { HASH.matches(it) }?.lowercase()
            val resume = when (value) {
                is ByteArray -> value
                is Map<*, *> -> runCatching { Bencoding.encode(value) }.getOrNull()
                else -> null
            }
            when {
                hash == null || resume == null -> problems += ImportProblem("$DELUGE_RESUME:$key", Texts.get("torrent.file.invalid"))
                else -> take("$DELUGE_RESUME:$hash", resume, folder.read("$hash.torrent", TorrentFiles.MAX_SIZE))
            }
        }
    }
}
