package fr.lillite.partage.tribler.tunnels

/**
 * LH-16: what the user lets us do for the other Tribler users. Both off by default: we then use the
 * network without carrying anyone (a CREATE asked of us is ignored by the engine itself).
 */
data class RelayRules(
    /** Relay others' circuits (Tribler's « relay » and « speed test » flags). */
    val relay: Boolean = false,
    /** Also be an exit: others' traffic leaves from our address (Tribler's BitTorrent, IPv8 and HTTP exits). */
    val exit: Boolean = false,
    /** Only on Wi-Fi (or Ethernet) and while charging. */
    val wifiAndChargingOnly: Boolean = true,
    /** Ceiling of what we carry for others, KiB/s on average over a minute; 0: none. */
    val ceilingKiB: Int = DEFAULT_CEILING_KIB,
) {
    companion object {
        const val DEFAULT_CEILING_KIB = 512
    }
}

/** Why we carry nothing for others right now, for the screen (null: we do what the rules allow). */
enum class RelayHold { OFF, NOT_WIFI, NOT_CHARGING, CEILING }

/**
 * LH-16: the flags we announce and give the engine, from the rules, the network and the charger, and
 * from the traffic we carried for others lately: above the ceiling we stop taking circuits for
 * [COOL_DOWN_MS] (those open finish their life; the engine takes no new one without flags).
 */
class RelayPolicy {
    private var lastTotal = -1L
    private var lastAt = 0L
    /** (start of the interval, its bytes): the average is taken over the time the samples really cover. */
    private val samples = ArrayDeque<Pair<Long, Long>>()
    private var heldUntil = 0L

    @Volatile var hold: RelayHold? = RelayHold.OFF
        private set

    /** Average bytes per second carried for others over the last minute. */
    @Volatile var carriedPerSecond: Long = 0
        private set

    @Synchronized
    fun flags(rules: RelayRules, onWifi: Boolean, charging: Boolean, counts: TunnelCounts, now: Long): Int {
        sample(counts.relayBytes + counts.exitBytes, now)
        val wanted = (if (rules.relay || rules.exit) TunnelFlags.RELAY or TunnelFlags.SPEED_TEST else 0) or
            (if (rules.exit) TunnelFlags.EXIT_BT or TunnelFlags.EXIT_IPV8 or TunnelFlags.EXIT_HTTP else 0)
        val ceiling = rules.ceilingKiB.toLong() * 1024
        if (ceiling > 0 && carriedPerSecond > ceiling) heldUntil = now + COOL_DOWN_MS
        hold = when {
            wanted == 0 -> RelayHold.OFF
            rules.wifiAndChargingOnly && !onWifi -> RelayHold.NOT_WIFI
            rules.wifiAndChargingOnly && !charging -> RelayHold.NOT_CHARGING
            ceiling > 0 && now < heldUntil -> RelayHold.CEILING
            else -> null
        }
        return if (hold == null) wanted else 0
    }

    /**
     * The engine's sums only cover what is open now: after a drop (a circuit closed) only what the open
     * circuits carry counts (at most their total), never a negative amount.
     */
    private fun sample(total: Long, now: Long) {
        if (lastTotal >= 0 && now > lastAt) samples.addLast(lastAt to if (total >= lastTotal) total - lastTotal else total)
        lastTotal = total
        lastAt = now
        // an interval is kept while it ends inside the window; the span starts where the oldest one starts
        while (samples.size > 1 && samples[1].first <= now - WINDOW_MS) samples.removeFirst()
        val span = (now - (samples.firstOrNull()?.first ?: now)).coerceAtLeast(MIN_SPAN_MS)
        carriedPerSecond = samples.sumOf { it.second } * 1000 / span
    }

    companion object {
        const val WINDOW_MS = 60_000L
        const val COOL_DOWN_MS = 5 * 60_000L
        private const val MIN_SPAN_MS = 5_000L
    }
}
