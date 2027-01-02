package fr.lillite.partage.search.media

import fr.lillite.partage.core.LangTitle
import fr.lillite.partage.core.MediaDb
import fr.lillite.partage.core.TitleSource
import fr.lillite.partage.core.Work
import fr.lillite.partage.core.WorkIds
import fr.lillite.partage.core.WorkKind
import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.normalize
import fr.lillite.partage.search.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import okhttp3.OkHttpClient
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.util.BitSet
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * The anime offline database (manami-project, ODbL 1.0), OE-36: about 41 000 anime with the
 * synonyms gathered from MyAnimeList, AniList, AniDB, Kitsu, Anime-Planet, aniSearch, Simkl and
 * more, and the numbers that tie them together. An option: off by default, fetched on Wi-Fi only
 * (the app decides), at most once a week, kept as a small file and searched on the phone.
 */
class AnimeOfflineDb(
    private val dir: File,
    private val client: OkHttpClient = Http.client,
    private val url: String = "https://github.com/manami-project/anime-offline-database/releases/latest/download/anime-offline-database.jsonl",
    private val now: () -> Long = System::currentTimeMillis,
) : MediaDb, TitleSource {
    override val name = Texts.get("search.media.animeoffline.name")
    override val kinds = setOf(WorkKind.ANIME)

    private val compact get() = File(dir, "animes.tsv.gz")
    private val lock = Mutex()

    val ready: Boolean get() = compact.exists()
    val updatedAt: Long get() = if (compact.exists()) compact.lastModified() else 0L

    /** Last try, kept so that a failed download is not tried again at every search (once a day at most). */
    private val tried get() = File(dir, "animes.essai")
    fun needsRefresh(): Boolean = now() - updatedAt > REFRESH_MS && now() - tried.lastModified() > RETRY_MS

    /** Fetches and shrinks the database when a week old. Call only on Wi-Fi. */
    suspend fun refresh(force: Boolean = false): Boolean = lock.withLock {
        if (!force && !needsRefresh()) return@withLock false
        val raw = File(dir, "anime-offline-database.jsonl")
        val tmp = File(dir, "animes.tsv.gz.part")
        withContext(Dispatchers.IO) {
            tried.writeTextAtomically(now().toString())
            tried.setLastModified(now())
        }
        try {
            Http.download(client, url, raw, mapOf("User-Agent" to APP_UA), maxBytes = 1L shl 30)
            withContext(Dispatchers.IO) {
                raw.bufferedReader().use { input ->
                    GZIPOutputStream(tmp.outputStream().buffered()).bufferedWriter().use { out -> shrink(input) { out.write(it); out.newLine() } }
                }
                if (!tmp.renameTo(compact)) { compact.delete(); tmp.renameTo(compact) }
                compact.setLastModified(now())
            }
            true
        } finally {
            raw.delete()
            tmp.delete()
        }
    }

    fun delete() { compact.delete(); tried.delete() }

    private suspend fun <T> lines(block: suspend (BufferedReader) -> T): T? {
        if (!compact.exists()) return null
        return withContext(Dispatchers.IO) { GZIPInputStream(compact.inputStream(), 1 shl 16).bufferedReader().use { block(it) } }
    }

    override suspend fun search(text: String): List<Work> = lines { find(it, text) }.orEmpty()

    override suspend fun titles(work: Work): List<LangTitle> {
        val i = work.ids
        if (listOf(i.mal, i.anilist, i.anidb, i.kitsu).all { it == null }) return emptyList()
        return lines { r ->
            for (line in r.lineSequence()) {
                val f = line.split('\t')
                if (f.size < COLS) continue
                val hit = (i.mal != null && f[0] == i.mal.toString()) || (i.anilist != null && f[1] == i.anilist.toString()) ||
                    (i.anidb != null && f[2] == i.anidb.toString()) || (i.kitsu != null && f[3] == i.kitsu.toString())
                if (hit) return@lines (listOf(f[10]) + f[11].split(SEP)).filter { it.isNotBlank() }.map { LangTitle(it, null, name) }
            }
            emptyList()
        }.orEmpty()
    }

    suspend fun find(lines: BufferedReader, text: String, max: Int = 20): List<Work> {
        val q = normalize(text).split(' ').filter { it.isNotEmpty() }
        if (q.isEmpty()) return emptyList()
        val whole = q.joinToString(" ")
        val hits = ArrayList<Pair<Int, Work>>()
        var n = 0
        for (line in lines.lineSequence()) {
            if (++n % 5_000 == 0) yield()
            val f = line.split('\t')
            val names = if (f.size < COLS) null else f[9].split(" | ")
            if (names != null && names.any { nm -> q.all { nm.contains(it) } }) {
                val score = when { names.any { it == whole } -> 100; names.any { it.startsWith(whole) } -> 70; else -> 40 }
                hits += score to toWork(f)
            }
        }
        return hits.sortedWith(compareByDescending<Pair<Int, Work>> { it.first }.thenByDescending { it.second.year ?: 0 }).take(max).map { it.second }
    }

    private fun toWork(f: List<String>): Work {
        val synonyms = f[11].split(SEP).filter { it.isNotBlank() }
        return Work(
            title = f[10],
            kind = WorkKind.ANIME,
            year = f[6].toIntOrNull(),
            altTitles = synonyms,
            poster = f[8].takeIf { it.startsWith("https://") },
            ids = WorkIds(mal = f[0].toIntOrNull(), anilist = f[1].toIntOrNull(), anidb = f[2].toIntOrNull(), kitsu = f[3].toIntOrNull(), simkl = f[4].toIntOrNull()),
            episodes = f[7].toIntOrNull() ?: 0,
            sources = setOf(name),
            page = f[0].toIntOrNull()?.let { "https://myanimelist.net/anime/$it" } ?: f[2].toIntOrNull()?.let { "https://anidb.net/anime/$it" },
        )
    }

    companion object {
        const val REFRESH_MS = 7L * 24 * 3600 * 1000
        const val RETRY_MS = 24L * 3600 * 1000
        private const val COLS = 12
        private const val SEP = "\u001f"
        private val NUMBER = Regex("/anime/(\\d+)")

        private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace(SEP, " ")

        /**
         * One anime per line of the JSON Lines file (the first line is the file's own description).
         * Kept: MyAnimeList, AniList, AniDB, Kitsu, Simkl numbers, type, year, episodes, thumbnail,
         * searchable forms, title, synonyms.
         */
        fun shrink(input: BufferedReader, emit: (String) -> Unit) {
            for (line in input.lineSequence()) row(line)?.let(emit)
        }

        /** One line of the compact file, or null for the description line and broken lines. */
        private fun row(line: String): String? {
            val o = line.takeIf { it.isNotBlank() }?.let { runCatching { parse(it).obj() }.getOrNull() } ?: return null
            val title = o.s("title") ?: return null
            val sources = o["sources"].arr().mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
            if (sources.isEmpty()) return null
            fun id(host: String) = sources.firstOrNull { it.contains(host) }?.let { NUMBER.find(it)?.groupValues?.get(1) }.orEmpty()
            val synonyms = o["synonyms"].arr().mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf { s -> s.isNotBlank() } }
            val norm = (listOf(title) + synonyms).map { normalize(it) }.filter { it.isNotEmpty() }.distinct().joinToString(" | ")
            return listOf(
                id("myanimelist.net"), id("anilist.co"), id("anidb.net"), id("kitsu."), id("simkl.com"),
                o.s("type").orEmpty(), o.o("animeSeason").s("year").orEmpty(), o.s("episodes").orEmpty(),
                o.s("thumbnail").orEmpty(), clean(norm), clean(title), synonyms.joinToString(SEP) { it.replace('\t', ' ').replace('\n', ' ') },
            ).joinToString("\t")
        }
    }
}

/**
 * IMDb's titles in every language (official file title.akas.tsv.gz, « for personal and
 * non-commercial use »), OE-25: an option, off by default, fetched on Wi-Fi only, at most every 30
 * days, and only once the IMDb files themselves are on the phone. Only the titles of the works kept
 * there are kept, in 64 small files by number, so that the titles of one work are read in a blink.
 */
class ImdbAkas(
    private val dir: File,
    private val basics: ImdbDataset,
    private val client: OkHttpClient = Http.client,
    private val url: String = "https://datasets.imdbws.com/title.akas.tsv.gz",
    private val now: () -> Long = System::currentTimeMillis,
) : TitleSource {
    override val name = "IMDb (titres)"
    private val lock = Mutex()
    private val stamp get() = File(dir, "akas.ok")

    val ready: Boolean get() = stamp.exists()
    val updatedAt: Long get() = if (stamp.exists()) stamp.lastModified() else 0L

    /** Last try, kept so that a failed download is not tried again at every search (once a day at most). */
    private val tried get() = File(dir, "akas.essai")
    fun needsRefresh(): Boolean = basics.ready && now() - updatedAt > REFRESH_MS && now() - tried.lastModified() > RETRY_MS

    private fun bucket(n: Int) = File(dir, "akas-%02d.tsv.gz".format(n))

    suspend fun refresh(force: Boolean = false): Boolean = lock.withLock {
        if (!basics.ready || (!force && !needsRefresh())) return@withLock false
        val raw = File(dir, "title.akas.tsv.gz")
        val parts = (0 until BUCKETS).map { File(dir, "akas-%02d.tsv.gz.part".format(it)) }
        withContext(Dispatchers.IO) {
            tried.writeTextAtomically(now().toString())
            tried.setLastModified(now())
        }
        try {
            Http.download(client, url, raw, mapOf("User-Agent" to APP_UA), maxBytes = 3L shl 30)
            withContext(Dispatchers.IO) {
                dir.mkdirs()
                // the numbers of the works kept: one bit each (a few MB for every IMDb number)
                val kept = BitSet()
                GZIPInputStream(basics.compactFile.inputStream(), 1 shl 16).bufferedReader().use { r ->
                    for (line in r.lineSequence()) number(line.substringBefore('\t'))?.let { kept.set(it) }
                }
                val outs: List<BufferedWriter> = parts.map { GZIPOutputStream(it.outputStream().buffered(1 shl 14)).bufferedWriter() }
                try {
                    GZIPInputStream(raw.inputStream(), 1 shl 16).bufferedReader().use { input -> shrink(input, kept) { id, row -> outs[id % BUCKETS].apply { write(row); newLine() } } }
                } finally {
                    outs.forEach { runCatching { it.close() } }
                }
                parts.forEachIndexed { i, p -> val t = bucket(i); if (!p.renameTo(t)) { t.delete(); p.renameTo(t) } }
                stamp.writeTextAtomically(now().toString())
                stamp.setLastModified(now())
            }
            true
        } finally {
            raw.delete()
            parts.forEach { it.delete() }
        }
    }

    fun delete() {
        for (b in 0 until BUCKETS) bucket(b).delete()
        stamp.delete()
        tried.delete()
    }

    override suspend fun titles(work: Work): List<LangTitle> {
        val id = work.ids.imdb ?: return emptyList()
        val n = number(id) ?: return emptyList()
        val f = bucket(n % BUCKETS)
        if (!f.exists()) return emptyList()
        return withContext(Dispatchers.IO) {
            GZIPInputStream(f.inputStream(), 1 shl 16).bufferedReader().use { r ->
                r.lineSequence().filter { it.startsWith(id + "\t") }.mapNotNull { line ->
                    val c = line.split('\t')
                    if (c.size < 4) null else LangTitle(c[1], c[2].ifEmpty { c[3].lowercase() }.ifEmpty { null }, name, region = c[2].isEmpty() && c[3].isNotEmpty())
                }.toList()
            }
        }
    }

    companion object {
        const val REFRESH_MS = 30L * 24 * 3600 * 1000
        const val RETRY_MS = 24L * 3600 * 1000
        const val BUCKETS = 64

        fun number(tconst: String): Int? = tconst.takeIf { it.startsWith("tt") }?.substring(2)?.toIntOrNull()

        /**
         * IMDb's columns: titleId, ordering, title, region, language, types, attributes, isOriginalTitle.
         * Kept for each kept work: one row per distinct title (id, title, language, region).
         */
        fun shrink(input: BufferedReader, kept: BitSet, emit: (Int, String) -> Unit) {
            var current = ""
            val seen = HashSet<String>()
            for (line in input.lineSequence()) {
                val f = line.split('\t')
                val n = if (f.size < 5) null else number(f[0])?.takeIf { kept.get(it) }
                val title = f.getOrNull(2)?.takeIf { it != "\\N" && it.isNotBlank() }
                if (n == null || title == null) continue
                if (f[0] != current) { current = f[0]; seen.clear() }
                if (seen.add(title.lowercase())) {
                    val lang = f[4].takeIf { it != "\\N" }.orEmpty()
                    val region = f[3].takeIf { it != "\\N" }.orEmpty()
                    emit(n, listOf(f[0], title.replace('\t', ' '), lang, region).joinToString("\t"))
                }
            }
        }
    }
}
