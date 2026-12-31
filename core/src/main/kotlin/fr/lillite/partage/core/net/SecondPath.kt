package fr.lillite.partage.core.net

/**
 * VT-T15: the mobile network used beside the Wi-Fi, as the BitTorrent engine takes it (native patch
 * 0025). [network]: the handle Android gives the network, or a local address (tests on a computer).
 */
data class SecondPath(
    val network: String,
    val v4: Boolean = true,
    val v6: Boolean = true,
    /** Percent of the outgoing connections that try it. */
    val share: Int = PathShare.START,
    val maxConnections: Int = MAX_CONNECTIONS,
) {
    /** The engine's setting; empty when no address family is there. */
    val setting: String
        get() {
            val families = (if (v4) "4" else "") + (if (v6) "6" else "")
            return if (families.isEmpty() || network.isBlank()) "" else "$network $families ${share.coerceIn(1, 99)} ${maxConnections.coerceAtLeast(1)}"
        }

    companion object {
        /** A mobile operator shares its ports among its customers: never the thousands a box can carry. */
        const val MAX_CONNECTIONS = 200
    }
}

/** Why the second network is not used, the most serious first: the first true one is shown. */
enum class SecondPathHold {
    OFF, KILL_SWITCH, VPN, WIFI_ONLY, OWN_ROUTE, NO_WIFI, ROAMING, DAY_LIMIT, MONTH_LIMIT, HOT, BATTERY, RESTING, DATA_SAVER, NOTHING, NO_MOBILE;

    /** What costs the phone, not a rule: comes back only after a rest (P11). */
    val needsRest: Boolean get() = this == HOT || this == BATTERY
}

/** What the phone and the settings say at one moment. */
data class SecondPathFacts(
    val on: Boolean,
    /** Any VPN on the phone, even one that leaves this app out. */
    val vpn: Boolean = false,
    /** Every network is stopped until the VPN is back. */
    val killSwitch: Boolean = false,
    val wifiOnly: Boolean = false,
    /** A proxy, a chosen interface or the anonymous mode: BitTorrent has its own way out. */
    val ownRoute: Boolean = false,
    /** The usual network is a Wi-Fi or a cable, without a data limit. */
    val onWifi: Boolean = true,
    val roaming: Boolean = false,
    val dayFull: Boolean = false,
    val monthFull: Boolean = false,
    val hot: Boolean = false,
    val batteryPercent: Int = 100,
    val charging: Boolean = false,
    val dataSaver: Boolean = false,
    /** A public torrent, its file list known, is downloading. */
    val work: Boolean = true,
) {
    /** Everything but the mobile network itself, which is only asked for when this says null. */
    fun hold(): SecondPathHold? = RULES.firstOrNull { (_, holds) -> holds(this) }?.first

    companion object {
        const val LOW_BATTERY = 20

        /** In the order of [SecondPathHold]: the first that holds is the one shown. */
        private val RULES: List<Pair<SecondPathHold, (SecondPathFacts) -> Boolean>> = listOf(
            SecondPathHold.OFF to { !it.on },
            SecondPathHold.KILL_SWITCH to { it.killSwitch },
            SecondPathHold.VPN to { it.vpn },
            SecondPathHold.WIFI_ONLY to { it.wifiOnly },
            SecondPathHold.OWN_ROUTE to { it.ownRoute },
            SecondPathHold.NO_WIFI to { !it.onWifi },
            SecondPathHold.ROAMING to { it.roaming },
            SecondPathHold.DAY_LIMIT to { it.dayFull },
            SecondPathHold.MONTH_LIMIT to { it.monthFull },
            SecondPathHold.HOT to { it.hot },
            SecondPathHold.BATTERY to { !it.charging && it.batteryPercent in 0 until LOW_BATTERY },
            SecondPathHold.DATA_SAVER to { it.dataSaver },
            SecondPathHold.NOTHING to { !it.work },
        )
    }
}

/** P11: after heat or a low battery, [restMs] of calm before the mobile network is asked for again. */
class SecondPathRest(private val restMs: Long = REST_MS) {
    private var until: Long? = null

    /** [hold] as it stands at [now] (a clock that never goes back), the rest included. */
    @Synchronized fun step(hold: SecondPathHold?, now: Long): SecondPathHold? {
        if (hold?.needsRest == true) until = now + restMs
        val end = until ?: return hold
        if (now >= end) {
            until = null
            return hold
        }
        return hold ?: SecondPathHold.RESTING
    }

    /** Switched off then on by hand: the user decides. */
    @Synchronized fun forget() { until = null }

    companion object {
        const val REST_MS = 5 * 60_000L
    }
}

/**
 * M11: the share of the new connections given to the mobile network follows what one connection
 * brings on each: a network whose connections are faster still has room, so it gets more of them.
 */
class PathShare(private val everyMs: Long = 10_000L) {
    @Volatile var share: Int = START
        private set
    private var lookedAt: Long? = null

    /** Rates in bytes per second; true when [share] changed. */
    fun step(now: Long, wifiRate: Long, wifiPeers: Int, mobileRate: Long, mobilePeers: Int): Boolean {
        val last = lookedAt
        if (last != null && now - last < everyMs) return false
        lookedAt = now
        // too few on one side, or nothing moving: no opinion
        if (last == null || minOf(wifiPeers, mobilePeers) < FEW || wifiRate + mobileRate < SLOW) return false
        val wifiEach = wifiRate.toDouble() / wifiPeers
        val mobileEach = mobileRate.toDouble() / mobilePeers
        val next = when {
            mobileEach > wifiEach * MARGIN -> share + STEP
            wifiEach > mobileEach * MARGIN -> share - STEP
            else -> share
        }.coerceIn(LEAST, MOST)
        return (next != share).also { share = next }
    }

    /** Another Wi-Fi or another mobile network: what was learnt no longer holds. */
    fun reset() {
        share = START
        lookedAt = null
    }

    companion object {
        const val START = 50
        const val LEAST = 20
        const val MOST = 80
        private const val STEP = 5
        private const val MARGIN = 1.25
        private const val FEW = 5
        private const val SLOW = 100_000L
    }
}
