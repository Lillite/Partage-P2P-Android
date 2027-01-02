package fr.lillite.partage.core.net

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * What changed between two networks of the phone (CX-65): which addresses are gone, and since when
 * nothing could be reached. The engines then know which peers were lost with the network, not
 * through their own fault, and call those again at once.
 *
 * [now] is a clock in ms that never jumps.
 */
class NetworkMove(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private var last: Set<InetAddress> = emptySet()
    private var lostAt = 0L
    private var lost = false
    private var replaced = false

    /** The addresses in use at the start. */
    @Synchronized
    fun start(live: Set<InetAddress>) {
        last = live
        lost = false
        replaced = false
    }

    /** The phone has no network any more. */
    @Synchronized
    fun lost() {
        if (lost) return
        lost = true
        lostAt = now()
    }

    /** Another network took the place of the one before, which may have had the same addresses (a VPN's, a box's). */
    @Synchronized
    fun replaced() { replaced = true }

    /** The phone is on the network whose addresses are [live] (empty: unknown). Null: nothing was cut. */
    @Synchronized
    fun moved(live: Set<InetAddress>): Move? {
        // still no network: the loss goes on, and nobody could be called
        if (live.isEmpty() && (lost || last.isNotEmpty())) return null
        val before = last
        val wasLost = lost
        val all = lost || replaced
        val away = if (wasLost) now() - lostAt else 0L
        lost = false
        replaced = false
        last = live
        val v4 = all || gone<Inet4Address>(before, live)
        val v6 = all || gone<Inet6Address>(before, live)
        if (!v4 && !v6) return null
        // the same address on another network: what left from it is dead all the same
        val trusted = if (live.isEmpty()) null else if (all) live - before else live
        return Move(trusted, v4, v6, (away / 1000 + MARGIN_S).coerceAtMost(MAX_S).toInt())
    }

    /** True when no address of this family was kept; a new IPv6 privacy address leaves the others. */
    private inline fun <reified T : InetAddress> gone(before: Set<InetAddress>, live: Set<InetAddress>): Boolean {
        // before the first change nothing is known: taken for a real one
        if (before.isEmpty()) return true
        val old = before.filterIsInstance<T>()
        return old.isNotEmpty() && old.none { it in live }
    }

    /**
     * [trusted]: a connection leaving from any other address is dead (null: nothing is known of them).
     * [windowS]: whoever was lost within that many seconds was lost with the network.
     */
    data class Move(val trusted: Set<InetAddress>?, val v4: Boolean, val v6: Boolean, val windowS: Int)

    companion object {
        /**
         * On an IPv6-only mobile network, Android gives the apps a translated IPv4 address (464XLAT,
         * 192.0.0.0/29) that it does not list with those of the network: taken from [device], every
         * address of the phone, when [live] has no IPv4. Without it, each IPv4 connection would look dead.
         */
        fun withTranslated(live: Set<InetAddress>, device: () -> Collection<InetAddress>): Set<InetAddress> {
            if (live.isEmpty() || live.any { it is Inet4Address }) return live
            return live + device().filter { a -> a is Inet4Address && a.address.let { it[0] == 192.toByte() && it[1].toInt() == 0 && it[2].toInt() == 0 && it[3] in 0..7 } }
        }

        /** A weak Wi-Fi loses its peers a while before Android drops it. */
        private const val MARGIN_S = 30L
        private const val MAX_S = 3_600L
    }
}
