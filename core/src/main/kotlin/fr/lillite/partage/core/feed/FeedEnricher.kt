package fr.lillite.partage.core.feed

import fr.lillite.partage.core.CountPace
import fr.lillite.partage.core.Counted
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.SourceCounter
import fr.lillite.partage.core.SourceCounting
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * RS-43: one pass over the Flux. [counter] is the search's counter (null when the counting is off
 * or not allowed now), [metadata] the BEP 9 reading (null when off); [known] gives what the phone
 * already knows of a hash (the local DHT index), asked before any peer; [privateHash] says a hash
 * is one of the user's private torrents. Every round goes through [pace], shared with the search,
 * which goes first: a pass stops its counting when a search counts and goes on at the next pass.
 */
class FeedEnricher(
    private val store: FeedStore,
    private val counter: () -> SourceCounter?,
    private val metadata: () -> (suspend (hash: String, magnet: String) -> FeedMeta?)?,
    private val privateSources: () -> Set<String>,
    private val privateHash: (String) -> Boolean = { false },
    private val known: (String) -> FeedMeta? = { null },
    private val pace: CountPace = SourceCounting.pace,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * What one pass did, for the journal and the tests. [yielded]: its counting stopped for a
     * search, the rest waits for the next pass.
     */
    data class Pass(
        val counted: Int = 0,
        val withSources: Int = 0,
        val fetched: Int = 0,
        val gotMeta: Int = 0,
        val fromIndex: Int = 0,
        val yielded: Boolean = false,
    )

    /**
     * Runs one pass; [visible] are the keys of the list on screen, first shown first. The metadata
     * comes first: a magnet whose metadata shows the private flag is marked before any counting.
     */
    suspend fun pass(visible: List<String> = emptyList()): Pass {
        val shown = visible.take(FeedEnrich.VISIBLE)
        val fetch = metadata()
        val m = metaPass(shown, fetch)
        val p = countPass(shown, metaFirst = fetch != null).copy(fetched = m.fetched, gotMeta = m.gotMeta, fromIndex = m.fromIndex)
        if (p.counted > 0 || p.fetched > 0 || p.fromIndex > 0) {
            Journal.d(
                "Flux",
                "Entrées enrichies : ${p.withSources} sur ${p.counted} comptées, ${p.gotMeta} sur ${p.fetched} métadonnées lues, ${p.fromIndex} par l'index" +
                    if (p.yielded) " (comptage laissé à la recherche, repris à la passe suivante)" else "",
            )
        }
        return p
    }

    private suspend fun countPass(visible: List<String>, metaFirst: Boolean): Pass {
        val c = counter() ?: return Pass()
        val now = clock()
        val todo = FeedEnrich.toCountOrdered(ordered(visible, now - FeedEnrich.COUNT_RECENT_MS), privateSources(), now, visible, metaFirst = metaFirst)
            .filterNot { privateHash(it.first) }
        var counted = 0
        var withSources = 0
        for (batch in todo.chunked(SourceCounting.BATCH)) {
            val hashes = batch.map { it.first }
            // a search counts: it goes first, the rest of the Flux waits for the next pass
            val found = ask(c, hashes) ?: return Pass(counted = counted, withSources = withSources, yielded = true)
            counted += batch.size
            // nothing answered (no tracker reached, counting refused, a failure): not stamped, asked again next pass
            if (found.isNotEmpty()) {
                stamp(batch, found)
                withSources += hashes.count { h -> found[h]?.let { it.seeds > 0 || it.peers > 0 } == true }
            }
        }
        return Pass(counted = counted, withSources = withSources)
    }

    /**
     * PF-E7: the entries on screen in the order of [visible], then those received since [since], the
     * newest first: the order [FeedEnrich.toCount] sorts them in, read by pages from the Flux.
     */
    private fun ordered(visible: List<String>, since: Long): Sequence<FeedItem> {
        val shown = visible.toHashSet()
        val first = visible.distinct().asSequence().mapNotNull { store.get(it) }
        return first + store.newest(since).filter { it.key !in shown }
    }

    /** One background round of the shared pace: null when it stepped aside for a search, empty when it failed (logged). */
    private suspend fun ask(c: SourceCounter, hashes: List<String>): Map<String, Counted>? {
        @Suppress("TooGenericExceptionCaught")
        return try {
            pace.background { c.count(hashes) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Journal.d("Flux", "Comptage des sources sans succès · ${e.message ?: e.javaClass.simpleName}")
            emptyMap()
        }
    }

    /** Writes a round's answers; checked again at write time: a private place may have given the same hash meanwhile. */
    private fun stamp(batch: List<Pair<String, FeedItem>>, found: Map<String, Counted>) {
        val now = clock()
        val byKey = batch.associate { (hex, i) -> i.key to hex }
        val shut = privateSources()
        store.change(byKey.keys) { i ->
            if (FeedEnrich.countable(i, shut) == null) i else FeedFacts.withCount(i, found[byKey.getValue(i.key)], now)
        }
    }

    private suspend fun metaPass(visible: List<String>, fetch: (suspend (String, String) -> FeedMeta?)?): Pass {
        val now = clock()
        val todo = FeedEnrich.toFetchOrdered(ordered(visible, now - FeedEnrich.META_RECENT_MS), privateSources(), now, visible)
            .filterNot { privateHash(it.first) }
        if (todo.isEmpty()) return Pass()
        // the local index first: a torrent our DHT node already read needs no peer
        val local = todo.mapNotNull { (hex, i) -> known(hex)?.takeIf { it.files > 0 || it.isPrivate }?.let { Triple(hex, i, it) } }
        local.forEach { (_, i, m) -> apply(i.key, m) }
        val fromIndex = local.mapTo(HashSet()) { it.first }
        val rest = todo.filter { (hex, _) -> hex !in fromIndex }
        if (fetch == null) return Pass(fromIndex = local.size)
        val gate = Semaphore(FeedEnrich.META_AT_ONCE)
        val got = coroutineScope {
            rest.map { (hex, i) ->
                async {
                    gate.withPermit {
                        @Suppress("TooGenericExceptionCaught")
                        val m = try {
                            fetch(hex, i.magnet.orEmpty())
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                        apply(i.key, m)
                        m != null && !m.isPrivate
                    }
                }
            }.awaitAll()
        }
        return Pass(fetched = rest.size, gotMeta = got.count { it }, fromIndex = local.size)
    }

    private fun apply(key: String, m: FeedMeta?) {
        val now = clock()
        val shut = privateSources()
        store.change(listOf(key)) { i -> if (FeedEnrich.countable(i, shut) == null) i.copy(metaTriedAt = now) else FeedFacts.withMeta(i, m, now) }
    }
}
