package fr.lillite.partage.ed2k

/** How long we could be reached, and how, since eMule started (ms): the measures of AE-1, TM-2 and TM-8. */
data class ReachStats(
    val total: Long = 0,
    /** Logged in to the main server with a high ID, or a low one. */
    val highId: Long = 0,
    val lowId: Long = 0,
    /** A low ID while Kad reached our TCP port: what [HighIdRetry] is there to shorten. */
    val lowIdPortOpen: Long = 0,
    /** Our TCP port closed to Kad nodes, and of that, while our UDP port was open. */
    val tcpClosed: Long = 0,
    val tcpClosedUdpOpen: Long = 0,
) {
    val directShare: Int get() = if (tcpClosed <= 0) 0 else (tcpClosedUdpOpen * 100 / tcpClosed).toInt()
}

/** Adds up [ReachStats], sampled about every second. */
class ReachTimes {
    private var last = 0L

    @Volatile var stats = ReachStats()
        private set

    /** [highId]: null without a server; [tcpClosed]: null while Kad does not know. */
    fun sample(now: Long, highId: Boolean?, tcpClosed: Boolean?, udpOpen: Boolean) {
        val d = now - last
        val first = last == 0L
        last = now
        // the phone slept, or its clock moved: that time says nothing
        if (first || d !in 1..MAX_GAP) return
        val s = stats
        stats = ReachStats(
            total = s.total + d,
            highId = s.highId + if (highId == true) d else 0,
            lowId = s.lowId + if (highId == false) d else 0,
            lowIdPortOpen = s.lowIdPortOpen + if (highId == false && tcpClosed == false) d else 0,
            tcpClosed = s.tcpClosed + if (tcpClosed == true) d else 0,
            tcpClosedUdpOpen = s.tcpClosedUdpOpen + if (tcpClosed == true && udpOpen) d else 0,
        )
    }

    private companion object {
        const val MAX_GAP = 60_000L
    }
}

/**
 * TM-8: when to try again for a high ID on a server that gave a low one. Servers test the port at
 * login only, so a port opened later stays unknown to them. The port is first checked by Kad,
 * which costs the server nothing; only when Kad reaches it is the server logged in to again, after
 * 2, 10, 30 then 60 minutes, and never again after [MAX_TRIES] logins in vain on the same server.
 */
class HighIdRetry {
    enum class Step { NONE, CHECK_PORT, RECONNECT }

    private var server: String? = null
    private var since = 0L
    private var tries = 0
    private var checks = 0
    private var checkedAt = 0L

    /** Logins made for nothing on this server so far. */
    val tried: Int get() = tries

    /**
     * Called every second. [server]: the main server, null when none is logged in; [portOpen]: Kad's
     * last word (null: unknown); [kad]: Kad can check at all.
     */
    @Suppress("ReturnCount") // the steps of the wait, in order
    fun step(now: Long, server: String?, highId: Boolean, portOpen: Boolean?, kad: Boolean): Step {
        if (server == null) return Step.NONE // logging in: the count goes on
        if (highId || server != this.server) {
            this.server = server
            since = now
            tries = 0
            checks = 0
            checkedAt = 0
            return Step.NONE
        }
        if (!kad || tries >= MAX_TRIES) return Step.NONE
        val due = since + WAITS[minOf(checks, WAITS.size - 1)]
        if (checkedAt == 0L) {
            if (now < due - CHECK_LEAD) return Step.NONE
            checkedAt = now
            return Step.CHECK_PORT
        }
        if (now < maxOf(due, checkedAt + CHECK_LEAD)) return Step.NONE
        checkedAt = 0
        checks++
        since = now
        if (portOpen != true) return Step.NONE
        tries++
        return Step.RECONNECT
    }

    /** Another network, another box: everything may have changed. */
    fun reset() { server = null }

    companion object {
        val WAITS = longArrayOf(2 * 60_000L, 10 * 60_000L, 30 * 60_000L, 60 * 60_000L)

        /** Kad's check takes up to a minute. */
        const val CHECK_LEAD = 65_000L
        const val MAX_TRIES = 4
    }
}
