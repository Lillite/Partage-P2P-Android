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

    /** The addresses in use at the start. */
    @Synchronized
    fun start(live: Set<InetAddress>) {
        last = live
        lost = false
    }

    /** The phone has no network any more. */
    @Synchronized
    fun lost() {
        if (lost) return
        lost = true
        lostAt = now()
    }

    /** The phone is on the network whose addresses are [live] (empty: unknown). Null: nothing was cut. */
    @Synchronized
    fun moved(live: Set<InetAddress>): Move? {
        val before = last
        val wasLost = lost
        val away = if (wasLost) now() - lostAt else 0L
        lost = false
        if (live.isNotEmpty()) last = live
        val v4 = wasLost || gone<Inet4Address>(before, live)
        val v6 = wasLost || gone<Inet6Address>(before, live)
        if (!v4 && !v6) return null
        return Move(live, v4, v6, (away / 1000 + MARGIN_S).coerceAtMost(MAX_S).toInt())
    }

    /** True when no address of this family was kept; a new IPv6 privacy address leaves the others. */
    private inline fun <reified T : InetAddress> gone(before: Set<InetAddress>, live: Set<InetAddress>): Boolean {
        if (live.isEmpty()) return before.isEmpty()
        // before the first change nothing is known: taken for a real one
        if (before.isEmpty()) return true
        val old = before.filterIsInstance<T>()
        return old.isNotEmpty() && old.none { it in live }
    }

    /** [windowS]: whoever was lost within that many seconds was lost with the network. */
    data class Move(val live: Set<InetAddress>, val v4: Boolean, val v6: Boolean, val windowS: Int)

    private companion object {
        /** A weak Wi-Fi loses its peers a while before Android drops it. */
        const val MARGIN_S = 30L
        const val MAX_S = 3_600L
    }
}
