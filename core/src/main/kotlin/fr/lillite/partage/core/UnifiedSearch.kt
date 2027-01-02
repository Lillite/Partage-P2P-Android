package fr.lillite.partage.core

import fr.lillite.partage.core.i18n.Texts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.ln

sealed interface SourceState {
    data object Running : SourceState
    /**
     * Fetching a further page, or the results for another title of the work; [hits] were given so
     * far. [title] of [titles]: which title of the work is being asked (OE-8; 0 when not by titles).
     */
    data class Fetching(val hits: Int, val title: Int = 0, val titles: Int = 0) : SourceState
    /**
     * [more]: the source can give further pages, fetched when the screen gets near the end of the
     * list. [note]: why it stopped early (a later page timed out or failed).
     */
    data class Done(val hits: Int, val more: Boolean = false, val note: String? = null) : SourceState
    /** [verifyUrl]: the site wants a check done by hand (Cloudflare, captcha, login) at this address; [pageOnly]: nothing failed, the user reads the results there (RS-218). */
    data class Failed(val message: String, val verifyUrl: String? = null, val settingsFor: String? = null, val pageOnly: Boolean = false) : SourceState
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
    /** RS-15: the sources of each swarm (BitTorrent, eMule) when the file was proven on both; empty otherwise. */
    val sourcesBySwarm: Map<NetworkId, Int> = emptyMap(),
    /** RS-16: the other network's result that may be this file (same size, close name), never merged. */
    val maybeAlso: MaybeAlso? = null,
) {
    /**
     * The link to download first: the one with the most sources. A counted report (RS-26, RS-27)
     * gives its sources to the result, never its link: a site's own link (a private one too) wins.
     */
    val best: SearchHit get() = links.filterNot { it.counted }.maxByOrNull { it.sources } ?: links.maxBy { it.sources }

    /** The newest publication date a source gave for this file, if any (CF-37). */
    val published: Long? get() = links.mapNotNull { it.published }.maxOrNull()
}

data class SearchSnapshot(
    val query: SearchQuery,
    val hits: List<MergedHit>,
    val sources: Map<String, SourceState>,
    /** The per-search safety cap was reached: further pages are not fetched. */
    val capped: Boolean = false,
    /** RS-192: the last round of « Chercher encore plus »; null before the first. */
    val further: FurtherState? = null,
    /** RS-191: results this search may hold for now. */
    val limit: Int = UnifiedSearch.MAX_HITS,
) {
    val finished: Boolean get() = sources.values.none { it == SourceState.Running || it is SourceState.Fetching }
    /** Some source still has pages that were not fetched yet. */
    val hasMore: Boolean get() = !capped && sources.values.any { it is SourceState.Done && it.more }
}

/**
 * Sends one query to every source at once and merges the answers as they come.
 * A slow or failing source never blocks the others.
 *
 * With a [demand][run] (how many results the screen wants available), sources that have further
 * pages ([PagedSearchSource]) are asked for the next one whenever the list falls short of it, until
 * every source is exhausted or [maxHits] is reached: the list grows as the user moves through it,
 * instead of everything being loaded at once. Results that arrive for a later demand go after
 * those already shown, so the pages already seen do not reshuffle.
 */
class UnifiedSearch(
    private val sources: List<SearchSource>,
    private val timeoutMillis: Long = 45_000,
    /**
     * Safety cap per search (merged results). About 1 KB each, links included: 15 000 is around
     * 15 MB per tab, eight tabs fit comfortably even on a small phone.
     */
    private val maxHits: Int = MAX_HITS,
    /** Longest wait for one later page of one source. */
    private val pageTimeoutMillis: Long = 45_000,
    /** Snapshots are sent at most this often: the screen redraws a few times a second, not once per hit. */
    private val publishEveryMillis: Long = 300,
    /** What the app knows about a file (shared, downloaded, known fake); the fake heuristics are always on. */
    private val inspector: HitInspector? = null,
    /** Results whose name holds one of these words are dropped (ED-25). */
    private val blockedWords: List<String> = emptyList(),
    /** Results marked fake or suspect are dropped instead of shown in red. */
    private val hideFakes: Boolean = false,
    /**
     * Titles of a work sent to a site with an account (OE-45), the main one included: the user's
     * setting, kept between 1 and [SearchSource.CAREFUL_TITLES_MAX].
     */
    carefulTitles: Int = SearchSource.CAREFUL_TITLES,
    /**
     * PF-I5: at most this many sources asked for their first page at once (0 = all of them). The
     * processor limit lowers it while the phone is hot; every source is still asked, in turn.
     */
    private val parallel: Int = 0,
    /** RS-26, RS-27: counts the sources of the public results that came without any; null: never. */
    private val counter: SourceCounter? = null,
    /**
     * RS-26, RS-27: sources whose hashes are never counted, besides those that say so themselves
     * (the sites reached over I2P: counting from the phone's address would tell what is looked at there).
     */
    private val notCountable: Set<String> = emptySet(),
    /** RS-191: whether the phone has memory left for a list longer than [maxHits]. */
    private val memoryRoom: () -> Boolean = FurtherRounds::memoryRoom,
) {
    private val carefulTitles = carefulTitles.coerceIn(1, SearchSource.CAREFUL_TITLES_MAX)

    /**
     * Runs [query]. Without [demand], each source gives its first page and the flow completes. With
     * one, the flow stays open while some source has more pages, and fetches them as [demand] rises.
     *
     * With [live], the search stays alive: each source that answered is asked again every
     * [SearchSource.liveEveryMillis] times the value of [live] (1 on Wi-Fi, more on mobile data), and
     * whatever it did not give before goes into the list in its place. 0 pauses it (screen closed).
     *
     * With [further] (RS-183), the search stays open too: each [SearchFurther.ask] sends the sources
     * further than they went by themselves.
     */
    fun run(
        query: SearchQuery,
        demand: StateFlow<Int>? = null,
        live: StateFlow<Int>? = null,
        further: SearchFurther? = null,
    ): Flow<SearchSnapshot> = callbackFlow {
        val lock = Mutex()
        val merger = Merger(query, maxHits, inspector, hideFakes)
        val blocked = blockedWords.map { normalize(it) }.filter { it.isNotEmpty() }
        val states = sources.associate { it.name to (SourceState.Running as SourceState) }.toMutableMap()
        /** Merged results so far, for the sources waiting on the demand. */
        val have = MutableStateFlow(0)
        var epochDemand = demand?.value ?: 0

        var dirty = false
        // PF-C16: the wait before the next snapshot, longer while the list costs much to order; read by
        // the ticker outside the lock, written under it. It follows the cost of the last real ordering:
        // a snapshot that reuses the list (a source's state alone) does not bring the fast pace back
        val pace = java.util.concurrent.atomic.AtomicLong(publishEveryMillis)
        var rounds: FurtherRounds? = null
        suspend fun publish() {
            dirty = false
            val hits = merger.sorted()
            // RS-191: a list past the usual limit takes longer to order: its snapshots come further apart
            pace.set(maxOf(publishPace(publishEveryMillis, merger.orderingMillis), if (hits.size > MAX_HITS) merger.orderingMillis * 3 else 0))
            send(SearchSnapshot(query, hits, states.toMap(), capped = merger.full, further = rounds?.shown(hits.size), limit = merger.maxHits))
        }

        publish()
        if (sources.isEmpty()) close()
        // RS-26, RS-27: hashes waiting to be counted (with the result they belong to), and those asked
        val toCount = LinkedHashMap<String, SearchHit>()
        val counted = HashSet<String>()
        // hashes a private place gave: never counted, whatever public site gives them too
        val keptPrivate = HashSet<String>()
        // wakes the counting: a hash queued, a source done
        val wake = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
        val counting = counter.takeIf { it != null && SourceCounting.worthCounting(sources, notCountable) }
        // the BitTorrent sources that keep their hashes private, still answering: nothing is sent before they have
        // (a hash they give is then known as private); a live search's later answers are best effort
        var privateAnswering = sources.count { it.network == NetworkId.BITTORRENT && (!it.countable || it.name in notCountable) }
        val ticker = launch {
            while (true) {
                kotlinx.coroutines.delay(pace.get())
                lock.withLock { if (dirty) publish() }
            }
        }
        var remaining = sources.size
        if (counting != null) {
            // the counting ends after the sources (and their pages), with nothing left to count;
            // a live search keeps it (its new results are counted too) until the screen closes it
            remaining++
            val queue = CountQueue(lock, toCount, counted, keptPrivate, wake, { privateAnswering > 0 }) { remaining <= 1 && live == null && further == null }
            launch {
                countSources(counting, queue, merger) { found -> if (found) dirty = true }
                lock.withLock {
                    // the last counted sources are shown before the search ends
                    if (dirty) publish()
                    if (--remaining == 0 && live == null && further == null) { ticker.cancel(); close() }
                }
            }
        }
        val gate = if (parallel in 1 until sources.size) kotlinx.coroutines.sync.Semaphore(parallel) else null
        Journal.i("Recherche", "${Journal.hidden(query.text)} (${query.category}) sur ${sources.size} sources" + (gate?.let { ", $parallel à la fois (processeur limité)" } ?: ""))
        val t0 = System.currentTimeMillis()
        val asked = further?.asked ?: MutableStateFlow(0)
        if (further != null) rounds = FurtherRounds(further, query, merger, lock, states, gate, pageTimeoutMillis, memoryRoom, { dirty = true }) { publish() }
            .also { r -> sources.mapTo(r.tracks) { SourceTrack(it) } }
        for ((index, source) in sources.withIndex()) launch {
            var count = 0
            val track = rounds?.tracks?.get(index)
            val countableHere = source.countable && source.name !in notCountable

            // catalogues that only take words get the text without operators
            // (a query of exclusions only has no words left: it is sent as typed, the filters still apply;
            // emptied, it made SearchQuery refuse it and the app crash, seen by the monkey, seed 420)
            fun forSource(x: SearchQuery) =
                if (x.advanced && source.network == NetworkId.BITTORRENT && x.plainText.isNotBlank()) x.copy(text = x.plainText) else x
            val q = forSource(query)
            // OE-2, OE-7: the other titles of the work, asked after the main one, within this source's budget
            val budget = if (source.withAccount) carefulTitles else source.maxTitles
            val others = query.variantQueries(maxOf(0, budget - 1))
            val titles = 1 + others.size
            val pager = if (demand != null) (source as? PagedSearchSource)?.pager(q) else null
            var more = false
            fun keep(hit: SearchHit, by: SearchQuery): Boolean {
                if (!matchesFilters(hit, by)) return false
                if (blocked.isNotEmpty()) {
                    val n = normalize(hit.title)
                    if (blocked.any { n.contains(it) }) return false
                }
                return true
            }

            // OE-5: each result is checked against the search that found it
            fun acceptFor(by: SearchQuery, strict: Boolean = false): suspend (SearchHit) -> Unit = accept@{ hit ->
                // a private hash is known as such even when the filters hide its result
                val kept = if (counting != null) SourceCounting.keptPrivate(hit, source, countableHere) else null
                if (kept != null) lock.withLock { keptPrivate += kept }
                if (!keep(hit, by) || (strict && !FurtherWords.matches(query, hit.title))) return@accept
                val hex = if (counting != null) SourceCounting.countable(hit, source, countableHere) else null
                lock.withLock {
                    val had = merger.size
                    val added = merger.add(hit, private = source.withAccount, shy = !countableHere)
                    if (track != null && merger.size > had) track.gained++
                    // RS-147: a copy naming one more server is not one more result of this source
                    if (!merger.copy) count++
                    if (added) { dirty = true; have.value = merger.size }
                    if (added && hex != null) queueCount(hex, hit, toCount, counted, keptPrivate, wake)
                }
            }
            val accept = acceptFor(query)
            track?.ready(::forSource, ::acceptFor) { count }
            var fresh = 0
            // Files published since: in their place by relevance, not after the pages already loaded.
            val acceptLive: suspend (SearchHit) -> Unit = accept@{ hit ->
                val kept = if (counting != null) SourceCounting.keptPrivate(hit, source, countableHere) else null
                if (kept != null) lock.withLock { keptPrivate += kept }
                if (!keep(hit, query)) return@accept
                val hex = if (counting != null) SourceCounting.countable(hit, source, countableHere) else null
                lock.withLock {
                    val added = merger.add(hit, live = true, private = source.withAccount, shy = !countableHere)
                    if (added && !merger.copy) fresh++
                    if (added) { dirty = true; have.value = merger.size }
                    if (added && hex != null) queueCount(hex, hit, toCount, counted, keptPrivate, wake)
                }
            }
            // the wait for a turn (processor limited) is not counted in the source's own time limit
            gate?.acquire()
            // its own time, from its turn (the wait for a turn would make a fast source look slow)
            val since = if (gate != null) System.currentTimeMillis() else t0
            val first: SourceState = try {
                withTimeout(timeoutMillis) {
                    if (pager != null) more = pager.next(accept)
                    else source.search(q).collect { accept(it) }
                }
                SourceState.Done(count, more)
            } catch (_: TimeoutCancellationException) {
                SourceState.TimedOut
            } catch (e: CancellationException) {
                throw e
            } catch (e: NeedsVerification) {
                SourceState.Failed(e.message ?: Texts.get("unified.checkNeeded"), e.url, pageOnly = e.pageOnly)
            } catch (e: NeedsSettings) {
                SourceState.Failed(e.message ?: Texts.get("unified.settingsNeeded"), settingsFor = e.site)
            } catch (e: Exception) {
                SourceState.Failed(e.message ?: e.javaClass.simpleName)
            } finally {
                gate?.release()
            }
            val ms = System.currentTimeMillis() - since
            when (first) {
                is SourceState.Failed -> Journal.w("Recherche", "${source.name} : échec en $ms ms · ${first.message}")
                SourceState.TimedOut -> Journal.w("Recherche", "${source.name} : délai dépassé ($count résultats reçus)")
                else -> Journal.i("Recherche", "${source.name} : $count résultats en $ms ms")
            }
            var end = first
            // OE-6: the sources with further pages, main title first, then the other titles in turn
            val pagers = ArrayDeque<Pair<SearchPager, suspend (SearchHit) -> Unit>>()
            if (more && pager != null) pagers.addLast(pager to accept)
            if (first is SourceState.Done && others.isNotEmpty()) {
                lock.withLock { states[source.name] = SourceState.Fetching(count, 2, titles); publish() }
            } else {
                lock.withLock { states[source.name] = end; publish() }
            }
            val every = source.liveEveryMillis
            // RS-184: a source that failed may answer a later push, and is refreshed from then on
            val mayLive = first is SourceState.Done || track != null
            if (live != null && every != null && mayLive) launch {
                if (first !is SourceState.Done) track?.recovered?.await()
                var last = System.currentTimeMillis()
                while (true) {
                    val factor = live.first { it > 0 }
                    val wait = last + every * factor - System.currentTimeMillis()
                    // short naps, so that a pause (screen closed) or a change of network is seen
                    if (wait > 0) { kotlinx.coroutines.delay(minOf(wait, 15_000L)); continue }
                    last = System.currentTimeMillis()
                    val before = fresh
                    try {
                        withTimeout(timeoutMillis) {
                            val again = (source as? PagedSearchSource)?.pager(q)
                            if (again != null) again.next(acceptLive) else source.search(q).collect { acceptLive(it) }
                        }
                    } catch (e: CancellationException) {
                        if (e !is TimeoutCancellationException) throw e
                    } catch (e: Exception) {
                        Journal.d("Recherche", "${source.name} : relance en direct sans succès · ${e.message}")
                    }
                    if (fresh > before) Journal.i("Recherche", "${source.name} : ${fresh - before} nouveaux en direct")
                }
            }
            // OE-2: the other titles of the work, one after the other on this source (never two at once),
            // only when it answered the main title (a site down or asking for a check would only fail again).
            // A title that fails (check asked, settings, error) stops the others: the site would only refuse again.
            var stop = false
            var titlesAsked = 0
            if (first is SourceState.Done) for ((i, other) in others.withIndex()) {
                // OE-45: a site with an account gets the next title only when the ones before found nothing
                val carefulDone = source.withAccount && count > 0
                if (stop || carefulDone || lock.withLock { merger.full }) break
                titlesAsked = i + 1
                lock.withLock { states[source.name] = SourceState.Fetching(count, i + 2, titles); publish() }
                kotlinx.coroutines.delay(if (source.withAccount) SearchSource.CAREFUL_GAP_MS else SearchSource.TITLE_GAP_MS)
                val vq = forSource(other)
                val before = count
                val failed = try {
                    withTimeout(timeoutMillis) {
                        val p = if (demand != null) (source as? PagedSearchSource)?.pager(vq) else null
                        val take = acceptFor(other)
                        if (p == null) {
                            source.search(vq).collect { take(it) }
                        } else if (p.next(take) && source.variantPages) {
                            pagers.addLast(p to take)
                        }
                        Unit
                    }
                    Journal.d("Recherche", "${source.name} : titre ${i + 2}/$titles ${Journal.hidden(other.text)}, ${count - before} résultats")
                    false
                } catch (e: CancellationException) {
                    if (e !is TimeoutCancellationException) throw e
                    Journal.d("Recherche", "${source.name} : titre ${i + 2}/$titles ${Journal.hidden(other.text)}, délai dépassé")
                    false
                } catch (e: Exception) {
                    Journal.d("Recherche", "${source.name} : titre ${i + 2}/$titles ${Journal.hidden(other.text)}, ${e.message ?: e.javaClass.simpleName}")
                    true
                }
                end = SourceState.Done(count, pagers.isNotEmpty())
                stop = failed
            }
            if (first is SourceState.Done && others.isNotEmpty()) lock.withLock { states[source.name] = end; publish() }
            // Further pages, one at a time, whenever the list is shorter than what the screen wants.
            var page = 1
            var note: String? = null
            while (pagers.isNotEmpty() && demand != null) {
                combine(demand, have, asked) { d, h, a -> d > h || merger.full || a > 0 }.first { it }
                // RS-183: « Chercher encore plus » reads the pages left itself
                if (asked.value > 0 || lock.withLock { merger.full }) { end = SourceState.Done(count, more = false); break }
                lock.withLock {
                    // one new « wave » per rise of the demand: its results go after those already shown
                    val d = demand.value
                    if (d > epochDemand) { epochDemand = d; merger.epoch++ }
                    states[source.name] = SourceState.Fetching(count)
                    publish()
                }
                page++
                val current = pagers.removeFirst()
                try {
                    if (withTimeout(pageTimeoutMillis) { current.first.next(if (track != null) FurtherRounds.whole(current.second) else current.second) }) pagers.addLast(current)
                    else if ((current.first as? ExtendablePager)?.canExtend == true) track?.pending?.addLast(Resume(current.first, current.second))
                    note = null
                } catch (_: TimeoutCancellationException) {
                    // RS-185: kept, for « Chercher encore plus » to ask this page again
                    track?.pending?.addLast(Resume(current.first, current.second))
                    note = Texts.get("unified.pageTimeout", page)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    track?.pending?.addLast(Resume(current.first, current.second))
                    note = "page $page : " + (e.message ?: e.javaClass.simpleName)
                }
                end = SourceState.Done(count, pagers.isNotEmpty(), if (pagers.isEmpty()) note else null)
                if (end is SourceState.Done && end.note != null) Journal.w("Recherche", "${source.name} : ${end.note}")
                else Journal.d("Recherche", "${source.name} : page $page, $count résultats")
                lock.withLock { states[source.name] = end; publish() }
            }
            if (track != null) {
                pagers.forEach { (p, take) -> track.pending.addLast(Resume(p, take)) }
                track.asked += TitleVariants.key(query.text)
                others.take(titlesAsked).forEach { track.asked += TitleVariants.key(it.text) }
                track.failed = first !is SourceState.Done
                track.lastAsked = FurtherRounds.now()
            }
            lock.withLock {
                states[source.name] = end
                publish()
                // a live search stays open (the screen closes it); otherwise done when all sources are
                if (source.network == NetworkId.BITTORRENT && !countableHere) privateAnswering--
                if (--remaining == 0 && live == null && further == null) { ticker.cancel(); close() }
                wake.trySend(Unit)
            }
            track?.mainDone?.complete(Unit)
        }
        rounds?.let { r -> launch { r.run() } }
        awaitClose()
    }.conflate().flowOn(kotlinx.coroutines.Dispatchers.Default) // merging and sorting never run on the screen's thread

    /** RS-26, RS-27: what the counting shares with the search, all read under [lock]. */
    private class CountQueue(
        val lock: Mutex,
        val toCount: LinkedHashMap<String, SearchHit>,
        val counted: HashSet<String>,
        val keptPrivate: HashSet<String>,
        val wake: kotlinx.coroutines.channels.Channel<Unit>,
        /** A source that keeps its hashes private has not answered yet: nothing is sent meanwhile. */
        val privateAnswering: () -> Boolean,
        /** Every source has answered and the search is not live: nothing more will come. */
        val sourcesDone: () -> Boolean,
    )

    /** Queues [hex] for counting (under the lock), within the per-search limit. */
    private fun queueCount(
        hex: String,
        hit: SearchHit,
        toCount: LinkedHashMap<String, SearchHit>,
        counted: HashSet<String>,
        keptPrivate: HashSet<String>,
        wake: kotlinx.coroutines.channels.Channel<Unit>,
    ) {
        if (hex in counted || hex in keptPrivate || toCount.size + counted.size >= SourceCounting.MAX_PER_SEARCH) return
        if (toCount.putIfAbsent(hex, hit) == null) wake.trySend(Unit)
    }

    /**
     * RS-26, RS-27: counts the waiting hashes, [SourceCounting.BATCH] at a time, and adds what is
     * found as one more report of each result. A round waits up to [SourceCounting.ROUND_MS] for a
     * page to arrive whole; with nothing waiting, it sleeps until a hash or the end of a source wakes
     * it. Once the sources are done it goes on [SourceCounting.AFTER_END_MS] at most. A hash a
     * private place gave is skipped, even queued before; a failed round is logged and not retried.
     */
    private suspend fun countSources(counter: SourceCounter, q: CountQueue, merger: Merger, changed: (Boolean) -> Unit) {
        var endBy = Long.MAX_VALUE
        var over = false
        while (!over) {
            val (waiting, done) = q.lock.withLock { (if (q.privateAnswering()) 0 else q.toCount.size) to q.sourcesDone() }
            if (done && endBy == Long.MAX_VALUE) endBy = System.currentTimeMillis() + SourceCounting.AFTER_END_MS
            over = (waiting == 0 && done) || System.currentTimeMillis() > endBy
            when {
                over -> Unit

                // nothing waiting: a hash or the end of a source wakes the counting
                waiting == 0 -> q.wake.receive()

                else -> {
                    // the rest of the page, unless the sources are done
                    if (waiting < SourceCounting.BATCH && !done) waitForPage(q)
                    val batch = takeBatch(q)
                    if (batch.isNotEmpty()) addCounted(q, merger, batch, countRound(counter, batch.map { it.first }), changed)
                }
            }
        }
    }

    /** Waits up to [SourceCounting.ROUND_MS] for a whole batch, or the end of the sources. */
    private suspend fun waitForPage(q: CountQueue) {
        withTimeoutOrNull(SourceCounting.ROUND_MS) {
            while (q.lock.withLock { q.toCount.size < SourceCounting.BATCH && !q.sourcesDone() }) q.wake.receive()
        }
    }

    /** The next hashes to ask, marked as asked; those a private place gave meanwhile are left out. */
    private suspend fun takeBatch(q: CountQueue): List<Pair<String, SearchHit>> = q.lock.withLock {
        val b = q.toCount.entries.take(SourceCounting.BATCH).map { it.key to it.value }
        b.forEach { (k, _) ->
            q.toCount.remove(k)
            q.counted += k
        }
        b.filter { it.first !in q.keptPrivate }
    }

    /** Adds the sources found as one more report of each result (a hash kept private meanwhile excepted). */
    private suspend fun addCounted(
        q: CountQueue,
        merger: Merger,
        batch: List<Pair<String, SearchHit>>,
        found: Map<String, Counted>,
        changed: (Boolean) -> Unit,
    ) = q.lock.withLock {
        val reports = batch.filter { it.first !in q.keptPrivate }
            .mapNotNull { (hex, hit) -> found[hex]?.takeIf { it.peers > 0 || it.seeds > 0 }?.let { SourceCounting.report(hit, hex, it) } }
        changed(reports.count { merger.add(it, live = true) } > 0)
    }

    /** One round of counting: what the counter found, nothing when it failed (logged). */
    private suspend fun countRound(counter: SourceCounter, hashes: List<String>): Map<String, Counted> {
        val found = try {
            // RS-43: the same pace as the Flux's counting, one round at a time
            SourceCounting.pace.round(background = false) { counter.count(hashes) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Journal.d("Recherche", "Comptage des sources sans succès · ${e.message ?: e.javaClass.simpleName}")
            emptyMap()
        }
        if (found.isNotEmpty()) Journal.d("Recherche", "Sources comptées : ${found.size} sur ${hashes.size}")
        return found
    }

    companion object {
        /** Merged results kept per search at most. */
        const val MAX_HITS = 15_000

        /** RS-191: results one search may reach by « Chercher encore plus », memory allowing. */
        const val MAX_HITS_EVER = 100_000

        /** PF-C16: ordering the list takes at most this share of one processor core (1 in [PACE_FACTOR]). */
        const val PACE_FACTOR = 5L

        /** PF-C16: the slowest pace of the snapshots, however long the list takes to order. */
        const val MAX_PACE_MILLIS = 1_500L

        /**
         * PF-C16: the wait before the next snapshot. [base] while ordering the list is cheap; with
         * thousands of results, ordering them all takes tens of milliseconds, several times a second,
         * on the processor the whole phone shares: the snapshots then come [PACE_FACTOR] times the
         * cost of the last one apart, at most [MAX_PACE_MILLIS]. Every result still comes: they only
         * arrive on screen in fewer, larger steps.
         */
        fun publishPace(base: Long, costMillis: Long): Long = maxOf(base, minOf(MAX_PACE_MILLIS, costMillis * PACE_FACTOR))

        fun matchesFilters(hit: SearchHit, q: SearchQuery): Boolean {
            // Names of child abuse material (bitmagnet's list): never shown, whatever the source.
            if (Classifier.classify(hit.title).banned) return false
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
                // The file's extension first; otherwise what the release name says (type of content).
                val c = categoryOf(hit.title) ?: Classifier.classify(hit.title).kind.category.takeIf { it != Category.ALL }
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

/** What [addedTo] did. */
private enum class Added { NEW, SERVERS, NOTHING }

/**
 * [hit] joins [list] (the results of one file) unless a copy of it (same origin, same link) is there;
 * RS-147: a copy that names an eD2k server the listed one lacks gives it that server.
 */
private fun addedTo(list: MutableList<SearchHit>, hit: SearchHit): Added {
    val i = list.indexOfFirst { it.origin == hit.origin && it.link == hit.link }
    if (i < 0) return Added.NEW.also { list.add(hit) }
    val had = list[i]
    val more = hit.via.filter { it !in had.via }.take(maxOf(0, LIVE_FEED_MAX_VIA - had.via.size))
    if (more.isEmpty()) return Added.NOTHING
    list[i] = had.copy(via = had.via + more)
    return Added.SERVERS
}

/** RS-147: [hit], placed as [placed], is a result already listed given again by an eD2k server (see [Merger.copy]). */
private fun isServerCopy(placed: Added, hit: SearchHit): Boolean = placed == Added.SERVERS || (placed == Added.NOTHING && hit.via.isNotEmpty())

@Suppress("TooManyFunctions") // one list, each function a way in or out of it
internal class Merger(
    private val query: SearchQuery,
    maxHits: Int,
    private val inspector: HitInspector? = null,
    private val hideFakes: Boolean = false,
) {
    private val groups = LinkedHashMap<String, MutableList<SearchHit>>()
    /** Wave in which each group first appeared: later waves are listed after earlier ones. */
    private val waves = HashMap<String, Int>()
    /** Current wave, raised each time the screen asks for more. */
    var epoch = 0
    val size: Int get() = groups.size
    val full: Boolean get() = groups.size >= maxHits
    /** Merged result per group, rebuilt only when the group changed. */
    private val merged = HashMap<String, MergedHit>()
    private val relevanceCache = HashMap<String, Double>()

    /** RS-187: results of sources whose names are told to no other site (personal indexers, I2P sites). */
    private val shyLinks = HashSet<Pair<String, String>>()

    /** RS-191: room for [UnifiedSearch.MAX_HITS] more results, [UnifiedSearch.MAX_HITS_EVER] at most. */
    fun raise() {
        closed = false
        maxHits = maxOf(maxHits, minOf(UnifiedSearch.MAX_HITS_EVER, groups.size + UnifiedSearch.MAX_HITS))
    }

    /** RS-191: results kept at most, for now. */
    var maxHits = maxHits
        private set

    /** RS-191: [close] was called since the last [raise]. */
    var closed = false
        private set

    /** RS-191: no memory left: the list stays as long as it is. */
    fun close() {
        closed = true
        maxHits = groups.size
    }

    /** RS-187: one name per result that a public source gave, [max] of them about, taken all along the list. */
    fun openTitles(max: Int = Int.MAX_VALUE): List<String> = groups.values.filterIndexed { i, _ -> i % (groups.size / max + 1) == 0 }.mapNotNull { list ->
        list.firstOrNull { h -> (h.origin to h.link).let { it !in privateLinks && it !in shyLinks } }?.title
    }

    /** RS-62: the key of a version (its own hash) → the key of the group of its content. */
    private val alias = HashMap<String, String>()

    /**
     * RS-15, RS-16: the private results (origin and link: a site with an account, a private
     * tracker's magnet): never shown inside a fused result, never hinted.
     */
    private val privateLinks = HashSet<Pair<String, String>>()

    /** RS-15: the hashes the public results of each group prove (their ids, what their links carry). */
    private val proofs = HashMap<String, MutableSet<String>>()

    /** RS-15: each fused result with the results it was built from, rebuilt only when one changed. */
    private val fusedCache = HashMap<String, Pair<List<MergedHit>, MergedHit>>()

    /** RS-16: the words of each title, computed once. */
    private val wordsCache = HashMap<String, Set<String>>()

    /**
     * PF-C16: raised at each change of what [sorted] gives. A snapshot sent for a source's state
     * alone (a page, a title, a source done) reuses the last list instead of ordering every result
     * again: with dozens of sources and titles, that was hundreds of full orderings per search.
     */
    private var version = 0L
    private var sortedVersion = -1L
    private var lastSorted: List<MergedHit> = emptyList()

    /**
     * RS-147: the last [add] was a result already listed, given again by an eD2k server (one more
     * server, or the same one again): not a new result of its source. A copy that names no server
     * (the same file given again under another title, OE-3) still counts, as before.
     */
    var copy = false
        private set

    /**
     * True when the results changed. [private]: the result comes from a site with an account; like
     * a magnet naming a private tracker, its group is never fused with the other network's results
     * nor hinted (RS-15, RS-16).
     */
    fun add(hit: SearchHit, live: Boolean = false, private: Boolean = false, shy: Boolean = false): Boolean {
        val own = hit.id?.key
        val group = hit.groupKey
        val joined = noteVersion(own, group)
        val key = group ?: own?.let { alias[it] ?: it } ?: ("link:" + hit.link)
        val list = groups[key]
        copy = false
        if (list == null) {
            if (groups.size >= maxHits) return false
            groups[key] = mutableListOf(hit)
            if (epoch > 0 && !live) waves[key] = epoch
        } else {
            val placed = addedTo(list, hit)
            copy = isServerCopy(placed, hit)
            if (placed == Added.NOTHING) return joined
        }
        if (shy) shyLinks += hit.origin to hit.link
        if (private || SearchProofs.privateMagnet(hit)) {
            privateLinks += hit.origin to hit.link
        } else {
            val mine = proofs.getOrPut(key) { HashSet() }
            own?.let { mine += it }
            mine += SearchProofs.proofKeys(hit)
        }
        merged.remove(key)
        version++
        return true
    }

    /**
     * RS-62: a report of one version (a site giving its own hash) joins the group of its content,
     * before or after the index named that group; true when reports already listed moved.
     */
    private fun noteVersion(own: String?, group: String?): Boolean {
        if (group == null || own == null || own == group) return false
        // the first group named for a version keeps it: a version never ends up in two groups
        return alias.putIfAbsent(own, group) == null && joinGroup(own, group)
    }

    /** RS-62: the reports already listed under [own] move into [group]; true when some did. */
    private fun joinGroup(own: String, group: String): Boolean {
        val earlier = groups[own] ?: return false
        val target = groups[group]
        if (target == null) {
            // the group takes the place of the version's results (same rank, same wave)
            val rebuilt = LinkedHashMap<String, MutableList<SearchHit>>()
            groups.forEach { (k, v) -> if (k == own) rebuilt[group] = v else rebuilt[k] = v }
            groups.clear()
            groups.putAll(rebuilt)
            waves.remove(own)?.let { waves[group] = it }
        } else {
            earlier.filter { e -> target.none { it.origin == e.origin && it.link == e.link } }.forEach { target += it }
            groups.remove(own)
            waves.remove(own)
        }
        merged.remove(own)
        merged.remove(group)
        // RS-15: what the moved results were and proved follows them
        proofs.remove(own)?.let { proofs.getOrPut(group) { HashSet() }.addAll(it) }
        version++
        return true
    }

    /** PF-C16: what the last real ordering of the results took (a list reused costs nothing new). */
    var orderingMillis = 0L
        private set

    /** PF-C16: how many times the results were ordered (not counting the lists reused). */
    var orderings = 0
        private set

    fun sorted(): List<MergedHit> {
        if (version == sortedVersion) return lastSorted
        val t = System.nanoTime()
        lastSorted = ordered()
        orderingMillis = (System.nanoTime() - t) / 1_000_000
        orderings++
        sortedVersion = version
        return lastSorted
    }

    private fun ordered(): List<MergedHit> {
        val built = groups.map { (key, list) -> merged.getOrPut(key) { build(key, list) } }
        val (all, wave) = fuse(built)
        val shown = all.filter { !hideFakes || (HitMark.FAKE !in it.check.marks && HitMark.SUSPECT !in it.check.marks) }
        // RS-16: a hint only, the two results stay apart; never for a result holding a private one
        val noHint = shown.filter { it.links.any { l -> (l.origin to l.link) in privateLinks } }.mapTo(HashSet()) { it.key }
        val hints = CrossHints.hints(shown, noHint) { h -> wordsCache.getOrPut(h.title) { CrossHints.words(h.title) } }
        return shown.map { h -> hints[h.key]?.let { h.copy(maybeAlso = it) } ?: h }
            .sortedWith(compareBy<MergedHit> { wave[it.key] ?: 0 }.thenByDescending { it.score })
    }

    /**
     * RS-15: the results that share a proven hash shown as one, under the key of the first; each
     * result's wave (the earliest of what it was built from). Done when shown, so the groups
     * themselves (RS-62 versions, catalogues) stay as they are. The proofs come from public
     * results only; the private results of a fused group are shown apart, under their own key,
     * never inside the fused one. A group of several versions is not fused (its sources are not one
     * file's).
     */
    private fun fuse(built: List<MergedHit>): Pair<List<MergedHit>, Map<String, Int>> {
        val wave = HashMap<String, Int>()
        val out = ArrayList<MergedHit>(built.size)
        val isPrivate = { l: SearchHit -> (l.origin to l.link) in privateLinks }
        for ((root, list) in components(built)) {
            wave[root] = list.minOf { waves[it.key] ?: 0 }
            if (list.size == 1) {
                out += list[0]
                continue
            }
            fusedHit(root, list) { !isPrivate(it) }?.let { out += it }
            // a private result stays out of the fused one, under its own key
            for (m in list.filter { it.links.any(isPrivate) }) {
                val key = "private:" + m.key
                wave[key] = waves[m.key] ?: 0
                fusedHit(key, listOf(m), isPrivate)?.let { out += it }
            }
        }
        fusedCache.keys.retainAll(out.mapTo(HashSet()) { it.key })
        return out to wave
    }

    /** RS-15: the results joined by their proofs (union of the groups sharing a hash), by the key of the first. */
    private fun components(built: List<MergedHit>): Map<String, List<MergedHit>> {
        val parent = HashMap<String, String>()
        fun find(k: String): String {
            var r = k
            while (true) r = parent[r]?.takeIf { it != r } ?: return r
        }
        // a proof joins results of the same size only: a magnet naming another file's hash proves nothing
        val byProof = HashMap<String, String>()
        val members = LinkedHashMap<String, MutableList<MergedHit>>()
        val order = HashMap<String, Int>()
        // the BitTorrent hash of each component: two torrents are two swarms, never one result
        val torrent = HashMap<String, Set<ContentId.BtInfoHash>>()
        for ((index, h) in built.withIndex()) {
            order[h.key] = index
            val mine = h.links.mapNotNullTo(HashSet()) { it.id as? ContentId.BtInfoHash }
            val proofKeys = if (mine.size <= 1) proofs[h.key].orEmpty().map { it + "|" + h.size } else emptyList()
            // the earliest result first: the fused one keeps its key from one publish to the next
            val reached = proofKeys.mapNotNullTo(HashSet()) { byProof[it]?.let(::find) }.sortedBy { order.getValue(it) }
            var root = h.key
            var have: Set<ContentId.BtInfoHash> = mine
            for (other in reached) {
                val union = have + torrent[other].orEmpty()
                if (union.size > 1) continue
                have = union
                if (root == h.key) root = other
                else {
                    members.remove(other)?.let { members.getValue(root) += it }
                    parent[other] = root
                }
            }
            if (root != h.key) parent[h.key] = root
            members.getOrPut(root) { ArrayList() } += h
            torrent[root] = have
            proofKeys.forEach { byProof.putIfAbsent(it, root) }
        }
        return members
    }

    /** RS-15: one result built from the links of [list] that [keep] takes, kept while none of them changed. */
    private fun fusedHit(root: String, list: List<MergedHit>, keep: (SearchHit) -> Boolean): MergedHit? {
        val cached = fusedCache[root]
        if (cached != null && cached.first.size == list.size && cached.first.indices.all { cached.first[it] === list[it] }) return cached.second
        val hits = ArrayList<SearchHit>()
        list.forEach { m -> m.links.forEach { l -> if (keep(l) && hits.none { it.origin == l.origin && it.link == l.link }) hits += l } }
        if (hits.isEmpty()) return null
        return build(root, hits).also { fusedCache[root] = list to it }
    }

    private fun rel(title: String) = relevanceCache.getOrPut(title) { relevance(title) }

    private fun build(key: String, list: List<SearchHit>): MergedHit = run {
        // Catalogues describe the same swarm: take the best report, do not add them up.
        // RS-15: a file proven on BitTorrent and on eMule has two swarms: their sources add up.
        val bySwarm = SearchProofs.bySwarm(list) { it.sources }
        val sources = if (bySwarm.isEmpty()) list.maxOf { it.sources } else bySwarm.values.sum()
        val completeBySwarm = SearchProofs.bySwarm(list) { it.completeSources }
        val complete = if (completeBySwarm.isEmpty()) list.maxOf { it.completeSources } else completeBySwarm.values.sum()
        val title = list.maxBy { rel(it.title) }.title
        val all = FakeCheck.inspect(list) + (runCatching { inspector?.inspect(list) }.getOrNull() ?: HitCheck()) +
            list.fold(HitCheck()) { all, h -> all + h.check }
        // RS-63: one version, or a stale reading, dead while another report of the same file has sources: not dead
        val check = if (sources > 0) all.alive() else all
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
            score = rel(title) * 10 + ln(1.0 + sources) + 0.5 * ln(1.0 + complete) + 0.3 * list.size - (if (fake) 100 else 0) -
                // RS-63: a torrent dead at several readings sinks below the living ones, but stays
                (if (HitMark.DEAD in check.marks && sources == 0) DEAD_PENALTY else 0.0),
            check = check,
            meta = meta,
            sourcesBySwarm = bySwarm,
        )
    }

    /** The words of each title searched: the main text, then the other titles of the work (OE-4). */
    private val termSets: List<List<String>> = listOf(query.terms) +
        query.variants.map { SearchExpr.positiveTerms(SearchExpr.parse(it)).distinct() }.filter { it.isNotEmpty() }

    /**
     * Share of the query terms present in [title], from 0 to 1. With the other titles of a work, the
     * title that fits best counts (OE-4): a file named in Japanese is as relevant as one in French.
     */
    fun relevance(title: String): Double {
        if (query.terms.isEmpty()) return 0.0
        val words = normalize(title).split(' ').toSet()
        return termSets.maxOf { terms ->
            if (terms.isEmpty()) 0.0
            else terms.count { t -> t in words || words.any { it.startsWith(t) } }.toDouble() / terms.size
        }
    }
}

/** RS-63: how far a dead result sinks in the merged list (below the living, above the fakes). */
private const val DEAD_PENALTY = 20.0
