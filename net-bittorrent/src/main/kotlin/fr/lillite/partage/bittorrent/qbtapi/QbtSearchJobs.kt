package fr.lillite.partage.bittorrent.qbtapi

import fr.lillite.partage.bittorrent.web.HttpError
import fr.lillite.partage.core.Category
import fr.lillite.partage.core.MergedHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.SearchSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** « all » and « enabled » keep the app's choice; otherwise only the named sources among [known]. */
internal fun chosen(asked: List<String>, known: List<String>): Set<String>? {
    val lower = asked.map { it.lowercase() }
    if (lower.isEmpty() || "enabled" in lower) return null
    if ("all" in lower) return known.toSet()
    return asked.filter { it in known }.toSet().ifEmpty { throw HttpError(400, "Aucune source connue : " + asked.joinToString("|")) }
}

/** One search source of the app as search/plugins shows it (LE-23). */
data class QbtPluginInfo(
    val name: String,
    val fullName: String,
    val url: String,
    val version: String,
    val enabled: Boolean,
    /** qBittorrent category ids it answers (« all », « movies »…). */
    val categories: List<String> = listOf("all"),
)

/** What the app does with its sources and its Python plugins (lot 3c) when a client asks. */
interface QbtPluginOps {
    fun list(): List<QbtPluginInfo>

    /** installPlugin: addresses of .py files (or file paths the app may read). */
    fun install(sources: List<String>)
    fun uninstall(names: List<String>)
    fun enable(names: List<String>, on: Boolean)
    fun update()
}

/**
 * search/ of the qBittorrent Web API on the app's own search (LE-23): each job runs the app's merged
 * search ([run], the same sources and the same filters as the Recherche tab), keeps its last
 * snapshot and answers status and results the way qBittorrent does (at most [MAX_RUNNING] at
 * once, 409 beyond, like qBittorrent's « Unable to create more than 5 concurrent searches »).
 */
class QbtSearchJobs(
    private val run: (SearchQuery, Set<String>?) -> Flow<SearchSnapshot>,
    private val plugins: QbtPluginOps,
    private val scope: CoroutineScope,
) : QbtSearch {
    private class Job1(val pattern: String) {
        @Volatile var snapshot: SearchSnapshot? = null

        @Volatile var running = true

        var job: Job? = null
    }

    private val jobs = LinkedHashMap<Int, Job1>()
    private var next = 1

    override fun start(pattern: String, category: String, plugins: List<String>): Int {
        if (pattern.isBlank()) throw HttpError(400, "pattern vide")
        val names = chosen(plugins, this.plugins.list().map { it.name })
        val j = Job1(pattern)
        val id = synchronized(jobs) {
            if (jobs.values.count { it.running } >= MAX_RUNNING) throw HttpError(409, "Unable to create more than $MAX_RUNNING concurrent searches.")
            // a client that never calls search/delete: the oldest finished searches and their results go
            while (jobs.size >= MAX_KEPT) jobs.entries.firstOrNull { !it.value.running }?.let { jobs.remove(it.key) } ?: break
            next++.also { jobs[it] = j }
        }
        j.job = scope.launch {
            try {
                run(SearchQuery(pattern.trim(), categoryOf(category)), names).collect { j.snapshot = it }
            } finally {
                j.running = false
            }
        }
        return id
    }

    private fun job(id: Int): Job1 = synchronized(jobs) { jobs[id] } ?: throw HttpError(404, "Recherche introuvable")

    override fun stop(id: Int) {
        val j = job(id)
        j.job?.cancel()
        j.running = false
    }

    override fun delete(id: Int) {
        stop(id)
        synchronized(jobs) { jobs.remove(id) }
    }

    override fun status(id: Int?): JsonArray {
        val list = synchronized(jobs) { if (id == null) jobs.toList() else listOf(id to job(id)) }
        return buildJsonArray {
            list.forEach { (i, j) ->
                add(
                    buildJsonObject {
                        put("id", i)
                        put("status", if (j.running) "Running" else "Stopped")
                        put("total", j.snapshot?.hits?.size ?: 0)
                    },
                )
            }
        }
    }

    override fun results(id: Int, limit: Int, offset: Int): JsonObject {
        val j = job(id)
        val hits = j.snapshot?.hits.orEmpty()
        val from = if (offset < 0) maxOf(0, hits.size + offset) else minOf(offset, hits.size)
        val page = hits.drop(from).let { if (limit > 0) it.take(limit) else it }
        return buildJsonObject {
            put("status", if (j.running) "Running" else "Stopped")
            put("total", hits.size)
            putJsonArray("results") { page.forEach { add(row(it)) } }
        }
    }

    override fun plugins(): JsonArray = buildJsonArray {
        plugins.list().forEach { p ->
            add(
                buildJsonObject {
                    put("name", p.name)
                    put("fullName", p.fullName)
                    put("url", p.url)
                    put("version", p.version)
                    put("enabled", p.enabled)
                    putJsonArray("supportedCategories") {
                        p.categories.forEach { c ->
                            add(
                                buildJsonObject {
                                    put("id", c)
                                    put("name", CATEGORY_NAMES[c] ?: c)
                                },
                            )
                        }
                    }
                },
            )
        }
    }

    override fun install(sources: List<String>) = plugins.install(sources)

    override fun uninstall(names: List<String>) = plugins.uninstall(names)

    override fun enable(names: List<String>, on: Boolean) = plugins.enable(names, on)

    override fun update() = plugins.update()

    companion object {
        const val MAX_RUNNING = 5
        const val MAX_KEPT = 50

        /** qBittorrent's categories (searchpluginmanager.cpp) and their English names. */
        val CATEGORY_NAMES = linkedMapOf(
            "all" to "All categories", "anime" to "Anime", "books" to "Books", "games" to "Games", "movies" to "Movies",
            "music" to "Music", "pictures" to "Pictures", "software" to "Software", "tv" to "TV shows",
        )

        /** The app's nearest category for a qBittorrent one (anime and tv are videos, books documents). */
        fun categoryOf(c: String): Category = when (c.lowercase()) {
            "anime", "movies", "tv" -> Category.VIDEO
            "music" -> Category.AUDIO
            "books" -> Category.DOCUMENT
            "games", "software" -> Category.PROGRAM
            "pictures" -> Category.IMAGE
            else -> Category.ALL
        }

        /** One result in qBittorrent's shape (searchjobs: fileName, fileUrl, fileSize, nbSeeders…). */
        fun row(h: MergedHit): JsonObject {
            val best = h.links.firstOrNull()
            return buildJsonObject {
                put("fileName", h.title)
                put("fileUrl", best?.link.orEmpty())
                put("fileSize", h.size)
                put("nbSeeders", h.completeSources.takeIf { it > 0 } ?: h.sources)
                put("nbLeechers", maxOf(0, h.sources - h.completeSources))
                put("siteUrl", best?.origin.orEmpty())
                put("descrLink", best?.pageUrl.orEmpty())
                put("engineName", h.origins.joinToString(", "))
                put("pubDate", h.links.mapNotNull { it.published }.maxOrNull()?.let { it / 1000 } ?: -1L)
                putJsonObject("networks") { h.networks.forEach { put(it.name, JsonPrimitive(true)) } }
            }
        }
    }
}
