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
    /** Why nothing can leave now (the VPN kill switch), or null: such a wait is not a failed try. */
    private val blocked: () -> String? = { fr.lillite.partage.search.Http.KillSwitch.blocked?.invoke() },
    private val blockedPollMs: Long = BLOCKED_POLL_MS,
    private val blockedMaxMs: Long = BLOCKED_MAX_MS,
) {
    private val lock = Mutex()
    private val pending = ArrayList<NotifyEvent>()
    private var window: Job? = null

    /** Called by the engines, from any thread; returns at once. */
    fun post(e: NotifyEvent) {
        // the rules and channels are read in [scope] too: they may open sealed secrets (Keystore),
        // never on the caller's thread, which may be the main one
        scope.launch {
            if (!rules().wants(e) || channels().isEmpty()) return@launch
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
        // the window ends here, under the lock: an event posted from now on opens the next one
        val batch = lock.withLock {
            window = null
            pending.toList().also { pending.clear() }
        }
        if (batch.isEmpty()) return
        val text = NotifyText.message(batch, rules())
        channels().forEach { (name, _) -> scope.launch { deliver(name, text) } }
    }

    /**
     * Each try asks for the channel again by its name: one turned off, or moved to another
     * conversation or account in the meantime, is never sent the old way. While the kill switch
     * holds, the message waits (up to [blockedMaxMs]) without spending a try.
     */
    private suspend fun deliver(name: String, text: String) {
        var attempt = 1
        var waited = 0L
        while (true) {
            if (blocked() != null) {
                // a cut longer than that: dropped, no try spent in vain while it still holds
                if (waited >= blockedMaxMs) return
                delay(blockedPollMs)
                waited += blockedPollMs
                continue
            }
            val c = channels().firstOrNull { it.first == name }?.second ?: return
            // any failure of a channel (network, refusal, a bug in it) stays a line in the log
            val error = runCatching { c.send(text) }.exceptionOrNull() ?: return
            if (error is CancellationException) throw error
            onFailure(name, attempt, error)
            delay(retryMs.getOrNull(attempt - 1) ?: return)
            attempt++
        }
    }

    companion object {
        const val WINDOW_MS = 60_000L

        /** Three tries at most: at once, then after 1 and 5 minutes. */
        val RETRY_MS = listOf(60_000L, 300_000L)
        private const val MAX_PENDING = 500
        private const val BLOCKED_POLL_MS = 30_000L

        /** A cut longer than this: the gathered notices are dropped (the cut itself is told on return). */
        private const val BLOCKED_MAX_MS = 6 * 3_600_000L
    }
}
