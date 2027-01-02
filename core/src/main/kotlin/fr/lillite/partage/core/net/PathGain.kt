package fr.lillite.partage.core.net

/**
 * E3, « Mesurer le gain »: one minute on the Wi-Fi alone, one minute on both, on the same downloads.
 * The start of each minute is left out: connections close, open and speed up. Pure: the caller
 * gives the clock, the bytes received so far and whether the second network may run.
 */
class PathGain(private val phaseMs: Long = 60_000L, private val settleMs: Long = 15_000L) {
    sealed interface State {
        data object Idle : State

        /** [both]: the second minute; [leftMs]: until the end of this one. */
        data class Running(val both: Boolean, val leftMs: Long) : State

        /** Mean rates in bytes per second. */
        data class Done(val wifiRate: Long, val bothRate: Long, val mobileRate: Long) : State {
            /** Percent gained (negative: slower); null when the Wi-Fi alone received nothing. */
            val gain: Int? get() = if (wifiRate <= 0) null else ((bothRate - wifiRate) * 100 / wifiRate).toInt()
        }

        /** [why] null: too little was received to say anything, or ([fewMobile]) too few people answered through the second network. */
        data class Stopped(val why: SecondPathHold?, val fewMobile: Boolean = false) : State
    }

    @Volatile var state: State = State.Idle
        private set

    /** The second network must stay out during the first minute. */
    val wifiAlone: Boolean get() = (state as? State.Running)?.both == false

    private var phaseAt = 0L
    private var markAt: Long? = null
    private var markTotal = 0L
    private var markMobile = 0L
    private var wifiRate = 0L
    private var mobilePeers = 0L
    private var looks = 0

    @Synchronized fun start(now: Long) {
        phaseAt = now
        markAt = null
        state = State.Running(both = false, leftMs = phaseMs)
    }

    @Synchronized fun cancel() { state = State.Idle }

    /**
     * [total]: every byte received; [mobile]: those by the second network, with [peers] connected. [hold]: what keeps it from
     * running, [wifiAlone] left out; [NO_MOBILE][SecondPathHold.NO_MOBILE] while it is only being asked for.
     */
    @Synchronized fun step(now: Long, total: Long, mobile: Long, hold: SecondPathHold?, peers: Int) {
        val running = state as? State.Running ?: return
        val waiting = hold == SecondPathHold.NO_MOBILE && now - phaseAt < if (running.both) settleMs else Long.MAX_VALUE
        if (hold != null && !waiting) {
            state = State.Stopped(hold)
            return
        }
        // a counter that went back: the engine restarted
        if (markAt != null && total < markTotal) {
            state = State.Stopped(null)
            return
        }
        if (markAt != null) {
            mobilePeers += peers
            looks++
        }
        advance(running, now, total, mobile)
    }

    private fun advance(running: State.Running, now: Long, total: Long, mobile: Long) {
        val spent = now - phaseAt
        if (markAt == null && spent >= settleMs) {
            markAt = now
            markTotal = total
            markMobile = mobile
            mobilePeers = 0
            looks = 0
        }
        if (spent < phaseMs) {
            state = running.copy(leftMs = phaseMs - spent)
            return
        }
        val ms = (now - (markAt ?: now)).coerceAtLeast(1)
        // the phone slept through it, or nearly: two readings side by side say nothing
        if (ms < (phaseMs - settleMs) / 2) {
            state = State.Stopped(null)
            return
        }
        val rate = (total - markTotal) * 1000 / ms
        if (!running.both) {
            wifiRate = rate
            phaseAt = now
            markAt = null
            state = State.Running(both = true, leftMs = phaseMs)
        } else {
            state = when {
                wifiRate + rate < LEAST -> State.Stopped(null)
                mobilePeers < looks.toLong() * FEW_PEERS -> State.Stopped(null, fewMobile = true)
                else -> State.Done(wifiRate, rate, (mobile - markMobile) * 1000 / ms)
            }
        }
    }

    companion object {
        /** Below 50 kB/s in all, the sources are measured, not the networks. */
        private const val LEAST = 50_000L

        /** On average during the second minute: with fewer, the second network was hardly tried. */
        private const val FEW_PEERS = 3
    }
}
