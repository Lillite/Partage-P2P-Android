package fr.lillite.partage.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlin.math.ln

sealed interface SourceState {
    data object Running : SourceState
    data class Done(val hits: Int) : SourceState
    data class Failed(val message: String) : SourceState
    data object TimedOut : SourceState
}

/** A merged result: one file, possibly seen on several networks and catalogues. */
data class MergedHit(
    val key: String,
    val title: String,
    val size: Long,
    val links: List<SearchHit>,
    val networks: Set<NetworkId>,
    val origins: Set<String>,
    val sources: Int,
    val completeSources: Int,
    val score: Double,
    /** Already shared, downloading, downloaded, known or suspected fake (with the reasons). */
    val check: HitCheck = HitCheck(),
    /** Best rating reported (1 to 5, 0 when none), and audio/video details when a network gave them. */
    val meta: FileMeta? = null,
) {
    /** The link to download first: the one with the most sources. */
    val best: SearchHit get() = links.maxBy { it.sources }
}

data class SearchSnapshot(
    val query: SearchQuery,
    val hits: List<MergedHit>,
    val sources: Map<String, SourceState>,
) {
    val finished: Boolean get() = sources.values.none { it == SourceState.Running }
}

/**
 * Sends one query to every source at once and merges the answers as they come.
 * A slow or failing source never blocks the others.
 */
class UnifiedSearch(
    private val sources: List<SearchSource>,
    private val timeoutMillis: Long = 45_000,
    private val maxHits: Int = 2_000,
    /** Snapshots are sent at most this often: the screen redraws a few times a second, not once per hit. */
    private val publishEveryMillis: Long = 300,
    /** What the app knows about a file (shared, downloaded, known fake); the fake heuristics are always on. */
    private val inspector: HitInspector? = null,
    /** Results whose name holds one of these words are dropped (ED-25). */
    private val blockedWords: List<String> = emptyList(),
    /** Results marked fake or suspect are dropped instead of shown in red. */
    private val hideFakes: Boolean = false,
) {
    fun run(query: SearchQuery): Flow<SearchSnapshot> = callbackFlow {
        val lock = Mutex()
        val merger = Merger(query, maxHits, inspector, hideFakes)
        val blocked = blockedWords.map { normalize(it) }.filter { it.isNotEmpty() }
        val states = sources.associate { it.name to (SourceState.Running as SourceState) }.toMutableMap()

        var dirty = false
        suspend fun publish() { dirty = false; send(SearchSnapshot(query, merger.sorted(), states.toMap())) }

        publish()
        if (sources.isEmpty()) close()
        val ticker = launch {
            while (true) {
                kotlinx.coroutines.delay(publishEveryMillis)
                lock.withLock { if (dirty) publish() }
            }
        }
        var remaining = sources.size
        Journal.i("Recherche", "« ${query.text} » (${query.category}) sur ${sources.size} sources")
        val t0 = System.currentTimeMillis()
        for (source in sources) launch {
            var count = 0
            val end: SourceState = try {
                withTimeout(timeoutMillis) {
                    // catalogues that only take words get the text without operators
                    val q = if (query.advanced && source.network == NetworkId.BITTORRENT) query.copy(text = query.plainText) else query
                    source.search(q).collect { hit ->
                        if (!matchesFilters(hit, query)) return@collect
                        if (blocked.isNotEmpty()) {
                            val n = normalize(hit.title)
                            if (blocked.any { n.contains(it) }) return@collect
                        }
                        count++
                        lock.withLock { if (merger.add(hit)) dirty = true }
                    }
                }
                SourceState.Done(count)
            } catch (_: TimeoutCancellationException) {
                SourceState.TimedOut
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SourceState.Failed(e.message ?: e.javaClass.simpleName)
            }
            val ms = System.currentTimeMillis() - t0
            when (end) {
                is SourceState.Failed -> Journal.w("Recherche", "${source.name} : échec en $ms ms · ${end.message}")
                SourceState.TimedOut -> Journal.w("Recherche", "${source.name} : délai dépassé ($count résultats reçus)")
                else -> Journal.i("Recherche", "${source.name} : $count résultats en $ms ms")
            }
            lock.withLock {
                states[source.name] = end
                publish()
                if (--remaining == 0) { ticker.cancel(); close() }
            }
        }
        awaitClose()
    }.conflate().flowOn(kotlinx.coroutines.Dispatchers.Default) // merging and sorting never run on the screen's thread

    companion object {
        fun matchesFilters(hit: SearchHit, q: SearchQuery): Boolean {
            if (q.minSize != null && hit.size in 1 until q.minSize) return false
            if (q.maxSize != null && hit.size > q.maxSize) return false
            if (q.extension != null && !hit.title.endsWith("." + q.extension.trimStart('.'), ignoreCase = true)) return false
            // sources: only when the catalogue counts them (0 means « unknown » for many)
            if (q.minSources > 0 && hit.sources in 1 until q.minSources) return false
            if (q.minComplete > 0 && hit.network != NetworkId.BITTORRENT && hit.completeSources < q.minComplete) return false
            hit.meta?.let { m ->
                if (!q.codec.isNullOrBlank() && !m.codec.isNullOrBlank() && !m.codec.contains(q.codec.trim(), ignoreCase = true)) return false
                if (q.minBitrate > 0 && m.bitrate in 1 until q.minBitrate) return false
                if (q.minDuration > 0 && m.duration in 1 until q.minDuration) return false
            }
            if (q.advanced && !q.expr.matches(normalize(hit.title))) return false
            if (q.category != Category.ALL) {
                val c = categoryOf(hit.title)
                if (c != null && c != q.category) return false
            }
            return true
        }

        private val extensions = mapOf(
            Category.VIDEO to setOf("mkv", "mp4", "avi", "m4v", "mov", "wmv", "webm", "ts", "m2ts", "mpg", "mpeg", "ogm", "divx"),
            Category.AUDIO to setOf("mp3", "flac", "ogg", "opus", "m4a", "aac", "wav", "ape", "wma", "alac"),
            Category.DOCUMENT to setOf("pdf", "epub", "mobi", "azw3", "djvu", "doc", "docx", "odt", "txt", "cbz", "cbr"),
            Category.ARCHIVE to setOf("zip", "rar", "7z", "tar", "gz", "xz", "bz2", "iso"),
            Category.PROGRAM to setOf("exe", "msi", "apk", "dmg", "deb", "rpm", "appimage"),
            Category.IMAGE to setOf("jpg", "jpeg", "png", "gif", "webp", "tif", "tiff", "bmp"),
        )

        /** Category from the file extension, or null when the title carries none (e.g. a torrent name). */
        fun categoryOf(title: String): Category? {
            val ext = title.substringAfterLast('.', "").lowercase()
            if (ext.isEmpty() || ext.length > 9) return null
            return extensions.entries.firstOrNull { ext in it.value }?.key
        }
    }
}

internal class Merger(
    private val query: SearchQuery,
    private val maxHits: Int,
    private val inspector: HitInspector? = null,
    private val hideFakes: Boolean = false,
) {
    private val groups = LinkedHashMap<String, MutableList<SearchHit>>()
    /** Merged result per group, rebuilt only when the group changed. */
    private val merged = HashMap<String, MergedHit>()
    private val relevanceCache = HashMap<String, Double>()

    /** True when the results changed. */
    fun add(hit: SearchHit): Boolean {
        val key = hit.id?.key ?: ("link:" + hit.link)
        val list = groups[key]
        if (list == null) {
            if (groups.size >= maxHits) return false
            groups[key] = mutableListOf(hit)
        } else if (list.none { it.origin == hit.origin && it.link == hit.link }) {
            list += hit
        } else return false
        merged.remove(key)
        return true
    }

    fun sorted(): List<MergedHit> = groups.map { (key, list) -> merged.getOrPut(key) { build(key, list) } }
        .filter { !hideFakes || (HitMark.FAKE !in it.check.marks && HitMark.SUSPECT !in it.check.marks) }
        .sortedByDescending { it.score }

    private fun rel(title: String) = relevanceCache.getOrPut(title) { relevance(title) }

    private fun build(key: String, list: List<SearchHit>): MergedHit = run {
        // Catalogues describe the same swarm: take the best report, do not add them up.
        val sources = list.maxOf { it.sources }
        val complete = list.maxOf { it.completeSources }
        val title = list.maxBy { rel(it.title) }.title
        val check = FakeCheck.inspect(list) + (runCatching { inspector?.inspect(list) }.getOrNull() ?: HitCheck())
        val metas = list.mapNotNull { it.meta }
        val meta = if (metas.isEmpty()) null else FileMeta(
            codec = metas.firstNotNullOfOrNull { it.codec?.takeIf { c -> c.isNotBlank() } },
            duration = metas.maxOf { it.duration },
            bitrate = metas.maxOf { it.bitrate },
            rating = metas.maxOf { it.rating },
            aich = metas.firstNotNullOfOrNull { it.aich },
        )
        val fake = HitMark.FAKE in check.marks || HitMark.SUSPECT in check.marks
        MergedHit(
            key = key,
            title = title,
            size = list.maxOf { it.size },
            links = list.toList(),
            networks = list.mapTo(linkedSetOf()) { it.network },
            origins = list.mapTo(linkedSetOf()) { it.origin },
            sources = sources,
            completeSources = complete,
            // fakes sink to the bottom, as eMule's « faux connu » colour warns
            score = rel(title) * 10 + ln(1.0 + sources) + 0.5 * ln(1.0 + complete) + 0.3 * list.size - (if (fake) 100 else 0),
            check = check,
            meta = meta,
        )
    }

    /** Share of the query terms present in [title], from 0 to 1. */
    fun relevance(title: String): Double {
        if (query.terms.isEmpty()) return 0.0
        val words = normalize(title).split(' ').toSet()
        val found = query.terms.count { t -> t in words || words.any { it.startsWith(t) } }
        return found.toDouble() / query.terms.size
    }
}
