package fr.lillite.partage.bittorrent

/**
 * Automatic upload limit from latency (OPT-3, like BiglyBT's AutoSpeed and µTorrent's): when
 * sending fills the uplink, packets wait in the modem's queue, the acknowledgements of our own
 * downloads wait with them, and every transfer slows down. The round-trip time to DHT nodes
 * shows that queue: it climbs far above its value on an idle line. The limit is then lowered
 * until the delay falls back, and raised again slowly while the delay stays low.
 *
 * The idle-line delay (the baseline) comes from moments when little is sent. When there has
 * been none for a while, a short probe holds the upload at [floor] for a few seconds to get one.
 *
 * It only limits what we send to the point where the line stops choking and never goes below
 * [floor], so sharing goes on. Times are in milliseconds, rates in bytes per second.
 */
class AutoUpload(
    private val floor: Int = 16 * 1024,
    /** Extra delay that means "the uplink queue is filling". */
    private val highDelta: Int = 150,
    /** Extra delay under which the line is considered free. */
    private val lowDelta: Int = 50,
) {
    /** Limit chosen by the controller; 0 = none. */
    var limit: Int = 0
        private set

    /** Delay of the idle line, from the quiet samples of the last [BASELINE_WINDOW_MS]. */
    var baseline: Int? = null
        private set

    private val quiet = ArrayDeque<Pair<Long, Int>>()
    private var lastChange = 0L
    private var probeUntil = 0L
    private var limitBeforeProbe = 0

    /** Whether a probe is holding the upload down right now. */
    val probing: Boolean get() = probeUntil != 0L

    /** The limit to apply: the probe's while one runs. */
    val applied: Int get() = if (probing) floor else limit

    /**
     * One step, every couple of seconds. [rtt] is the median of the latest pings (null if none
     * came back), [upload] what is being sent now. Returns the limit to apply (0 = none).
     */
    fun step(now: Long, rtt: Int?, upload: Int): Int {
        while (quiet.isNotEmpty() && now - quiet.first().first > BASELINE_WINDOW_MS) quiet.removeFirst()
        if (probing) {
            // The queue needs a moment to drain; the end of the probe gives the idle delay.
            if (rtt != null && now >= probeUntil - PROBE_MS / 2) quiet.addLast(now to rtt)
            if (now >= probeUntil) { probeUntil = 0; limit = limitBeforeProbe; lastChange = now }
            baseline = quiet.minOfOrNull { it.second }
            return applied
        }
        if (rtt == null) return applied
        if (upload < 2 * floor) quiet.addLast(now to rtt)
        baseline = quiet.minOfOrNull { it.second }
        val base = baseline
        if (base == null) {
            // Never seen the line idle: measure it once now (only worth it if we send a lot).
            if (upload > 4 * floor) { limitBeforeProbe = limit; probeUntil = now + PROBE_MS }
            return applied
        }
        val extra = rtt - base
        when {
            extra > highDelta && upload > floor -> {
                // Queue filling: below what actually got out, so the queue drains.
                val from = if (limit == 0) upload else minOf(limit, maxOf(upload, floor))
                limit = maxOf(floor, (from * 0.8).toInt())
                lastChange = now
            }
            limit != 0 && extra < lowDelta && upload >= limit * 0.8 && now - lastChange >= RAISE_EVERY_MS -> {
                // Free line and we use what we have: try a little more.
                limit = (limit * 1.1).toInt() + 2 * 1024
                lastChange = now
            }
        }
        return applied
    }

    /** Back to no limit (option turned off, network changed: the new line is another story). */
    fun reset() { limit = 0; quiet.clear(); lastChange = 0; probeUntil = 0; baseline = null }

    companion object {
        const val BASELINE_WINDOW_MS = 10 * 60_000L
        const val RAISE_EVERY_MS = 6_000L
        const val PROBE_MS = 8_000L
    }
}
