package fr.lillite.partage.search.notify

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Where a message goes (Telegram, e-mail). */
fun interface NotifyChannel {
    suspend fun send(text: String)
}

/**
 * LE-46, LE-50: events are gathered for [windowMs] (60 s), then sent as one message to each
 * channel, so that nothing floods. Sending never blocks the caller (the engines): it runs in
 * [scope]; a failure is one line in the log ([onFailure]) and a new try, spaced, 3 tries at most.
 */
class NotifyHub(
    private val scope: CoroutineScope,
    private val rules: () -> NotifyRules,
    private val channels: () -> List<Pair<String, NotifyChannel>>,
    private val onFailure: (channel: String, attempt: Int, error: Throwable) -> Unit = { _, _, _ -> },
    private val windowMs: Long = WINDOW_MS,
    private val retryMs: List<Long> = RETRY_MS,
) {
    private val lock = Mutex()
    private val pending = ArrayList<NotifyEvent>()
    private var window: Job? = null

    /** Called by the engines, from any thread; returns at once. */
    fun post(e: NotifyEvent) {
        if (!rules().wants(e) || channels().isEmpty()) return
        scope.launch {
            lock.withLock {
                if (pending.size < MAX_PENDING) pending += e
                if (window?.isActive != true) {
                    window = scope.launch {
                        delay(windowMs)
                        flush()
                    }
                }
            }
        }
    }

    /** Sends what is gathered now (the window's end, or a test). */
    suspend fun flush() {
        val batch = lock.withLock { pending.toList().also { pending.clear() } }
        if (batch.isEmpty()) return
        val text = NotifyText.message(batch, rules())
        channels().forEach { (name, c) -> scope.launch { deliver(name, c, text) } }
    }

    /** A message sent at once, outside the batches (the « test » buttons); its error is the caller's. */
    suspend fun sendNow(c: NotifyChannel, text: String) = c.send(text)

    private suspend fun deliver(name: String, c: NotifyChannel, text: String) {
        for (attempt in 1..retryMs.size + 1) {
            // any failure of a channel (network, refusal, a bug in it) stays a line in the log
            val error = runCatching { c.send(text) }.exceptionOrNull() ?: return
            if (error is CancellationException) throw error
            onFailure(name, attempt, error)
            delay(retryMs.getOrNull(attempt - 1) ?: return)
        }
    }

    companion object {
        const val WINDOW_MS = 60_000L

        /** Three tries at most: at once, then after 1 and 5 minutes. */
        val RETRY_MS = listOf(60_000L, 300_000L)
        private const val MAX_PENDING = 500
    }
}
