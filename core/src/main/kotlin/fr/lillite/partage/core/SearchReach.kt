package fr.lillite.partage.core

import fr.lillite.partage.core.files.writeTextAtomically
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** How one source ended one search (RS-37). */
enum class Outcome(val letter: Char) {
    /** Results came. */
    ANSWERED('r'),

    /** It answered, with nothing for these words. */
    EMPTY('v'),

    /** No answer in time. */
    MUTE('m'),

    /** An error: refused, unreachable, broken page. */
    FAILED('e'),

    /** It wants something done by hand: a check (Cloudflare, captcha), a login, a key. */
    BLOCKED('b'),
    ;

    companion object {
        fun of(letter: Char): Outcome? = entries.firstOrNull { it.letter == letter }

        /** The outcome of a source in a finished search; null while it still runs, and for a site only the user opens (RS-218). */
        fun of(state: SourceState): Outcome? = when (state) {
            is SourceState.Done -> if (state.hits > 0) ANSWERED else EMPTY
            SourceState.TimedOut -> MUTE
            is SourceState.Failed -> if (state.pageOnly) null else if (state.verifyUrl != null || state.settingsFor != null) BLOCKED else FAILED
            SourceState.Running, is SourceState.Fetching -> null
        }
    }
}

/** What the screen says of a source, from its latest searches. */
enum class Reach { ANSWERS, MUTE, BLOCKED, FAILING, UNKNOWN }

/** One source, network or index the search asked, over its searches (RS-37). */
@Serializable
data class ReachLine(
    val name: String,
    val asked: Int = 0,
    val answered: Int = 0,
    val empty: Int = 0,
    val mute: Int = 0,
    val failed: Int = 0,
    val blocked: Int = 0,
    /** Results it gave, all searches together. */
    val hits: Long = 0,
    /** Of those, the files no other source of the same search gave: what it alone brings. */
    val onlyHere: Long = 0,
    /** Its latest outcomes, newest last ([Outcome.letter]), [SearchReach.RECENT] at most. */
    val recent: String = "",
    val lastAt: Long = 0,
    val lastAnswerAt: Long = 0,
    /** The latest error, without any address (a private tracker's stays off the screen and the files). */
    val lastMessage: String? = null,
) {
    val reach: Reach
        get() {
            val last = recent.lastOrNull()?.let(Outcome::of) ?: return Reach.UNKNOWN
            if (last == Outcome.ANSWERED || last == Outcome.EMPTY) return Reach.ANSWERS
            if (last == Outcome.BLOCKED) return Reach.BLOCKED
            // one silence is a slow day: muted or failing once it is so in its latest searches
            val tail = recent.takeLast(SearchReach.DEAD_AFTER).map(Outcome::of)
            val answeredLately = tail.any { it == Outcome.ANSWERED || it == Outcome.EMPTY }
            return when {
                answeredLately -> Reach.ANSWERS
                tail.all { it == Outcome.MUTE } -> Reach.MUTE
                else -> Reach.FAILING
            }
        }
}

/**
 * RS-37: what every source of the search did, kept between launches in [file] (null: in memory):
 * each site, indexer, network and index asked, whether it answers, stays mute or is blocked, and
 * how many files it gave that no other source gave. Names only: no address is kept.
 */
class SearchReach(private val file: File?, private val clock: () -> Long = System::currentTimeMillis) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }
    private val state = MutableStateFlow(load())
    val lines: StateFlow<List<ReachLine>> = state.asStateFlow()

    /** Notes a finished search; each search counts once, however long its live updates go on. */
    @Synchronized fun record(snapshot: SearchSnapshot) {
        val now = clock()
        val (given, only) = counts(snapshot.hits)
        val byName = state.value.associateByTo(LinkedHashMap()) { it.name }
        for ((name, s) in snapshot.sources) {
            val outcome = Outcome.of(s) ?: continue
            // a source whose results carry other names (eMule: its servers and Kad) counts what it said it gave
            val gave = given[name] ?: (s as? SourceState.Done)?.hits?.toLong() ?: 0
            byName[name] = note(byName[name] ?: ReachLine(name), outcome, s, gave, only[name] ?: 0, now)
        }
        // an origin that is not a source of its own (a network's part, an index): answered when it gave
        for ((name, n) in given) {
            if (name !in snapshot.sources) byName[name] = note(byName[name] ?: ReachLine(name), Outcome.ANSWERED, null, n, only[name] ?: 0, now)
        }
        // past the cap, the sources not asked for longest go, never the dead ones the screen is for
        val kept = if (byName.size <= MAX_LINES) byName.values else byName.values.sortedByDescending { it.lastAt }.take(MAX_LINES)
        state.value = kept.sortedWith(ORDER)
        save()
    }

    /** Files each origin gave, and those it alone gave. */
    private fun counts(hits: List<MergedHit>): Pair<Map<String, Long>, Map<String, Long>> {
        val given = HashMap<String, Long>()
        val only = HashMap<String, Long>()
        for (hit in hits) {
            hit.origins.forEach { given[it] = (given[it] ?: 0) + 1 }
            hit.origins.singleOrNull()?.let { only[it] = (only[it] ?: 0) + 1 }
        }
        return given to only
    }

    @Synchronized fun clear() {
        state.value = emptyList()
        save()
    }

    private fun note(l: ReachLine, o: Outcome, s: SourceState?, hits: Long, only: Long, now: Long) = l.copy(
        asked = l.asked + 1,
        answered = l.answered + if (o == Outcome.ANSWERED) 1 else 0,
        empty = l.empty + if (o == Outcome.EMPTY) 1 else 0,
        mute = l.mute + if (o == Outcome.MUTE) 1 else 0,
        failed = l.failed + if (o == Outcome.FAILED) 1 else 0,
        blocked = l.blocked + if (o == Outcome.BLOCKED) 1 else 0,
        hits = l.hits + hits,
        onlyHere = l.onlyHere + only,
        recent = (l.recent + o.letter).takeLast(RECENT),
        lastAt = now,
        lastAnswerAt = if (o == Outcome.ANSWERED || o == Outcome.EMPTY) now else l.lastAnswerAt,
        // only an error says why; an answer or a silence clears the old one
        lastMessage = (s as? SourceState.Failed)?.message?.let(::withoutAddress),
    )

    private fun load(): List<ReachLine> = runCatching {
        file?.takeIf { it.isFile }?.readText()?.let { json.decodeFromString<List<ReachLine>>(it) }
    }.getOrNull().orEmpty()

    private fun save() {
        val f = file ?: return
        runCatching {
            f.writeTextAtomically(json.encodeToString(state.value), sync = false)
        }
    }

    companion object {
        /** Outcomes kept per source. */
        const val RECENT = 10

        /** A source is mute or failing once its latest this many searches went so. */
        const val DEAD_AFTER = 3

        /** Sources kept: far more than the app has; the least useful go first past it. */
        const val MAX_LINES = 500

        private val ADDRESSES = listOf(
            // links of any kind, magnets and encoded addresses inside them
            Regex("""(?i)\b[a-z][a-z0-9+.-]*:(?://|\?)\S*"""),
            Regex("""(?i)\S*%3A%2F%2F\S*"""),
            // secrets, as « name=value », « name: value » or JSON, and bearer tokens
            Regex("""(?i)\bbearer\s+\S+"""),
            Regex("""(?i)[\w-]*(?:pass|key|token|secret|auth|sid|session|cookie|clearance)[\w-]*"?\s*[=:]\s*"?[^\s",}]+"?"""),
            // a path holding a long key (« GET /a1b2c3…/announce »)
            Regex("""(?i)/[0-9a-f]{16,}\S*"""),
            // IPv4; IPv6 has « :: » or a group with a letter, never a time like 12:30:45
            Regex("""\b(?:\d{1,3}\.){3}\d{1,3}(?::\d+)?"""),
            Regex("""(?i)(?<![\w:])\[?(?=[0-9a-f:]*(?:::|[a-f]))(?:[0-9a-f]{0,4}:){2,7}[0-9a-f]{0,4}\]?(?::\d+)?(?![\w:])"""),
            Regex("""(?i)[\p{L}\p{N}.-]+\.(?:i2p|onion)\b(?::\d+)?(?:/\S*)?"""),
            // a bare host name: its last part is letters (decimals, versions, Java names stay)
            Regex("""(?i)(?<![\p{L}\p{N}.-])(?!(?:java|javax|kotlin|kotlinx|android|androidx|okhttp3|okio|org|com\.google)\.)[\p{L}\p{N}-]+(?:\.[\p{L}\p{N}-]+)*\.\p{L}{2,63}(?![\p{L}\p{N}-])(?::\d+)?(?:/\S*)?"""),
        )

        /**
         * [message] without any address: links, magnets, keys, IP, host names. Plain words and an
         * HTTP code stay (« HTTP 403 », « délai dépassé »).
         */
        fun withoutAddress(message: String): String = ADDRESSES.fold(message) { m, r -> r.replace(m, "…") }.take(200)

        /** What helps first: what it alone brings, then what it gives, then the name. */
        val ORDER: Comparator<ReachLine> = compareByDescending<ReachLine> { it.onlyHere }.thenByDescending { it.hits }.thenBy { it.name.lowercase() }
    }
}
