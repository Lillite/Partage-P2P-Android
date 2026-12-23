package fr.lillite.partage.bittorrent.importer

import fr.lillite.partage.bittorrent.FilePriority
import fr.lillite.partage.core.Bencoding
import fr.lillite.partage.core.TorrentFiles
import fr.lillite.partage.core.bDict
import fr.lillite.partage.core.bList
import fr.lillite.partage.core.bLong
import fr.lillite.partage.core.i18n.Texts

/**
 * LF-2: Transmission's configuration folder (« resume/ » and « torrents/ »), as written by
 * libtransmission/resume.cc. Transmission 4 names both files « <info hash>.resume|.torrent »; older
 * versions « <name>.<16 hex>.resume|.torrent ». Keys are read in both spellings (« added-date » and
 * « added_date ») since the format moved over the versions. The pieces are checked again by the
 * engine: Transmission's own record of them is not libtorrent's.
 */
object TransmissionImport {
    fun scan(folder: ImportFolder): ImportScan {
        val torrents = ArrayList<ImportedTorrent>()
        val problems = ArrayList<ImportProblem>()
        val torrentNames = folder.list("torrents").filter { it.endsWith(".torrent") }.toSet()
        folder.list("resume").filter { it.endsWith(".resume") }.forEach { name ->
            val stem = name.removeSuffix(".resume")
            val torrentName = "$stem.torrent".takeIf { it in torrentNames }
            if (torrentName == null) {
                problems += ImportProblem("resume/$name", Texts.get("bt.import.noTorrent"))
                return@forEach
            }
            runCatching { read(folder, "resume/$name", "torrents/$torrentName") }
                .onSuccess { torrents += it }
                .onFailure { problems += ImportProblem("resume/$name", it.message ?: it.javaClass.simpleName) }
        }
        // Transmission's own queue order first, then the date it was added
        return ImportScan(torrents.sortedWith(compareBy({ if (it.queuePosition < 0) Int.MAX_VALUE else it.queuePosition }, { it.addedAt })), problems)
    }

    private fun read(folder: ImportFolder, resumePath: String, torrentPath: String): ImportedTorrent {
        val torrent = folder.read(torrentPath, TorrentFiles.MAX_SIZE) ?: error(Texts.get("bt.import.noTorrent"))
        val resume = folder.read(resumePath, TorrentFiles.MAX_SIZE) ?: error(Texts.get("torrent.file.truncated"))

        @Suppress("UNCHECKED_CAST")
        val m = Bencoding.decode(resume) as? Map<String, Any> ?: error(Texts.get("torrent.file.invalid"))
        val labels = m.list("labels")?.mapNotNull { Bencoding.text(it)?.trim()?.takeIf(String::isNotEmpty) }.orEmpty()
        return ImportedTorrent(
            client = ImportClient.TRANSMISSION,
            torrentBytes = torrent,
            savePath = m.text("destination").orEmpty(),
            name = m.text("name").orEmpty(),
            // Transmission's labels are free words: the first one is the category, all are tags
            category = labels.firstOrNull().orEmpty(),
            tags = labels.toSet(),
            paused = m.long("paused") == 1L,
            queuePosition = m.long("queue-position")?.toInt() ?: -1,
            ratioLimit = ratio(m.dict("ratio-limit")),
            inactiveSeedMinutes = idle(m.dict("idle-limit")),
            sequential = m.long("sequential-download") == 1L,
            filePriorities = priorities(m, fileCount(torrent)),
            downloadLimit = rate(m.dict("speed-limit-down")),
            uploadLimit = rate(m.dict("speed-limit-up")),
            addedAt = m.long0("added-date"),
            doneAt = m.long0("done-date"),
            uploaded = m.long0("uploaded"),
            downloaded = m.long0("downloaded"),
            seedingSeconds = m.long0("seeding-time-seconds"),
            activeSeconds = m.long0("seeding-time-seconds") + m.long0("downloading-time-seconds"),
            origin = resumePath,
        )
    }

    /** « dnd » 1 = not wanted; « priority » -1 low, 0 normal, 1 high; null when all are normal. */
    private fun priorities(m: Map<String, Any>, files: Int): List<FilePriority>? {
        val dnd = m.list("dnd")?.map { it as? Long ?: 0L }?.takeIf { it.size == files }
        val prio = m.list("priority")?.map { it as? Long ?: 0L }?.takeIf { it.size == files }
        if (dnd == null && prio == null) return null
        val out = List(files) { i ->
            val p = prio?.get(i) ?: 0L
            when {
                dnd?.get(i) == 1L -> FilePriority.SKIP
                p > 0 -> FilePriority.HIGH
                p < 0 -> FilePriority.LOW
                else -> FilePriority.NORMAL
            }
        }
        return out.takeIf { l -> l.any { it != FilePriority.NORMAL } }
    }

    /** « ratio-mode » 0 = general setting, 1 = its own ratio, 2 = no limit. */
    private fun ratio(r: Map<String, Any>?): Float? = when (r?.long("ratio-mode")) {
        1L -> r.text("ratio-limit")?.trim()?.toFloatOrNull()?.coerceAtLeast(0f)
        2L -> 0f
        else -> null
    }

    /** « idle-mode » 0 = general setting, 1 = its own minutes, 2 = no limit. */
    private fun idle(r: Map<String, Any>?): Int? = when (r?.long("idle-mode")) {
        1L -> r.long("idle-limit")?.toInt()?.coerceAtLeast(0)
        2L -> 0
        else -> null
    }

    /** « speed-Bps » when « use-speed-limit » is on (older files: « speed-limit » in kB/s, Transmission's speed_K = 1000). */
    private fun rate(d: Map<String, Any>?): Int {
        d ?: return 0
        if (d.long("use-speed-limit") != 1L) return 0
        d.long("speed-Bps")?.let { return it.coerceIn(0, Int.MAX_VALUE.toLong()).toInt() }
        return d.long("speed-limit")?.let { (it * 1000).coerceIn(0, Int.MAX_VALUE.toLong()).toInt() } ?: 0
    }

    /** Files of the torrent in libtorrent's order (v1 list, single file, or v2 file tree). */
    internal fun fileCount(torrent: ByteArray): Int {
        val info = Bencoding.decodeSpanned(torrent).values.bDict("info") ?: error(Texts.get("torrent.file.noInfo"))
        info.bList("files")?.let { files -> return files.count { f -> (f as? Map<*, *>)?.let { Bencoding.text(it["attr"])?.contains('p') } != true } }
        if (info.bLong("length") != null) return 1
        return info.bDict("file tree")?.let { count(it, 0) } ?: 1
    }

    private fun count(node: Map<*, *>, depth: Int): Int {
        require(depth < Bencoding.MAX_DEPTH) { Texts.get("torrent.file.tooDeep") }
        return node.entries.sumOf { (k, v) -> if (k == "") 1 else (v as? Map<*, *>)?.let { count(it, depth + 1) } ?: 0 }
    }
}

/** Transmission wrote « added-date » first, then « added_date »: both are read. */
private fun Map<String, Any>.either(key: String): Any? = this[key] ?: this[key.replace('-', '_')]

private fun Map<String, Any>.long(key: String): Long? = either(key) as? Long

private fun Map<String, Any>.long0(key: String): Long = long(key) ?: 0L

private fun Map<String, Any>.text(key: String): String? = Bencoding.text(either(key))

@Suppress("UNCHECKED_CAST")
private fun Map<String, Any>.dict(key: String): Map<String, Any>? = either(key) as? Map<String, Any>

@Suppress("UNCHECKED_CAST")
private fun Map<String, Any>.list(key: String): List<Any>? = either(key) as? List<Any>
