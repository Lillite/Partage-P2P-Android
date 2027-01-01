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
    private val now: () -> Long = System::currentTimeMillis,
) {
    @Volatile private var personal: Pair<Long, Set<String>>? = null

    /** What [publicCount] last found, and when (a pass over every file: at most once an hour). */
    @Volatile private var counted: Pair<Long, Int>? = null

    /** How many files a member receives from us in all (the last count, 0 before the first). */
    val publicCount: Int get() = counted?.second ?: 0

    /** Answers a member's request from our base; null when there is none (the member is then told it is refused). */
    fun serve(request: ByteArray): ByteArray? {
        val st = index.publicStore ?: return null
        val t = now()
        // the words are read again every few minutes: the user's searches change them
        val words = personal?.takeIf { t - it.first < PERSONAL_MS }?.second
            ?: personalWords(index, alsoPersonal()).also { personal = t to it }
        return Ed2kIndexShare.serve(request, { after, n -> st.publicPage(after, n) }, words)
    }

    /** Counts the files we would give, when the last count is an hour old (off the main thread). */
    fun refreshCount() {
        val t = now()
        if (counted?.let { t - it.first < COUNT_MS } == true) return
        val st = index.publicStore ?: run { counted = t to 0; return }
        counted = t to runCatching { st.publicCount }.getOrDefault(0)
    }

    /** Keeps what a member sent (already checked), marked as received; the count of files new here. */
    fun receive(entries: List<Ed2kIndexShare.Entry>): Int {
        if (entries.isEmpty()) return 0
        val st = index.publicStore ?: return 0
        val t = now()
        val rows = entries.map { e ->
            // the counts a member gives weigh in what the index keeps when full: bounded, so a member cannot push the harvest out
            val sources = e.sources.coerceAtMost(MAX_SOURCES)
            Ed2kStoredFile(
                e.md4, e.name, e.size, sources, e.complete.coerceAtMost(sources), e.seen.takeIf { it in 1..t } ?: t,
                first = t, origins = Ed2kStore.Origin.EXCHANGE,
            )
        }
        // only files new here: a member never renames nor changes what this phone saw itself
        return runCatching { st.put(rows, onlyNew = true) }.getOrDefault(0)
    }

    private companion object {
        const val PERSONAL_MS = 5 * 60_000L
        const val COUNT_MS = 3600_000L

        /** Sources a received file counts at most (a real swarm rarely shows more to one search). */
        const val MAX_SOURCES = 5_000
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
        while (true) {
            // a stop or the timeout is not a failure of the member: it goes through (the timeout gives null)
            val bytes = withTimeoutOrNull(timeoutMs) {
                runCatching { ask(Ed2kIndexShare.encodeRequest(after)) }.onFailure { if (it is CancellationException) throw it }
            }
            val error = when {
                bytes == null -> ERROR_SILENT
                bytes.isFailure -> bytes.exceptionOrNull()?.message ?: ERROR_SILENT
                else -> null
            }
            val answer = bytes?.getOrNull()?.let { Ed2kIndexShare.decodeAnswer(it, after) }
            if (answer == null) return Progress(received, added, done = true, error = error ?: ERROR_MALFORMED).also(progress)
            received += answer.entries.size
            added += keep(answer.entries)
            after = answer.next
            if (!answer.more) return Progress(received, added, done = true, complete = true).also(progress)
            if (received >= maxFiles) return Progress(received, added, done = true).also(progress)
            progress(Progress(received, added))
            delay(paceMs)
        }
    }

    companion object {
        /** One page every 3 s: 20 a minute, what a member answers at most. */
        const val PACE_MS = 3_000L
        const val TIMEOUT_MS = 20_000L

        /** Files received from one member in one go at most. */
        const val MAX_FILES = 500_000
        const val ERROR_SILENT = "silent"
        const val ERROR_MALFORMED = "malformed"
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
) {
    /** The member a pull is for, where it is; [stopped]: the user stopped it. */
    data class View(val member: String, val pseudo: String, val progress: Ed2kIndexPull.Progress, val stopped: Boolean = false)

    private val _state = MutableStateFlow<View?>(null)
    val state: StateFlow<View?> = _state
    @Volatile private var job: Job? = null

    /** Starts receiving [m]'s index; false when a pull is already running. */
    @Synchronized fun start(m: DirectoryEntry): Boolean {
        if (job?.isActive == true) return false
        _state.value = View(m.userHash, m.pseudo, Ed2kIndexPull.Progress(0, 0))
        job = scope.launch {
            val pull = Ed2kIndexPull({ ask(m, it) }, keep, paceMs)
            try {
                val end = pull.run { p -> _state.value = View(m.userHash, m.pseudo, p) }
                _state.value = View(m.userHash, m.pseudo, end)
            } catch (e: CancellationException) {
                val last = _state.value?.progress ?: Ed2kIndexPull.Progress(0, 0)
                _state.value = View(m.userHash, m.pseudo, last.copy(done = true), stopped = true)
                throw e
            }
        }
        return true
    }

    /** Stops the pull running, if any (what came stays). */
    fun stop() {
        job?.cancel()
    }

    /** Forgets how the last pull ended (the card no longer shows it). */
    fun clear() {
        if (job?.isActive != true) _state.value = null
    }
}
