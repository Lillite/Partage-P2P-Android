package fr.lillite.partage.search.crossseed

import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.SearchSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withTimeoutOrNull

/**
 * LF-16: the search behind a cross-seed. Each BitTorrent source (Torznab indexers, built-in search)
 * is asked once, one after the other so that no site gets a burst, for the first page only; a source
 * that fails or takes too long is skipped. Only results with a link the engine can fetch are kept
 * (.torrent address or magnet); the files themselves are compared later, exactly.
 */
object CrossSeedSources {
    /** Results read per source at most. */
    const val PER_SOURCE = 50

    /** Time a source gets to answer. */
    const val SOURCE_MS = 30_000L

    suspend fun find(sources: List<SearchSource>, text: String, perSource: Int = PER_SOURCE, sourceMs: Long = SOURCE_MS): List<SearchHit> {
        if (text.isBlank()) return emptyList()
        val query = SearchQuery(text)
        val out = ArrayList<SearchHit>()
        val silent = ArrayList<String>()
        val asked = sources.filter { it.network == NetworkId.BITTORRENT }
        for (s in asked) {
            val hits = try {
                withTimeoutOrNull(sourceMs) { s.search(query).take(perSource).toList() }.orEmpty()
            } catch (e: CancellationException) {
                throw e
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                // one source down never stops the others (account to fill, site away)
                silent += "${s.name} (${fr.lillite.partage.core.Journal.redact(e.message ?: e.javaClass.simpleName).take(80)})"
                emptyList()
            }
            out += hits.filter { fetchable(it.link) && it.size > 0 }
        }
        // DG-59: one line for the whole search, not one with its stack per source
        if (silent.isNotEmpty()) fr.lillite.partage.core.Journal.w("CrossSeed", "${silent.size} source(s) sur ${asked.size} sans réponse pour le cross-seed : ${silent.joinToString()}")
        return out.distinctBy { it.link }
    }

    /** A link the engine knows how to turn into a .torrent. */
    fun fetchable(link: String): Boolean {
        val l = link.trim().lowercase()
        return l.startsWith("magnet:?") || l.startsWith("https://") || l.startsWith("http://")
    }
}
