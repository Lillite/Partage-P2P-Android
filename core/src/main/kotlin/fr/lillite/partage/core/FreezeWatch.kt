package fr.lillite.partage.core

/**
 * The main-thread watchdog's loop (DG-15), apart from Android so it can be tested. A tick is
 * posted to the main thread, then checked every [checkMs]; not run after [thresholdMs] = a freeze,
 * reported once with [onFreeze], then [onFreed] with its length once the thread answers. After an
 * answer the next tick goes [pauseMs] later. The old loop posted every 2 s and looked only then,
 * so it missed every freeze shorter than about 4 s (seen in the reports of 10 Dec.).
 */
class FreezeWatch(
    private val post: (Runnable) -> Unit,
    private val now: () -> Long,
    private val sleep: (Long) -> Unit,
    private val onFreeze: () -> Unit,
    private val onFreed: (Long) -> Unit,
    private val thresholdMs: Long = 2_000,
    private val checkMs: Long = 250,
    private val pauseMs: Long = 500,
) {
    @Volatile private var tick = 0L
    private val answer = Runnable { tick = now() }

    /** One round: post, wait for the answer or the threshold, report. */
    fun round() {
        val sent = now()
        post(answer)
        while (tick < sent && now() - sent < thresholdMs) sleep(checkMs)
        if (tick < sent) {
            onFreeze()
            while (tick < sent) sleep(checkMs)
            onFreed(tick - sent)
        }
        sleep(pauseMs)
    }

    fun run(running: () -> Boolean = { true }) { while (running()) round() }
}
