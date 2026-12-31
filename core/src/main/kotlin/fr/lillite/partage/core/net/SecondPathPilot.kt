package fr.lillite.partage.core.net

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The BitTorrent engine, as the pilot uses it. */
interface SecondPathEngine {
    /** Counted since the engine started, TCP/IP headers included. */
    data class Counts(
        val received: Long = 0,
        val sent: Long = 0,
        val peers: Int = 0,
        val refused: Long = 0,
        val totalReceived: Long = 0,
        val totalPeers: Int = 0,
    )

    val counts: Counts

    /** Null: closes at once whatever went through the second network. */
    fun use(path: SecondPath?)
}

/** Android's mobile network beside the Wi-Fi. */
interface MobileNetwork {
    /** The network, once Android gave it; null before, or when it went away. */
    val path: SecondPath?

    /** Asks for it (nothing when already asked). */
    fun request()

    /** Gives it back: Android may switch the mobile data off again. */
    fun release()
}

/** What the page, the diagnostic and the notification show. */
data class SecondPathState(
    /** Null: in use. */
    val hold: SecondPathHold? = SecondPathHold.OFF,
    val wifiRate: Long = 0,
    val mobileRate: Long = 0,
    val peers: Int = 0,
    val refused: Long = 0,
    val share: Int = PathShare.START,
    val used: MobileBudget.State = MobileBudget.State(),
    val gain: PathGain.State = PathGain.State.Idle,
)

/**
 * VT-T15: decides, every two seconds and at each change of network, whether BitTorrent uses the
 * mobile network beside the Wi-Fi. Pure: the phone, the engine, the clock and the storage come from
 * outside. The engine always lets go of the network before it is given back.
 */
class SecondPathPilot(
    private val facts: () -> SecondPathFacts,
    /** Megabytes a day and a month; 0: no limit. */
    private val limits: () -> Pair<Int, Int>,
    private val engine: SecondPathEngine,
    private val mobile: MobileNetwork,
    private val budget: MobileBudget = MobileBudget(),
    private val notices: LimitNotices = LimitNotices(),
    private val save: (MobileBudget.State, Set<String>) -> Unit = { _, _ -> },
    private val tell: (SecondPathHold) -> Unit = {},
    private val clock: () -> Long,
    private val rest: SecondPathRest = SecondPathRest(),
    private val share: PathShare = PathShare(),
    private val gain: PathGain = PathGain(),
) {
    private class Sample(val at: Long, val total: Long, val mobile: Long)

    private val _state = MutableStateFlow(SecondPathState(used = budget.now()))
    val state: StateFlow<SecondPathState> = _state.asStateFlow()

    private var last = SecondPathEngine.Counts()
    private val samples = ArrayDeque<Sample>()
    private var network: String? = null
    private var carriedDown = 0L
    private var carriedUp = 0L

    @Synchronized fun step() {
        val now = clock()
        val counts = engine.counts
        count(counts)
        val (wifiRate, mobileRate) = rates(now, counts)
        val hold = decide(now)
        gain.step(now, counts.totalReceived, counts.received, hold)
        val path = if (hold == null && !gain.wifiAlone) mobile.path else null
        follow(path, now, wifiRate, mobileRate, counts)
        engine.use(path?.copy(share = share.share))
        if (hold != null && hold != SecondPathHold.NO_MOBILE) mobile.release()
        warn(hold)
        _state.value = SecondPathState(hold, wifiRate, mobileRate, counts.peers, counts.refused, share.share, budget.now(), gain.state)
    }

    /** E3: the state says how it goes; false when something keeps the mobile network out. */
    @Synchronized fun measure(): Boolean {
        step()
        if (_state.value.hold.let { it != null && it != SecondPathHold.NO_MOBILE }) return false
        gain.start(clock())
        step()
        return true
    }

    @Synchronized fun stopMeasure() {
        gain.cancel()
        step()
    }

    /** Received and sent by the mobile network since the last call, for the history of the traffic. */
    @Synchronized fun takeCarried(): Pair<Long, Long> = (carriedDown to carriedUp).also {
        carriedDown = 0
        carriedUp = 0
    }

    private fun decide(now: Long): SecondPathHold? {
        val (day, month) = limits()
        val hold = facts().copy(dayFull = budget.dayFull(day), monthFull = budget.monthFull(month)).hold()
        if (hold == SecondPathHold.OFF) rest.forget()
        val held = rest.step(hold, now)
        if (held != null) return held
        mobile.request()
        return if (mobile.path == null) SecondPathHold.NO_MOBILE else null
    }

    private fun count(c: SecondPathEngine.Counts) {
        val used = c.received + c.sent
        val before = last.received + last.sent
        // less than before: the engine started again, its counters too
        val more = if (used < before) used else used - before
        if (more <= 0) {
            last = c
            return
        }
        carriedDown += if (used < before) c.received else c.received - last.received
        carriedUp += if (used < before) c.sent else c.sent - last.sent
        last = c
        save(budget.add(more), notices.saved())
    }

    /** Received per second over the last few steps, the engine's counters moving every two seconds. */
    private fun rates(now: Long, c: SecondPathEngine.Counts): Pair<Long, Long> {
        val previous = samples.lastOrNull()
        if (previous != null && (c.totalReceived < previous.total || c.received < previous.mobile)) samples.clear()
        samples.addLast(Sample(now, c.totalReceived, c.received))
        while (samples.size > WINDOW) samples.removeFirst()
        val first = samples.first()
        val ms = now - first.at
        if (ms <= 0) return 0L to 0L
        val total = (c.totalReceived - first.total) * 1000 / ms
        val second = (c.received - first.mobile) * 1000 / ms
        return (total - second).coerceAtLeast(0) to second
    }

    private fun follow(path: SecondPath?, now: Long, wifiRate: Long, mobileRate: Long, c: SecondPathEngine.Counts) {
        if (path == null) return
        if (path.network != network) {
            network = path.network
            share.reset()
        }
        share.step(now, wifiRate, c.totalPeers - c.peers, mobileRate, c.peers)
    }

    private fun warn(hold: SecondPathHold?) {
        val (day, month) = limits()
        val used = budget.now()
        if (!notices.shouldTell(hold, used, day, month)) return
        save(used, notices.saved())
        tell(hold!!)
    }

    private companion object {
        const val WINDOW = 5
    }
}
