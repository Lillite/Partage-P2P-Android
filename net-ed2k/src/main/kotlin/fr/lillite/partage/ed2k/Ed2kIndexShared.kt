package fr.lillite.partage.ed2k

import fr.lillite.partage.core.index.Ed2kIndexShare
import fr.lillite.partage.core.index.Ed2kStore
import fr.lillite.partage.core.index.Ed2kStoredFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * RS-143, part 2: the public part of the local eMule index ([Ed2kIndex.publicStore]) between users
 * of the app, through the directory. Nothing leaves the phone unless the user turned the sharing on
 * ([serve] is then set by the app), and nothing is asked of anybody unless the user asked for it
 * ([Ed2kIndexPull]). The same files as the export: [personalWords] leaves out those that tell what
 * the user looks for.
 */
class Ed2kIndexShared(
    private val index: Ed2kIndex,
    /** The names the harvest takes from the user (the works searched), as for the export. */
    private val alsoPersonal: () -> Collection<String> = { emptyList() },
    /** Told the words of works forgotten, before their files are marked (the harvest drops them). */
    private val onForget: (Set<String>) -> Unit = {},
    /** Where the files found by searches still running are marked again, a little later; none: not again. */
    private val scope: CoroutineScope? = null,
    private val againMs: Long = AGAIN_MS,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** The personal words, when they were read and after how many answers of the user. */
    @Volatile private var personal: Triple<Long, Long, Set<String>>? = null

    /** What [publicCount] last found, and when (a pass over every file: at most once an hour). */
    @Volatile private var counted: Pair<Long, Int>? = null

    /** How many files a member receives from us in all (the last count, 0 before the first). */
    val publicCount: Int get() = counted?.second ?: 0

    /** Answers a member's request from our base; null when there is none (the member is then told it is refused). */
    fun serve(request: ByteArray): ByteArray? {
        val st = index.publicStore ?: return null
        val t = now()
        // read again after any answer of the user (a new word), and every few minutes (the works searched)
        val answers = index.userAnswers
        val words = personal?.takeIf { t - it.first < PERSONAL_MS && it.second == answers }?.third
            ?: (personalWords(index, alsoPersonal()) + forgotten).also { personal = Triple(t, answers, it) }
        return Ed2kIndexShare.serve(request, { after, n -> st.publicPage(after, n) }, words)
    }

    /** Counts the files we would give, when the last count is an hour old (off the main thread). */
    fun refreshCount() {
        val t = now()
        if (counted?.let { t - it.first < COUNT_MS } == true) return
        val st = index.publicStore
        counted = t to (st?.let { runCatching { it.publicCount }.getOrDefault(0) } ?: 0)
    }

    /**
     * RS-143: the words of the works forgotten since the app started, in memory only (never written):
     * files that come in named with them after the mark (a search still running) stay home all the
     * same, and are marked at the next pass.
     */
    private val forgotten = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** What [forgotten] holds, for the export (left out as the works still in the history). */
    val forgottenWords: Set<String> get() = forgotten.toSet()

    /**
     * The works searched [names] are about to be forgotten (taken out of the history, cleared, or
     * pushed out by newer ones), while the history still holds them: the files named with their words
     * are marked never to leave the phone, since nothing will tell them apart once the app stops.
     * Only the mark is kept, never a word. Called before the history changes: a stop in between
     * leaves the works in it, and they are forgotten again next time. The count marked; a failure
     * is thrown, the words still left out for as long as the app runs, and tried again.
     */
    fun forgetWorks(names: Collection<String>): Int {
        val words = wordsOf(names)
        if (words.isEmpty()) return 0
        forgotten += words
        runCatching { onForget(words) }
        // searches asked before may still bring files named with these words: marked again once they are over
        scope?.launch {
            delay(againMs)
            runCatching { mark(words) }
        }
        personal = null
        // counted again at the next pass (the card keeps the last count meanwhile)
        counted = counted?.copy(first = 0L)
        return mark(words)
    }

    @Volatile private var markedAgain = 0L

    /** RS-143: marks again the files that came in since with a forgotten word (called often: at most every few minutes). */
    fun markAgain() {
        val t = now()
        if (forgotten.isEmpty() || t - markedAgain < AGAIN_MS) return
        markedAgain = t
        runCatching { mark(forgotten.toSet()) }
    }

    private fun mark(words: Set<String>): Int {
        // RS-170: the languages shown are read again at once
        index.languagesRead = null
        val st = index.markStore
        if (st == null) {
            // no base to mark (the index in memory): one left on disk from before must not come back unmarked
            index.dropBase()
            return 0
        }
        // the words every list holds (extensions, years, qualities) say nothing of a work: the live
        // filter leaves them out while the work is in the history, the mark does not keep them
        return st.markPrivate(words.filterNot { it in FIXED_WORDS || it.all(Char::isDigit) })
    }

    /** Keeps what a member sent (already checked), marked as received; the count of files new here. */
    fun receive(entries: List<Ed2kIndexShare.Entry>): Int {
        if (entries.isEmpty()) return 0
        val st = index.publicStore ?: return 0
        val t = now()
        val rows = entries.map { e ->
            // the counts a member gives weigh in what the index keeps when full: kept low, so that files a
            // member sends do not go before those the harvest sees with many sources
            val sources = e.sources.coerceAtMost(MAX_SOURCES)
            Ed2kStoredFile(
                e.md4, e.name, e.size, sources, e.complete.coerceAtMost(minOf(sources, MAX_COMPLETE)), e.seen.takeIf { it in 1..t } ?: t,
                first = t, origins = Ed2kStore.Origin.EXCHANGE,
            )
        }
        // only files new here: a member never renames nor changes what this phone saw itself
        return runCatching { st.put(rows, onlyNew = true) }.getOrDefault(0)
    }

    private companion object {
        const val PERSONAL_MS = 5 * 60_000L
        const val AGAIN_MS = 5 * 60_000L
        val FIXED_WORDS = HarvestWords.FIXED.map { fr.lillite.partage.core.index.Ed2kStore.normOf(it) }.toSet()
        const val COUNT_MS = 3600_000L

        /** Sources and complete sources a received file counts at most (weight 70 at most when the index is full). */
        const val MAX_SOURCES = 50
        const val MAX_COMPLETE = 10
    }
}

/**
 * RS-143, part 2: receives a member's public eMule index, page after page, once the user asked for
 * it. Each request carries only the cursor of the page; one page every [paceMs] (the member answers
 * at most [IndexExchange.ED2K_PER_MINUTE] a minute); it stops at [maxFiles], at the first answer
 * that is missing or malformed, or when the member has nothing more.
 */
class Ed2kIndexPull(
    private val ask: suspend (ByteArray) -> ByteArray,
    private val keep: (List<Ed2kIndexShare.Entry>) -> Int,
    private val paceMs: Long = PACE_MS,
    private val timeoutMs: Long = TIMEOUT_MS,
    private val maxFiles: Int = MAX_FILES,
) {
    /** Where a pull is: files received, files new here, whether it reached the end, why it stopped early. */
    data class Progress(val received: Int, val added: Int, val done: Boolean = false, val complete: Boolean = false, val error: String? = null)

    suspend fun run(progress: (Progress) -> Unit = {}): Progress {
        var after = 0L
        var received = 0
        var added = 0
        var empty = 0
        repeat(MAX_PAGES) {
            val (answer, error) = page(after)
            if (answer == null) return Progress(received, added, done = true, error = error).also(progress)
            received += answer.entries.size
            added += keep(answer.entries)
            after = answer.next
            // pages that bring nothing one after the other: a member making the pull last for ever
            empty = if (answer.entries.isEmpty()) empty + 1 else 0
            val end = when {
                !answer.more -> Progress(received, added, done = true, complete = true)
                empty >= MAX_EMPTY -> Progress(received, added, done = true, error = ERROR_MALFORMED)
                received >= maxFiles -> Progress(received, added, done = true)
                else -> null
            }
            if (end != null) return end.also(progress)
            progress(Progress(received, added))
            delay(paceMs)
        }
        return Progress(received, added, done = true).also(progress)
    }

    /** The page after [after], or why there is none. */
    private suspend fun page(after: Long): Pair<Ed2kIndexShare.Answer?, String> {
        // a stop or the timeout is not a failure of the member: it goes through (the timeout gives null)
        val bytes = withTimeoutOrNull(timeoutMs) {
            runCatching { ask(Ed2kIndexShare.encodeRequest(after)) }.onFailure { if (it is CancellationException) throw it }
        } ?: return null to ERROR_SILENT
        val error = bytes.exceptionOrNull()?.let { it.message ?: ERROR_SILENT } ?: ERROR_MALFORMED
        return bytes.getOrNull()?.let { Ed2kIndexShare.decodeAnswer(it, after) } to error
    }

    companion object {
        /** One page every 3 s: 20 a minute, under what a member answers ([IndexExchange.ED2K_PER_MINUTE]). */
        const val PACE_MS = 3_000L

        /** Pages of one pull at most, and empty pages in a row at most. */
        const val MAX_PAGES = 2_000
        const val MAX_EMPTY = 20
        const val TIMEOUT_MS = 20_000L

        /** Files received from one member in one go at most. */
        const val MAX_FILES = 500_000
        const val ERROR_SILENT = "silent"
        const val ERROR_MALFORMED = "malformed"
        const val ERROR_NO_INDEX = "no-index"
    }
}

/**
 * RS-143, part 2: the pull the user started from a member's card, one at a time, on [scope] (it
 * goes on when the card closes). [state] says where it is, and how it ended.
 */
class Ed2kIndexPulls(
    private val scope: CoroutineScope,
    private val ask: suspend (DirectoryEntry, ByteArray) -> ByteArray,
    private val keep: (List<Ed2kIndexShare.Entry>) -> Int,
    private val paceMs: Long = Ed2kIndexPull.PACE_MS,
    /** Whether what comes can be kept (the local index on, on disk); read off the main thread. */
    private val ready: () -> Boolean = { true },
    private val dispatcher: kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.IO,
) {
    /** The member a pull is for, where it is; [stopped]: the user stopped it. */
    data class View(val member: String, val pseudo: String, val progress: Ed2kIndexPull.Progress, val stopped: Boolean = false)

    private val _state = MutableStateFlow<View?>(null)
    val state: StateFlow<View?> = _state

    @Volatile private var job: Job? = null

    /** The pull the card follows: a stopped one still ending never writes over a newer one. */
    @Volatile private var generation = 0

    /** Starts receiving [m]'s index; false when a pull is already running. */
    @Synchronized fun start(m: DirectoryEntry): Boolean {
        if (job?.isActive == true) return false
        val gen = ++generation
        val show = { p: Ed2kIndexPull.Progress, stopped: Boolean ->
            synchronized(this) { if (generation == gen) _state.value = View(m.userHash, m.pseudo, p, stopped) }
        }
        show(Ed2kIndexPull.Progress(0, 0), false)
        val j = scope.launch(dispatcher) {
            // nothing asked of the member when nothing could be kept
            if (!ready()) {
                show(Ed2kIndexPull.Progress(0, 0, done = true, error = Ed2kIndexPull.ERROR_NO_INDEX), false)
                return@launch
            }
            val end = Ed2kIndexPull({ ask(m, it) }, keep, paceMs).run { show(it, false) }
            show(end, false)
        }
        // stopped by the user, even before it began: what came stays, the card says it stopped
        j.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                val last = _state.value?.takeIf { it.member == m.userHash }?.progress ?: Ed2kIndexPull.Progress(0, 0)
                show(last.copy(done = true), true)
            }
        }
        job = j
        return true
    }

    /** Stops the pull running, if any (what came stays). */
    fun stop() {
        job?.cancel()
    }
}
