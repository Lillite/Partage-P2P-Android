package fr.lillite.partage.search.media

import fr.lillite.partage.core.MediaDb
import fr.lillite.partage.core.Work
import fr.lillite.partage.core.WorkIds
import fr.lillite.partage.core.WorkKind
import fr.lillite.partage.core.normalize
import fr.lillite.partage.search.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import okhttp3.OkHttpClient
import java.io.BufferedReader
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * IMDb's own data files (« for personal and non-commercial use », refreshed daily by IMDb), as an
 * option the user turns on: off by default, fetched on Wi-Fi only (the app decides), at most once
 * a week. Only films, series and games are kept, in a small file on the phone, and searched there.
 */
class ImdbDataset(
    private val dir: File,
    private val client: OkHttpClient = Http.client,
    private val url: String = "https://datasets.imdbws.com/title.basics.tsv.gz",
    private val now: () -> Long = System::currentTimeMillis,
) : MediaDb {
    override val name = "IMDb (fichiers)"
    override val kinds = setOf(WorkKind.MOVIE, WorkKind.SERIES, WorkKind.GAME)

    private val compact get() = File(dir, "imdb-titres.tsv.gz")

    /** The small file of kept titles (read by the titles in every language, OE-25). */
    internal val compactFile: File get() = compact
    private val lock = Mutex()

    val ready: Boolean get() = compact.exists()
    val updatedAt: Long get() = if (compact.exists()) compact.lastModified() else 0L
    fun needsRefresh(): Boolean = now() - updatedAt > REFRESH_MS

    /** Fetches and shrinks IMDb's file when a week old. Call only on Wi-Fi. */
    suspend fun refresh(force: Boolean = false): Boolean = lock.withLock {
        if (!force && !needsRefresh()) return@withLock false
        val raw = File(dir, "title.basics.tsv.gz")
        val tmp = File(dir, "imdb-titres.tsv.gz.part")
        try {
            Http.download(client, url, raw, mapOf("User-Agent" to APP_UA), maxBytes = 2L shl 30)
            withContext(Dispatchers.IO) {
                GZIPInputStream(raw.inputStream(), 1 shl 16).bufferedReader().use { input ->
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

    fun delete() { compact.delete() }

    override suspend fun search(text: String): List<Work> {
        if (!compact.exists()) return emptyList()
        return withContext(Dispatchers.IO) {
            GZIPInputStream(compact.inputStream(), 1 shl 16).bufferedReader().use { find(it, text) }
        }
    }

    suspend fun find(lines: BufferedReader, text: String, max: Int = 20): List<Work> {
        val q = normalize(text).split(' ').filter { it.isNotEmpty() }
        if (q.isEmpty()) return emptyList()
        val whole = q.joinToString(" ")
        val hits = ArrayList<Pair<Int, Work>>()
        var n = 0
        for (line in lines.lineSequence()) {
            if (++n % 50_000 == 0) yield()
            // the searchable column first, without cutting the whole line (most lines do not match)
            var at = 0
            repeat(3) { if (at >= 0) at = line.indexOf('\t', at).let { i -> if (i < 0) -1 else i + 1 } }
            if (at < 0) continue
            val end = line.indexOf('\t', at)
            if (end < 0) continue
            val norm = line.substring(at, end)
            if (!q.all { norm.contains(it) }) continue
            val f = line.split('\t')
            if (f.size < 6) continue
            val names = norm.split(" | ")
            val score = when { names.any { it == whole } -> 100; names.any { it.startsWith(whole) } -> 70; else -> 40 } + if (f[1] == "movie" || f[1] == "tvSeries") 5 else 0
            val kind = when (f[1]) { "tvSeries", "tvMiniSeries" -> WorkKind.SERIES; "videoGame" -> WorkKind.GAME; else -> WorkKind.MOVIE }
            hits += score to Work(
                title = f[4], kind = kind, year = f[2].toIntOrNull(), originalTitle = f[5].takeIf { it.isNotBlank() && it != f[4] },
                ids = WorkIds(imdb = f[0]), sources = setOf(name), page = "https://www.imdb.com/title/${f[0]}/",
            )
        }
        return hits.sortedWith(compareByDescending<Pair<Int, Work>> { it.first }.thenByDescending { it.second.year ?: 0 }).take(max).map { it.second }
    }

    companion object {
        const val REFRESH_MS = 7L * 24 * 3600 * 1000
        private val KEPT = setOf("movie", "tvSeries", "tvMiniSeries", "tvMovie", "tvSpecial", "videoGame")

        /**
         * IMDb's columns: tconst, titleType, primaryTitle, originalTitle, isAdult, startYear, …
         * Kept: id, type, year, searchable form of both titles, title, original title.
         */
        fun shrink(input: BufferedReader, emit: (String) -> Unit) {
            for (line in input.lineSequence()) {
                val f = line.split('\t')
                if (f.size < 6 || f[1] !in KEPT) continue
                val year = f[5].takeIf { it != "\\N" }.orEmpty()
                val original = f[3].takeIf { it != f[2] && it != "\\N" }.orEmpty()
                val norm = (normalize(f[2]) + if (original.isNotEmpty()) " | " + normalize(original) else "").replace('\t', ' ')
                emit(listOf(f[0], f[1], year, norm, f[2].replace('\t', ' '), original.replace('\t', ' ')).joinToString("\t"))
            }
        }
    }
}
