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

    /** Deluge keeps them all in one file: room for many thousands of torrents, within a phone's memory. */
    private const val MAX_DELUGE = 64 * 1024 * 1024

    /** Deluge's copy of the file before its last write, read when the file itself is damaged. */
    const val DELUGE_BACKUP = "$DELUGE_RESUME.bak"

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
        if (DELUGE_RESUME in names || DELUGE_BACKUP in names) deluge(folder, problems, take)
        return ImportScan(torrents.sortedWith(compareBy({ it.addedAt }, { it.origin })), problems)
    }

    /** Deluge's one file: each torrent's resume data by its hash (bencoded text, as Deluge writes it). */
    private fun deluge(folder: ImportFolder, problems: MutableList<ImportProblem>, take: (String, ByteArray, ByteArray?) -> Unit) {
        val read = readDeluge(folder, "")
        if (read.error != null) {
            problems += ImportProblem(DELUGE_RESUME, read.error)
            return
        }
        read.bad.forEach { problems += ImportProblem("$DELUGE_RESUME:$it", Texts.get("torrent.file.invalid")) }
        read.resumes.toSortedMap().forEach { (hash, resume) -> take("$DELUGE_RESUME:$hash", resume, folder.read("$hash.torrent", TorrentFiles.MAX_SIZE)) }
    }

    /** RS-113: the resume data of Deluge's file in the folder [prefix] (« » or « state/ »), by lowercase hash; empty when unreadable. */
    fun delugeResumes(folder: ImportFolder, prefix: String): Map<String, ByteArray> = readDeluge(folder, prefix).resumes

    private class DelugeRead(val resumes: Map<String, ByteArray>, val bad: List<String> = emptyList(), val error: String? = null)

    private fun readDeluge(folder: ImportFolder, prefix: String): DelugeRead {
        val names = runCatching { folder.list(prefix.removeSuffix("/")) }.getOrDefault(emptyList())
        // the file itself, else Deluge's copy of it (what Deluge reads too when the file is damaged)
        val tries = listOf(DELUGE_RESUME, DELUGE_BACKUP).filter { it in names }
        val read = tries.map { name -> folder.read(prefix + name, MAX_DELUGE) }
        val top = read.firstNotNullOfOrNull { bytes -> bytes?.let { runCatching { Bencoding.decode(it) as? Map<*, *> }.getOrNull() } }
            ?: return DelugeRead(emptyMap(), error = Texts.get(if (read.any { it == null }) "torrent.file.tooBig" else "torrent.file.invalid"))
        val resumes = HashMap<String, ByteArray>()
        val bad = ArrayList<String>()
        top.forEach { (key, value) ->
            val hash = key.toString().takeIf { HASH.matches(it) }?.lowercase()
            // Deluge writes each resume data as bencoded text; anything else is not read (never encoded again)
            if (hash != null && value is ByteArray) resumes[hash] = value else bad += key.toString()
        }
        return DelugeRead(resumes, bad.sorted())
    }
}
