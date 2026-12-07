package fr.lillite.partage.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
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
) {
    fun run(query: SearchQuery): Flow<SearchSnapshot> = callbackFlow {
        val lock = Mutex()
        val merger = Merger(query, maxHits)
        val states = sources.associate { it.name to (SourceState.Running as SourceState) }.toMutableMap()

        suspend fun publish() = send(SearchSnapshot(query, merger.sorted(), states.toMap()))

        publish()
        if (sources.isEmpty()) close()
        var remaining = sources.size
        for (source in sources) launch {
            var count = 0
            val end: SourceState = try {
                withTimeout(timeoutMillis) {
                    source.search(query).collect { hit ->
                        if (!matchesFilters(hit, query)) return@collect
                        count++
                        lock.withLock { merger.add(hit); publish() }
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
            lock.withLock {
                states[source.name] = end
                publish()
                if (--remaining == 0) close()
            }
        }
        awaitClose()
    }.conflate()

    companion object {
        fun matchesFilters(hit: SearchHit, q: SearchQuery): Boolean {
            if (q.minSize != null && hit.size in 1 until q.minSize) return false
            if (q.maxSize != null && hit.size > q.maxSize) return false
            if (q.extension != null && !hit.title.endsWith("." + q.extension.trimStart('.'), ignoreCase = true)) return false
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

internal class Merger(private val query: SearchQuery, private val maxHits: Int) {
    private val groups = LinkedHashMap<String, MutableList<SearchHit>>()

    fun add(hit: SearchHit) {
        val key = hit.id?.key ?: ("link:" + hit.link)
        val list = groups[key]
        if (list == null) {
            if (groups.size >= maxHits) return
            groups[key] = mutableListOf(hit)
        } else if (list.none { it.origin == hit.origin && it.link == hit.link }) {
            list += hit
        }
    }

    fun sorted(): List<MergedHit> = groups.map { (key, list) ->
        // Catalogues describe the same swarm: take the best report, do not add them up.
        val sources = list.maxOf { it.sources }
        val complete = list.maxOf { it.completeSources }
        val title = list.maxBy { relevance(it.title) }.title
        MergedHit(
            key = key,
            title = title,
            size = list.maxOf { it.size },
            links = list.toList(),
            networks = list.mapTo(linkedSetOf()) { it.network },
            origins = list.mapTo(linkedSetOf()) { it.origin },
            sources = sources,
            completeSources = complete,
            score = relevance(title) * 10 + ln(1.0 + sources) + 0.5 * ln(1.0 + complete) + 0.3 * list.size,
        )
    }.sortedByDescending { it.score }

    /** Share of the query terms present in [title], from 0 to 1. */
    fun relevance(title: String): Double {
        if (query.terms.isEmpty()) return 0.0
        val words = normalize(title).split(' ').toSet()
        val found = query.terms.count { t -> t in words || words.any { it.startsWith(t) } }
        return found.toDouble() / query.terms.size
    }
}
