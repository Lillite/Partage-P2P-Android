package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeAtomically
import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.core.i18n.Texts
import java.io.File
import java.util.Properties

/** Download settings (Réglages › eMule › Téléchargements), read live. */
data class DownloadConfig(
    /** Downloads running at the same time (0: all); the others wait in the queue. */
    val maxActive: Int = 0,
    val addPaused: Boolean = false,
    /** When a download ends, the next waiting one of the same category starts first. */
    val startNextInCategory: Boolean = true,
    /** eMule's automatic priority for new downloads (high when rare, low when common). */
    val autoPriority: Boolean = true,
    /** First and last parts first: videos and archives can be previewed sooner. */
    val firstLastFirst: Boolean = true,
    /**
     * Intelligent Chunk Selection (eMule mods, eMuleAI): parts finished one by one, rare ones
     * first, without starting those other sources are on; started parts told to ICS clients.
     */
    val ics: Boolean = true,
    val a4af: A4afMode = A4afMode.AUTO,
    /** Reserve the whole size on disk when a download is added (no "disk full" halfway). */
    val reserveSpace: Boolean = false,
    /** Downloads pause below this free space in the download folder (0: never). */
    val minFreeBytes: Long = 2L * 1024 * 1024 * 1024,
    /** Resume data (eMule's .part.met) saved this often, with a .bak copy. */
    val resumeEveryMinutes: Int = 5,
)

/** Where a source shared by several downloads goes (A4AF). */
enum class A4afMode(private val labelKey: String) {
    AUTO("ed2k.ed2kDownloads.automatiquePrioritePuis"),
    RAREST("ed2k.ed2kDownloads.versFichierPlus"),
    MANUAL("ed2k.ed2kDownloads.manuelSeulementFichiers"),
    ;

    val label: String get() = Texts.get(labelKey)
}

enum class Ed2kPriority(val value: Int, val label: String) {
    LOW(0, "Basse"), NORMAL(1, "Normale"), HIGH(2, "Haute");

    companion object {
        fun of(v: Int) = entries.firstOrNull { it.value == v } ?: NORMAL
    }
}

/** User state of a download: eMule tells pause (sources kept) from stop (sources forgotten). */
enum class DownloadStatus(private val labelKey: String) {
    ACTIVE("ed2k.downloadStatus.active.label"), PAUSED("ed2k.downloadStatus.paused.label"), STOPPED("ed2k.ed2kDownloads.arrete"), QUEUED("ed2k.downloadStatus.queued.label"),
    ;

    val label: String get() = Texts.get(labelKey)
}

/**
 * A category: its own folder under the eMule folder, a color, and rules that pick it for new
 * downloads (extensions, or words in the name). Category 0 is "Tous" and has no rule.
 */
data class Ed2kCategory(
    val id: Int,
    val name: String,
    /** Sub-folder of the eMule folder where finished files go ("" : the eMule folder itself). */
    val folder: String = "",
    val color: Long = 0xFF607D8B,
    val extensions: List<String> = emptyList(),
    val words: List<String> = emptyList(),
    /** Priority given to new downloads of this category (null: the usual one). */
    val priority: Ed2kPriority? = null,
) {
    fun matches(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        if (ext.isNotEmpty() && extensions.any { it.trim('.', ' ').lowercase() == ext }) return true
        val n = fr.lillite.partage.core.normalize(fileName)
        return words.any { w -> w.isNotBlank() && fr.lillite.partage.core.normalize(w) in n }
    }
}

/** What the engine remembers about one download besides jed2k's resume data. */
data class DownloadMeta(
    val id: String,
    /** Final name (renaming applies when the file is complete). */
    val name: String,
    val category: Int = 0,
    val priority: Ed2kPriority = Ed2kPriority.NORMAL,
    val autoPriority: Boolean = false,
    val sequential: Boolean = false,
    val firstLast: Boolean = true,
    val status: DownloadStatus = DownloadStatus.ACTIVE,
    val added: Long = System.currentTimeMillis(),
    /** Destination sub-folder chosen for this file (null: its category's). */
    val folder: String? = null,
    /** Sources shared with other downloads go to this one first (A4AF, manual). */
    val a4af: Boolean = false,
    val lastStarted: Long = 0,
    /** Set once the file is complete and moved: kept in the list until cleared. */
    val finishedAt: Long = 0,
    val size: Long = 0,
    val path: String? = null,
    /** This file's own settings (Sivka): most sources kept (0: the global setting). */
    val maxSources: Int = 0,
    /** Minutes without a needed part before a source is dropped (-1: global, 0: never). */
    val dropNoNeeded: Int = -1,
    /** Sources removed for good ("ip:port"), never asked again for this file. */
    val forbidden: List<String> = emptyList(),
    /** What the download checker found once the file was complete ([FileCheck.Problem] names). */
    val warnings: List<String> = emptyList(),
    /** Where the complete file is being moved, until its end is recorded (null: not at its end). */
    val movingTo: String? = null,
    /** ED-97: last time every part was here or at a source (ms, 0: never). */
    val lastSeenComplete: Long = 0,
)

/** A finished download (history), kept after the file was moved or deleted. */
data class HistoryEntry(
    val md4: String,
    val name: String,
    val size: Long,
    val added: Long,
    val finished: Long,
    val category: Int,
    val path: String,
)

/** One download as the eMule tab shows it. */
data class Ed2kDownload(
    val id: String,
    val name: String,
    val size: Long,
    val done: Long,
    val downRate: Long,
    val status: DownloadStatus,
    val finished: Boolean,
    val error: String?,
    val category: Int,
    val priority: Ed2kPriority,
    val autoPriority: Boolean,
    /** Priority in use (the automatic one when [autoPriority]). */
    val effectivePriority: Ed2kPriority,
    val sequential: Boolean,
    val firstLast: Boolean,
    val a4af: Boolean,
    val sources: Int,
    val activeSources: Int,
    val queuedSources: Int,
    /** Best place in a source's queue (0: none). */
    val bestRank: Int,
    /** Part bar: 0 missing, 1 downloading, 2 complete, 3 corrupt (being repaired). */
    val parts: List<Byte>,
    /** Connected sources having each part. */
    val availability: List<Int>,
    val added: Long,
    val finishedAt: Long,
    val etaSeconds: Long?,
    /** Enough of the start is there to open the file in a player. */
    val previewable: Boolean,
    val path: String?,
    /** Download checker findings, in words (finished files only). */
    val warnings: List<String> = emptyList(),
    /** This file's own settings: most sources (0: global), "no needed part" delay (-1: global). */
    val maxSources: Int = 0,
    val dropNoNeeded: Int = -1,
    /** Sources removed for good from this file. */
    val forbiddenCount: Int = 0,
    /** ED-97: every part is here or at a source that answered within the hour. */
    val wholeNow: Boolean = false,
    /** ED-97: last time it was so (ms, 0: never), kept from one run to the next. */
    val lastSeenComplete: Long = 0,
) {
    val progress: Float get() = if (size <= 0) 0f else (done.toFloat() / size).coerceIn(0f, 1f)
}

/** Détails › Infos and Liens. */
data class Ed2kFileInfo(
    val id: String,
    val name: String,
    val size: Long,
    val md4: String,
    val aich: String?,
    val partHashes: List<String>,
    val added: Long,
    val category: String,
    val path: String?,
    val link: String,
    val linkWithSources: String,
)

/** Download options chosen on the add screen. */
data class AddOptions(
    val category: Int? = null,
    val priority: Ed2kPriority? = null,
    val paused: Boolean? = null,
    val sequential: Boolean = false,
)

/** Files of the downloads manager: one properties file per download, categories, history. */
internal class DownloadStore(private val dir: File) {
    private val metaDir = File(dir, "downloads")
    private val catFile = File(dir, "categories.properties")
    private val historyFile = File(dir, "history.tsv")

    private fun Properties.long(key: String): Long = getProperty(key)?.toLongOrNull() ?: 0

    fun load(id: String): DownloadMeta? {
        val f = File(metaDir, "$id.properties")
        if (!f.isFile) return null
        return runCatching {
            val p = Properties().apply { f.inputStream().use { load(it) } }
            DownloadMeta(
                id = id,
                name = p.getProperty("name") ?: return null,
                category = p.getProperty("category")?.toIntOrNull() ?: 0,
                priority = Ed2kPriority.of(p.getProperty("priority")?.toIntOrNull() ?: 1),
                autoPriority = p.getProperty("autoPriority") == "true",
                sequential = p.getProperty("sequential") == "true",
                firstLast = p.getProperty("firstLast") != "false",
                status = runCatching { DownloadStatus.valueOf(p.getProperty("status") ?: "ACTIVE") }.getOrDefault(DownloadStatus.ACTIVE),
                added = p.getProperty("added")?.toLongOrNull() ?: System.currentTimeMillis(),
                folder = p.getProperty("folder")?.takeIf { it.isNotEmpty() },
                a4af = p.getProperty("a4af") == "true",
                lastStarted = p.long("lastStarted"),
                finishedAt = p.long("finishedAt"),
                size = p.long("size"),
                path = p.getProperty("path")?.takeIf { it.isNotEmpty() },
                maxSources = p.getProperty("maxSources")?.toIntOrNull() ?: 0,
                dropNoNeeded = p.getProperty("dropNoNeeded")?.toIntOrNull() ?: -1,
                forbidden = p.getProperty("forbidden").orEmpty().split(',').filter { it.contains(':') },
                warnings = p.getProperty("warnings").orEmpty().split(',').filter { it.isNotBlank() },
                movingTo = p.getProperty("movingTo")?.takeIf { it.isNotEmpty() },
                lastSeenComplete = p.long("lastSeenComplete"),
            )
        }.getOrNull()
    }

    /** [sync] false: the caller flushes it to the disk a moment later ([sync]). False when it could not be written. */
    fun save(m: DownloadMeta, sync: Boolean = true): Boolean =
        runCatching {
            metaDir.mkdirs()
            val p = Properties()
            p["name"] = m.name
            p["category"] = m.category.toString()
            p["priority"] = m.priority.value.toString()
            p["autoPriority"] = m.autoPriority.toString()
            p["sequential"] = m.sequential.toString()
            p["firstLast"] = m.firstLast.toString()
            p["status"] = m.status.name
            p["added"] = m.added.toString()
            p["folder"] = m.folder.orEmpty()
            p["a4af"] = m.a4af.toString()
            p["lastStarted"] = m.lastStarted.toString()
            p["finishedAt"] = m.finishedAt.toString()
            p["size"] = m.size.toString()
            p["path"] = m.path.orEmpty()
            p["maxSources"] = m.maxSources.toString()
            p["dropNoNeeded"] = m.dropNoNeeded.toString()
            p["forbidden"] = m.forbidden.joinToString(",")
            p["warnings"] = m.warnings.joinToString(",")
            m.movingTo?.let { p["movingTo"] = it }
            if (m.lastSeenComplete > 0) p["lastSeenComplete"] = m.lastSeenComplete.toString()
            File(metaDir, "${m.id}.properties").writeAtomically(sync) { p.store(it, null) }
        }.onFailure { Journal.w("eMule", "Enregistrement du téléchargement ${m.id} impossible", it) }.isSuccess

    fun sync(id: String) {
        runCatching { File(metaDir, "$id.properties").inputStream().use { it.fd.sync() } } // removed meanwhile: nothing to keep
    }

    fun delete(id: String) { File(metaDir, "$id.properties").delete() }

    /** Every download remembered (finished ones included). */
    fun all(): List<DownloadMeta> =
        metaDir.listFiles { f -> f.name.endsWith(".properties") }.orEmpty().mapNotNull { load(it.name.removeSuffix(".properties")) }

    fun categories(): List<Ed2kCategory> {
        val p = Properties()
        if (catFile.isFile) runCatching { catFile.inputStream().use { p.load(it) } }
        val ids = p.stringPropertyNames().mapNotNull { it.substringAfter("cat.").substringBefore('.').toIntOrNull() }.toSortedSet()
        val list = ids.filter { it != 0 }.mapNotNull { id ->
            val k = "cat.$id."
            val name = p.getProperty(k + "name") ?: return@mapNotNull null
            Ed2kCategory(
                id = id,
                name = name,
                folder = safeFolder(p.getProperty(k + "folder").orEmpty()),
                color = p.getProperty(k + "color")?.toLongOrNull() ?: 0xFF607D8B,
                extensions = p.getProperty(k + "ext").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() },
                words = p.getProperty(k + "words").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() },
                priority = p.getProperty(k + "priority")?.toIntOrNull()?.let { Ed2kPriority.of(it) },
            )
        }
        return listOf(Ed2kCategory(0, Texts.get("ed2k.ed2kDownloads.tous"))) + list
    }

    fun saveCategories(list: List<Ed2kCategory>) {
        runCatching {
            dir.mkdirs()
            val p = Properties()
            list.filter { it.id != 0 }.forEach { c ->
                val k = "cat.${c.id}."
                p[k + "name"] = c.name
                p[k + "folder"] = safeFolder(c.folder)
                p[k + "color"] = c.color.toString()
                p[k + "ext"] = c.extensions.joinToString(",")
                p[k + "words"] = c.words.joinToString(",")
                c.priority?.let { p[k + "priority"] = it.value.toString() }
            }
            catFile.writeAtomically { p.store(it, null) }
        }.onFailure { Journal.w("eMule", "Enregistrement des catégories impossible", it) }
    }

    fun history(): List<HistoryEntry> {
        if (!historyFile.isFile) return emptyList()
        return historyFile.readLines().mapNotNull { line ->
            val f = line.split('\t')
            if (f.size < 7) return@mapNotNull null
            runCatching {
                HistoryEntry(f[0], unescape(f[1]), f[2].toLong(), f[3].toLong(), f[4].toLong(), f[5].toInt(), unescape(f[6]))
            }.getOrNull()
        }
    }

    /** False when it could not be written. */
    fun addHistory(e: HistoryEntry): Boolean =
        runCatching {
            dir.mkdirs()
            // a line cut by a kill is closed first: it must not swallow this one
            val start = if (endsInMiddleOfLine(historyFile)) "\n" else ""
            java.io.FileOutputStream(historyFile, true).use { it.write((start + historyLine(e)).toByteArray()); it.fd.sync() }
        }.onFailure { Journal.w("eMule", "Enregistrement dans l'historique impossible", it) }.isSuccess

    /** CM-3: see [DownloadMarks]. */
    val marks = DownloadMarks(dir)

    /** False when it could not be written. */
    fun rewriteHistory(list: List<HistoryEntry>): Boolean =
        runCatching { historyFile.writeTextAtomically(list.joinToString("") { historyLine(it) }) }
            .onFailure { Journal.w("eMule", "Enregistrement de l'historique impossible", it) }.isSuccess

    companion object {
        /** A relative sub-folder without ".." or absolute parts. */
        fun safeFolder(f: String): String =
            f.replace('\\', '/').split('/').map { it.trim() }.filter { it.isNotEmpty() && it != "." && it != ".." }
                .joinToString("/") { fr.lillite.partage.core.Links.safeName(it) }
    }
}

private fun historyLine(e: HistoryEntry) =
    listOf(e.md4, escape(e.name), e.size, e.added, e.finished, e.category, escape(e.path)).joinToString("\t") + "\n"

private fun endsInMiddleOfLine(f: File): Boolean = f.length() > 0 &&
    java.io.RandomAccessFile(f, "r").use {
        it.seek(f.length() - 1)
        it.read() != '\n'.code
    }

private fun escape(s: String) = s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n")
private fun unescape(s: String) = buildString {
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (c == '\\' && i + 1 < s.length) {
            append(
                when (s[i + 1]) {
                    't' -> '\t'
                    'n' -> '\n'
                    else -> s[i + 1]
                },
            )
            i += 2
        } else {
            append(c)
            i++
        }
    }
}

/**
 * Renaming many files at once: replace a text, add a prefix or a suffix (before the extension),
 * number them; the extension is kept.
 */
object MassRename {
    fun apply(names: List<String>, find: String, replace: String, prefix: String, suffix: String, numberFrom: Int?): List<String> =
        names.mapIndexed { i, name ->
            val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
            var base = name.substring(0, dot)
            val ext = name.substring(dot)
            if (find.isNotEmpty()) base = base.replace(find, replace)
            val num = numberFrom?.let { " " + (it + i).toString().padStart(names.size.toString().length.coerceAtLeast(2), '0') }.orEmpty()
            fr.lillite.partage.core.Links.safeName(prefix + base + suffix + num + ext)
        }
}

/** One point of a download's graph (sampled every 10 s, one hour kept). */
data class GraphPoint(val time: Long, val sources: Int, val active: Int, val rate: Long)

/**
 * Who shows each download (PN-32): a finished file stays in the session for up to a second after
 * it is recorded, and must not be listed twice meanwhile. [metas] is one same copy for the three groups.
 */
internal class ListedDownloads(val running: List<String>, val finished: List<DownloadMeta>, val away: List<DownloadMeta>) {
    companion object {
        fun of(handles: Set<String>, metas: Map<String, DownloadMeta>, unreachable: Set<String>): ListedDownloads {
            val (finished, going) = metas.values.partition { it.finishedAt > 0 }
            val done = finished.mapTo(HashSet()) { it.id }
            return ListedDownloads(handles.filter { it !in done }, finished, going.filter { it.id in unreachable && it.id !in handles })
        }
    }
}
