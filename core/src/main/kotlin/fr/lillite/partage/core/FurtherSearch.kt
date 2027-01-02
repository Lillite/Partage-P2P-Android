package fr.lillite.partage.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * RS-183: « Chercher encore plus », the command of one search. Each [ask] runs one more round once
 * the sources have given what they give by themselves; [stop] ends the round under way, what it
 * found stays. [queries]: how many further requests a round makes to each source (RS-196).
 */
class SearchFurther(queries: Int = QUERIES) {
    val queries = queries.coerceIn(1, QUERIES_MAX)
    private val _asked = MutableStateFlow(0)
    private val _stops = MutableStateFlow(0)

    /** Rounds asked so far. */
    val asked: StateFlow<Int> = _asked.asStateFlow()
    internal val stops: StateFlow<Int> = _stops.asStateFlow()

    fun ask() = _asked.update { it + 1 }
    fun stop() = _stops.update { it + 1 }

    companion object {
        const val QUERIES = 3
        const val QUERIES_MAX = 10
    }
}

/** RS-192 to RS-194: how the last round of « Chercher encore plus » goes, or went. */
data class FurtherState(
    val round: Int,
    val running: Boolean,
    /** Results the list gained since the round began. */
    val found: Int = 0,
    /** Sources really asked something in the round. */
    val asked: Int = 0,
    /** Sources that still do not answer. */
    val failed: Int = 0,
    /** No source has anything more to give for now. */
    val nothingLeft: Boolean = false,
    /** RS-191: the list stopped growing, the phone's memory is nearly used up. */
    val memoryFull: Boolean = false,
    val stopped: Boolean = false,
)

/**
 * A source with its own way to go further than its pages: other nodes, the servers that stayed
 * silent. [further] with no word: the same search, wider; with a [word] often found in the results:
 * the search narrowed by it. null: nothing of its own, the source is asked the usual way.
 */
interface FurtherSource : SearchSource {
    fun further(query: SearchQuery, word: String?): SearchPager?
}

/** RS-187, RS-188: what to ask next to reach the results a source did not show. */
object FurtherWords {
    /** Words kept for one round, over all sources. */
    const val MAX_WORDS = 60
    private const val MIN_LETTERS = 3
    private const val MAX_LETTERS = 20

    /** A word in more than this share of the titles hardly narrows the search. */
    private const val MAX_SHARE = 0.5
    private val SPLIT = Regex("""[^\p{L}\p{M}\p{N}]+""")
    private val RESOLUTION = Regex("""\d{3,4}[pi]""")
    private val YEAR = Regex("""(19|20)\d\d""")

    /**
     * The words that best split [titles], as the titles write them: the most frequent one, then each
     * time the most frequent one among the titles none of the words before covers.
     */
    fun of(query: SearchQuery, titles: List<String>, max: Int = MAX_WORDS): List<String> {
        val terms = query.terms + query.variants.flatMap { normalize(it).split(' ') }
        val forms = HashMap<String, HashMap<String, Int>>()
        val byWord = HashMap<String, MutableList<Int>>()
        titles.forEachIndexed { i, title ->
            title.lowercase().split(SPLIT).filter { usable(it) }.distinctBy { normalize(it) }.forEach { raw ->
                val key = normalize(raw)
                if (key.isNotEmpty() && terms.none { key.startsWith(it) || it.startsWith(key) }) {
                    byWord.getOrPut(key) { ArrayList() } += i
                    forms.getOrPut(key) { HashMap() }.merge(raw, 1, Int::plus)
                }
            }
        }
        // the 500 most frequent are enough to choose from
        val choice = byWord.entries.filter { it.value.size in 2..maxOf(2, (titles.size * MAX_SHARE).toInt()) }
            .sortedWith(compareByDescending<Map.Entry<String, List<Int>>> { it.value.size }.thenBy { it.key }).take(500).toMutableList()
        val covered = java.util.BitSet(titles.size)
        val out = ArrayList<String>()
        while (out.size < max && choice.isNotEmpty()) {
            val best = choice.maxBy { e -> e.value.count { !covered[it] } }
            // every title covered: the others follow by frequency
            if (best.value.all { covered[it] }) {
                choice.take(max - out.size).forEach { out += form(forms, it.key) }
                break
            }
            choice.remove(best)
            best.value.forEach { covered.set(it) }
            out += form(forms, best.key)
        }
        return out
    }

    private fun form(forms: Map<String, Map<String, Int>>, key: String) = forms.getValue(key).maxBy { it.value }.key

    private fun usable(w: String): Boolean = when {
        w.length > MAX_LETTERS -> false
        w.all { it.isDigit() } -> YEAR.matches(w)
        RESOLUTION.matches(w) -> true
        w.any { Character.isIdeographic(it.code) } -> w.length >= 2
        else -> w.length >= MIN_LETTERS
    }

    /** The same search written otherwise, no word dropped: accents, punctuation, « & », numerals, alphabet. */
    fun spellings(query: SearchQuery): List<String> {
        if (query.advanced || SearchQuery.isLinkQuery(query.text)) return emptyList()
        val t = query.text
        return (
            listOfNotNull(TitleVariants.transliterate(t)) + TitleVariants.withoutAccents(t) + TitleVariants.withoutPunctuation(t) +
                TitleVariants.ampersand(t) + TitleVariants.numerals(t) + TitleVariants.withoutPunctuation(TitleVariants.withoutAccents(t))
            ).filter { it.isNotBlank() }.distinctBy { TitleVariants.key(it) }.filter { TitleVariants.key(it) != TitleVariants.key(t) }
    }

    /** [query] narrowed by [word]; its own operators stay together. */
    fun narrowed(query: SearchQuery, word: String): SearchQuery =
        query.copy(text = if (query.advanced) "$word (${query.text})" else "${query.text} $word", ids = WorkIds(), variants = emptyList())

    /**
     * Whether [title] holds every word of the search, or of one of the work's other titles: a site
     * that answers the added word alone brings nothing else into the list.
     */
    fun matches(query: SearchQuery, title: String): Boolean {
        val n = normalize(title)
        if (query.advanced) return query.expr.matches(n)
        return (listOf(query.terms) + query.variants.map { normalize(it).split(' ').filter(String::isNotEmpty) })
            .any { terms -> terms.isNotEmpty() && terms.all { n.contains(it) } }
    }
}

/** A list of pages to go on with, in a later round if need be. */
internal class Resume(
    val pager: SearchPager,
    val accept: suspend (SearchHit) -> Unit,
    /** Pages read in one round at most; the search's own pages are read to the end. */
    val maxPages: Int = Int.MAX_VALUE,
    /** Left after two pages in a row that bring nothing new to the list. */
    val stopsWhenDry: Boolean = false,
)

/** What the search keeps of each source, for the rounds that follow. */
internal class SourceTrack(val source: SearchSource) {
    /** The query as this source takes it (without operators for the sites). */
    lateinit var forSource: (SearchQuery) -> SearchQuery
        private set

    /** Takes the results of a query; strict: only those [FurtherWords.matches] the search. */
    lateinit var acceptFor: (by: SearchQuery, strict: Boolean) -> suspend (SearchHit) -> Unit
        private set

    /** Results of this source so far. */
    lateinit var count: () -> Int
        private set

    /** Set by the source's own run, before [mainDone]. */
    fun ready(forSource: (SearchQuery) -> SearchQuery, acceptFor: (SearchQuery, Boolean) -> suspend (SearchHit) -> Unit, count: () -> Int) {
        this.forSource = forSource
        this.acceptFor = acceptFor
        this.count = count
    }

    /** The search's own pages are over (or left to the rounds). */
    val mainDone = CompletableDeferred<Unit>()
    val pending = ArrayDeque<Resume>()
    val asked = HashSet<String>()

    /** Its first page never came. */
    var failed = false

    /** Its last request of the round could not be read: it is left alone until the next one. */
    var stuck = false
    var dry = false
    var wider = false

    /** Results the list did not have, brought by this source; under the search's lock. */
    var gained = 0
}

/** RS-184 to RS-195: the rounds of « Chercher encore plus » of one search. All shared state is read and written under [lock]. */
@Suppress("TooManyFunctions") // the steps of one round, in their order
internal class FurtherRounds(
    private val further: SearchFurther,
    private val query: SearchQuery,
    private val merger: Merger,
    private val lock: Mutex,
    private val states: MutableMap<String, SourceState>,
    private val gate: Semaphore?,
    private val timeoutMillis: Long,
    private val room: () -> Boolean,
    /** Something changed: shown at the next pace of the list, not at once (ordering it costs). */
    private val touch: () -> Unit,
    private val publish: suspend () -> Unit,
) {
    val tracks = ArrayList<SourceTrack>()
    private var state: FurtherState? = null
    private var startSize = 0
    private var words: List<String> = emptyList()
    private val askedNow = HashSet<String>()

    /** What the screen shows of the last round, with a list of [shown] results. */
    fun shown(shown: Int): FurtherState? = state?.let { if (it.running) it.copy(found = maxOf(0, shown - startSize)) else it }

    /** Runs the rounds as they are asked, one at a time, for as long as the search is open. */
    suspend fun run() {
        var done = 0
        while (true) {
            further.asked.first { it > done }
            done = further.asked.value
            round(done)
        }
    }

    private suspend fun round(number: Int) {
        val stops = further.stops.value
        lock.withLock {
            // RS-195: what comes goes after the results already listed
            merger.epoch++
            merger.raise()
            startSize = merger.sorted().size
            askedNow.clear()
            words = emptyList()
            if (tracks.all { it.dry || it.failed }) tracks.forEach {
                it.dry = false
                it.wider = false
            }
            state = FurtherState(number, running = true)
            publish()
        }
        var stopped = false
        coroutineScope {
            val work = launch { coroutineScope { tracks.forEach { t -> launch { roundOf(t) } } } }
            val watch = launch {
                further.stops.first { it > stops }
                stopped = true
                work.cancel()
            }
            work.join()
            watch.cancel()
        }
        lock.withLock {
            val found = maxOf(0, merger.sorted().size - startSize)
            val failed = tracks.count { it.failed || it.stuck }
            state = FurtherState(
                number, running = false, found = found, asked = askedNow.size, failed = failed, stopped = stopped, memoryFull = merger.closed,
                nothingLeft = !stopped && found == 0 && !merger.full && tracks.all { it.failed || it.stuck || (it.dry && it.pending.isEmpty()) },
            )
            Journal.i("Recherche", "Chercher encore plus, tour $number : $found nouveaux, ${askedNow.size} sources interrogées, $failed sans réponse" + if (stopped) ", arrêté" else "")
            publish()
        }
    }

    @Suppress("ComplexCondition") // dry only when nothing failed, nothing came and nothing is left
    private suspend fun roundOf(t: SourceTrack) {
        t.mainDone.await()
        val before = lock.withLock { states[t.source.name] }
        var note: String? = null
        t.stuck = false
        try {
            if (t.failed && !retry(t)) return
            note = drain(t)
            if (note == null && !full()) {
                val had = gained(t)
                note = deeper(t)
                if (note == null && !full() && gained(t) == had && t.pending.isEmpty()) t.dry = true
            }
            t.stuck = note != null
        } finally {
            // also when stopped: the source does not stay « en cours »
            withContext(NonCancellable) {
                lock.withLock {
                    if (t.source.name !in askedNow) return@withLock
                    if (!t.failed) states[t.source.name] = SourceState.Done(t.count(), more = false, note = note)
                    else if (states[t.source.name] == SourceState.Running) states[t.source.name] = before ?: SourceState.TimedOut
                    touch()
                }
            }
        }
    }

    /** RS-191: the list may not grow any more (its limit, or the phone's memory). */
    private suspend fun full(): Boolean {
        if (lock.withLock { merger.full }) return true
        if (enoughRoom(room) || lock.withLock { merger.size < UnifiedSearch.MAX_HITS }) return false
        lock.withLock {
            merger.close()
            touch()
        }
        return true
    }

    /** RS-184: the first page again, with twice the time. */
    private suspend fun retry(t: SourceTrack): Boolean {
        starts(t, SourceState.Running)
        val q = t.forSource(query)
        val pager = (t.source as? PagedSearchSource)?.pager(q) ?: once(t.source, q)
        val accept = t.acceptFor(query, false)
        val end: SourceState = try {
            if (page(pager, accept)) t.pending.addFirst(Resume(pager, accept))
            t.failed = false
            SourceState.Done(t.count())
        } catch (_: TimeoutCancellationException) {
            SourceState.TimedOut
        } catch (e: CancellationException) {
            throw e
        } catch (e: NeedsVerification) {
            SourceState.Failed(e.message.orEmpty(), e.url)
        } catch (e: NeedsSettings) {
            SourceState.Failed(e.message.orEmpty(), settingsFor = e.site)
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            SourceState.Failed(e.message ?: e.javaClass.simpleName)
        }
        lock.withLock {
            states[t.source.name] = end
            touch()
        }
        return !t.failed
    }

    /**
     * RS-185, RS-186: the pages left by the search, a failure, a stop or the round before. Returns why
     * one of them could not be read, if so: it stays for the next round.
     */
    private suspend fun drain(t: SourceTrack): String? {
        var note: String? = null
        repeat(t.pending.size) {
            val r = t.pending.firstOrNull() ?: return note
            val (keep, why) = read(t, r)
            if (full()) return note
            t.pending.removeFirst()
            if (keep) t.pending.addLast(r)
            note = why ?: note
        }
        return note
    }

    /** Reads [r] as far as a round goes: whether something is left to read, and the error that stopped it. */
    @Suppress("ReturnCount") // each end of the reading has its own answer
    private suspend fun read(t: SourceTrack, r: Resume): Pair<Boolean, String?> {
        var pages = 0
        var still = 0
        while (pages < r.maxPages) {
            if (full()) return true to null
            starts(t, SourceState.Fetching(t.count()))
            val had = gained(t)
            val more = try {
                page(r.pager, r.accept)
            } catch (e: CancellationException) {
                if (e !is TimeoutCancellationException) throw e
                return true to (e.message ?: "délai dépassé")
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                Journal.d("Recherche", "${t.source.name} : suite sans succès · ${e.message}")
                return true to (e.message ?: e.javaClass.simpleName)
            }
            pages++
            // RS-186: the app's own page limit alone ended them
            if (!more && (r.pager as? ExtendablePager)?.extend() != true) return false to null
            still = if (gained(t) > had) 0 else still + 1
            if (r.stopsWhenDry && still >= 2) return false to null
            delay(t.source.furtherGapMillis)
        }
        return true to null
    }

    /** RS-187 to RS-190: the source's own wider search, then the other titles, spellings and words. The error that stopped it, if any. */
    @Suppress("CyclomaticComplexMethod", "ReturnCount", "ComplexCondition", "LoopWithTooManyJumpStatements") // each rule that spares a source stands alone
    private suspend fun deeper(t: SourceTrack): String? {
        if (SearchQuery.isLinkQuery(query.text) || query.recent) return null
        val own = t.source as? FurtherSource
        suspend fun ask(pager: SearchPager, accept: suspend (SearchHit) -> Unit, dryStop: Boolean): String? {
            delay(t.source.furtherGapMillis)
            val r = Resume(pager, accept, PAGES_PER_QUERY, dryStop)
            // in the list while it is read: a stop, a failure or a round's end leaves it for the next one
            t.pending.addLast(r)
            val (keep, why) = read(t, r)
            // a source that remembers one search only would replay its pages: not resumed
            if (!keep || (why == null && !full() && !t.source.variantPages)) t.pending.remove(r)
            return why
        }
        if (own != null && !t.wider && !t.dry) {
            t.wider = true
            own.further(query, null)?.let { p -> ask(p, t.acceptFor(query, true), false)?.let { return it } }
        }
        // a source that gave a short list gave it whole: narrower requests would only repeat it
        val budget = minOf(t.source.furtherQueries, further.queries)
        if (budget <= 0 || t.dry || (own == null && t.count() < WORTH_MORE)) return null
        for (i in 0 until budget) {
            if (full()) break
            val next = nextOf(t) ?: break
            t.asked += next.key
            val pager = next.word?.let { w -> own?.further(query, w) } ?: t.forSource(next.query).let { q -> (t.source as? PagedSearchSource)?.pager(q) ?: once(t.source, q) }
            ask(pager, t.acceptFor(if (next.word == null) next.query else query, next.word != null), true)?.let { return it }
        }
        return null
    }

    private class Next(val key: String, val query: SearchQuery, val word: String?)

    private suspend fun nextOf(t: SourceTrack): Next? {
        for (text in query.variants + FurtherWords.spellings(query)) {
            val k = TitleVariants.key(text)
            if (k !in t.asked) return Next(k, query.copy(text = text, ids = WorkIds(), variants = emptyList()), null)
        }
        val word = words().firstOrNull { "+$it" !in t.asked } ?: return null
        return Next("+$word", FurtherWords.narrowed(query, word), word)
    }

    /** The round's words, worked out once, from names that may be told to any site. */
    private suspend fun words(): List<String> = lock.withLock {
        if (words.isEmpty()) words = FurtherWords.of(query, merger.openTitles())
        words
    }

    private suspend fun gained(t: SourceTrack): Int = lock.withLock { t.gained }

    private suspend fun page(pager: SearchPager, accept: suspend (SearchHit) -> Unit): Boolean =
        if (gate == null) withTimeout(timeoutMillis * 2) { pager.next(accept) }
        else gate.withPermit { withTimeout(timeoutMillis * 2) { pager.next(accept) } }

    private suspend fun starts(t: SourceTrack, s: SourceState) = lock.withLock {
        askedNow += t.source.name
        if (states[t.source.name] != s) {
            states[t.source.name] = s
            touch()
        }
    }

    companion object {
        /** Pages of one further request read in one round. */
        const val PAGES_PER_QUERY = 5

        /** Under this many results, a source is taken to have given all it has. */
        const val WORTH_MORE = 20

        /** RS-191: free memory kept for the rest of the app: a quarter of what it may use. */
        fun memoryRoom(): Boolean = Runtime.getRuntime().run { maxMemory() - (totalMemory() - freeMemory()) > maxMemory() / 4 }

        /** [room], given a few seconds: memory no longer used is only counted free once collected. */
        suspend fun enoughRoom(room: () -> Boolean): Boolean {
            repeat(5) {
                if (room()) return true
                delay(600)
            }
            return room()
        }

        private fun once(source: SearchSource, q: SearchQuery) = SearchPager { emit ->
            source.search(q).collect { emit(it) }
            false
        }
    }
}
