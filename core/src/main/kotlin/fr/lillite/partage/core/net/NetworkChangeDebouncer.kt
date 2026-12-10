package fr.lillite.partage.core.net

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Turns Android's network events into one recovery per network change (CX-4, CX-6).
 *
 * - An address change starts a wait of [fallbackMs] (the 2 s the app always waited), after which
 *   [action] runs.
 * - When Android says the new network is validated (it reaches the Internet) during that wait,
 *   [action] runs at once: no need to wait the rest of the 2 s.
 * - Events that arrive while a recovery is pending join it; one that comes less than [minGapMs]
 *   after the last recovery is held until that gap has passed (a Wi-Fi that hesitates).
 *
 * [now] and [scope] are injected so the tests can drive time.
 */
class NetworkChangeDebouncer(
    private val scope: CoroutineScope,
    private val fallbackMs: Long = 2_000,
    private val minGapMs: Long = 2_000,
    private val now: () -> Long = System::currentTimeMillis,
    private val action: suspend () -> Unit,
) {
    private var pending: Job? = null
    private var lastRun = Long.MIN_VALUE / 2

    /** Recoveries run so far (tests, journal). */
    @Volatile var runs = 0
        private set

    /** The phone's addresses changed (another network, a new prefix, a VPN). */
    @Synchronized
    fun onAddressesChanged() {
        if (pending?.isActive == true) return
        val wait = maxOf(fallbackMs, lastRun + minGapMs - now())
        pending = scope.launch {
            delay(wait)
            fire()
        }
    }

    /** Android validated the default network: a pending recovery runs now (gap kept). */
    @Synchronized
    fun onValidated() {
        val p = pending ?: return
        if (!p.isActive) return
        val gapLeft = lastRun + minGapMs - now()
        if (gapLeft > 0) return // held anyway: the pending job runs when the gap has passed
        p.cancel()
        pending = scope.launch { fire() }
    }

    private suspend fun fire() {
        synchronized(this) {
            lastRun = now()
            runs++
            // a change during the recovery below starts its own (after the gap), it is never lost
            pending = null
        }
        action()
    }
}
