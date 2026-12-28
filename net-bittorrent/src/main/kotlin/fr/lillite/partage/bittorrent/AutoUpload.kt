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
 * The same delay also climbs when it is the download that fills the line (or the Wi-Fi): lowering
 * the upload then changes nothing. When the upload fell and the delay did not follow while a
 * download runs, the cut is undone and the controller stands aside for a while ([HOLD_MS], doubled
 * each time in a row up to [HOLD_MAX_MS], ended with the download): sending less gains nothing and the peers that answer
 * tit for tat would send less too.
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

    /** One reading taken while the line is choked: what was sent, the extra delay, the limit before it was lowered. */
    private class Choked(val upload: Int, val extra: Int, val limitBefore: Int)

    private val choked = ArrayDeque<Choked>()
    private var holdUntil = 0L
    private var holdExtra = 0
    private var holdMs = HOLD_MS
    private var slowDownloads = 0
    private var atFloor = 0

    /** The delay is not ours: the limit is not lowered until this ends (or the delay climbs further). */
    val holding: Boolean get() = holdUntil != 0L

    /** Whether a probe is holding the upload down right now. */
    val probing: Boolean get() = probeUntil != 0L

    /** The limit to apply: the probe's while one runs. */
    val applied: Int get() = if (probing) floor else limit

    /**
     * One step, every couple of seconds. [rtt] is the median of the latest pings (null if none
     * came back), [upload] what is being sent now, [download] what is being
     * received. Returns the limit to apply (0 = none).
     */
    fun step(now: Long, rtt: Int?, upload: Int, download: Int = 0): Int {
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
        if (!standAside(now, extra, upload, download)) adjust(now, extra, upload)
        return applied
    }

    /** Lowers or raises the limit from this reading. */
    private fun adjust(now: Long, extra: Int, upload: Int) {
        val free = if (holding) holdExtra + lowDelta else lowDelta
        when {
            extra > highDelta && upload > floor && !holding -> {
                // Queue filling: below what actually got out, so the queue drains.
                val from = if (limit == 0) upload else minOf(limit, maxOf(upload, floor))
                limit = maxOf(floor, (from * 0.8).toInt())
                lastChange = now
            }

            limit != 0 && extra < free && upload >= limit * 0.8 && now - lastChange >= RAISE_EVERY_MS -> {
                // Free line and we use what we have: try a little more.
                limit = (limit * 1.1).toInt() + 2 * 1024
                lastChange = now
            }
        }
    }

    /** Whether the delay is not ours, from this reading and those before; true when the controller has just stood aside. */
    private fun standAside(now: Long, extra: Int, upload: Int, download: Int): Boolean {
        // a few readings in a row: one slow moment does not end the download
        slowDownloads = if (download < DOWNLOADING) slowDownloads + 1 else 0
        val holdOver = now >= holdUntil || extra > holdExtra + 2 * highDelta || slowDownloads >= 3
        if (holdOver) holdUntil = 0
        if (extra <= highDelta) {
            choked.clear()
            atFloor = 0
            if (!holding) holdMs = HOLD_MS
            return false
        }
        if (holding) return false
        choked.addLast(Choked(upload, extra, limit))
        val lowest = limit in 1..floor * 5 / 4 && download >= DOWNLOADING
        atFloor = if (lowest) atFloor + 1 else 0
        // At the floor for a minute and the line still chokes: sending less cannot help either.
        val stuck = atFloor >= FLOOR_STEPS
        if (!stuck && !notOurs(download)) {
            if (choked.size > CHOKED_STEPS) choked.removeFirst()
            return false
        }
        if (!stuck) limit = choked.first().limitBefore
        holdExtra = extra
        holdUntil = now + holdMs
        holdMs = minOf(holdMs * 2, HOLD_MAX_MS)
        choked.clear()
        atFloor = 0
        lastChange = now
        return true
    }

    /** [CHOKED_STEPS] steps ago more was sent and the delay was about the same, while we download: the upload does not make it. */
    private fun notOurs(download: Int): Boolean {
        if (choked.size <= CHOKED_STEPS || download < DOWNLOADING) return false
        val then = choked.first()
        val last = choked.last()
        return last.upload <= then.upload * 0.7 && last.extra > then.extra * 0.7
    }

    /** Back to no limit (option turned off, network changed: the new line is another story). */
    fun reset() {
        limit = 0
        quiet.clear()
        lastChange = 0
        probeUntil = 0
        baseline = null
        choked.clear()
        holdUntil = 0
        holdMs = HOLD_MS
        slowDownloads = 0
        atFloor = 0
    }

    companion object {
        const val BASELINE_WINDOW_MS = 10 * 60_000L
        const val RAISE_EVERY_MS = 6_000L
        const val PROBE_MS = 8_000L

        /** Steps of 2 s between the two readings compared: enough for a modem's queue of 2 s to drain. */
        const val CHOKED_STEPS = 6

        /** Steps spent at the floor, the line still choked by a download, before trying more again. */
        const val FLOOR_STEPS = 30

        /** Bytes per second from which a download may be what fills the line. */
        const val DOWNLOADING = 64 * 1024
        const val HOLD_MS = 60_000L
        const val HOLD_MAX_MS = 10 * 60_000L
    }
}
