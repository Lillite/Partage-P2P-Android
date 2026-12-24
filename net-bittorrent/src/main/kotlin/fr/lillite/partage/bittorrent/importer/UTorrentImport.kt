package fr.lillite.partage.bittorrent.importer

import fr.lillite.partage.bittorrent.FilePriority
import fr.lillite.partage.core.Bencoding
import fr.lillite.partage.core.TorrentFiles
import fr.lillite.partage.core.i18n.Texts

/**
 * LF-3: µTorrent and BitTorrent (the Windows client): « resume.dat », one dictionary per .torrent of
 * the same folder, keyed by the .torrent's name. « path » is the file itself for a single-file
 * torrent and the content's own folder otherwise. Only « do not download » is taken from « prio »
 * (its other byte values are not documented); the engine checks the pieces again.
 */
object UTorrentImport {
    private const val MAX_RESUME = 64 * 1024 * 1024

    fun scan(folder: ImportFolder): ImportScan {
        val raw = folder.read("resume.dat", MAX_RESUME) ?: return ImportScan(emptyList(), listOf(ImportProblem("resume.dat", Texts.get("bt.import.noResume"))))

        @Suppress("UNCHECKED_CAST")
        val top = Bencoding.decode(raw) as? Map<String, Any> ?: return ImportScan(emptyList(), listOf(ImportProblem("resume.dat", Texts.get("torrent.file.invalid"))))
        val torrents = ArrayList<ImportedTorrent>()
        val problems = ArrayList<ImportProblem>()
        val here = folder.list().toSet()
        top.forEach { (key, value) ->
            // « .fileguard » and « rec » are µTorrent's own entries
            @Suppress("UNCHECKED_CAST")
            val e = value as? Map<String, Any> ?: return@forEach
            if (key.startsWith(".") || key == "rec") return@forEach
            // the key is the name the .torrent was saved under (sometimes with its full path)
            val name = String(key.toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8).replace('\\', '/').substringAfterLast('/')
            if (name !in here) {
                problems += ImportProblem(name, Texts.get("bt.import.noTorrent"))
                return@forEach
            }
            runCatching { read(folder, name, e) }
                .onSuccess { torrents += it }
                .onFailure { problems += ImportProblem(name, it.message ?: it.javaClass.simpleName) }
        }
        return ImportScan(torrents.sortedBy { it.addedAt }, problems)
    }

    private fun read(folder: ImportFolder, name: String, e: Map<String, Any>): ImportedTorrent {
        val torrent = folder.read(name, TorrentFiles.MAX_SIZE) ?: error(Texts.get("bt.import.noTorrent"))
        val info = TorrentFiles.inspect(torrent)
        val files = TransmissionImport.fileCount(torrent)
        val path = PathMapping.normal(Bencoding.text(e["path"]).orEmpty()).trimEnd('/')
        require(path.isNotEmpty()) { Texts.get("bt.import.noPath") }
        // single file: « path » is the file; several: the content's folder, which may have been renamed
        val parent = path.substringBeforeLast('/', "")
        val last = path.substringAfterLast('/')
        val prio = (e["prio"] as? ByteArray)?.takeIf { it.size == files }
        val labels = buildList {
            Bencoding.text(e["label"])?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
            (e["labels"] as? List<*>)?.forEach { l -> Bencoding.text(l)?.trim()?.takeIf { it.isNotEmpty() }?.let(::add) }
        }.distinct()
        val known = info.trackers.toSet()
        return ImportedTorrent(
            client = ImportClient.UTORRENT,
            torrentBytes = torrent,
            savePath = parent,
            rootName = last.takeIf { it != info.name }.orEmpty(),
            name = Bencoding.text(e["caption"])?.takeIf { it != info.name }.orEmpty(),
            category = labels.firstOrNull().orEmpty(),
            tags = labels.toSet(),
            // « started » 0 = stopped, 1 = started, 2 = paused
            paused = (e["started"] as? Long ?: 1L) != 1L,
            filePriorities = prio?.map { if (it.toInt() == 0) FilePriority.SKIP else FilePriority.NORMAL }?.takeIf { l -> l.any { it == FilePriority.SKIP } },
            addedAt = e["added_on"] as? Long ?: 0,
            doneAt = e["completed_on"] as? Long ?: 0,
            uploaded = e["uploaded"] as? Long ?: 0,
            downloaded = e["downloaded"] as? Long ?: 0,
            seedingSeconds = e["seedtime"] as? Long ?: 0,
            activeSeconds = e["runtime"] as? Long ?: 0,
            extraTrackers = (e["trackers"] as? List<*>)?.mapNotNull { Bencoding.text(it)?.trim()?.takeIf { t -> t.isNotEmpty() && t !in known } }.orEmpty(),
            origin = name,
        )
    }
}
