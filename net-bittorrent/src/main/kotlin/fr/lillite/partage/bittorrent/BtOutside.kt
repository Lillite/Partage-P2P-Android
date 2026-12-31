package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.net.OutsidePort
import fr.lillite.partage.core.net.OutsideWays
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface

/**
 * TM-11 for BitTorrent: the TCP port opened without the box. No server says whether our port is
 * open, as eMule's do: the outside test service is asked, once per network and port.
 */
internal class BtOutside(private val ways: OutsideWays, private val target: () -> Target?, private val network: () -> Int, log: (String) -> Unit) {
    /** [port] is listened on; [outer] is the one others would use, another when the box moved it. */
    class Target(val port: Int, val outer: Int, val bind: InetAddress?, val surelyClosed: Boolean)

    private data class Place(val network: Int, val port: Int)

    /** What the test said of the listening port, and where; [since] when that place was first seen. */
    private class Seen(val place: Place, val since: Long) {
        var open: Boolean? = null
        var askedAt = 0L
    }

    private var seen: Seen? = null

    /** The public port the session announces, 0: the listening one. Under the engine's lock. */
    var announced = 0
        private set

    /** Connections that came in while the port was open without the box. */
    @Volatile var incoming = 0L
        private set
    private var lastTotal = 0L

    val port = OutsidePort(
        "BitTorrent",
        object : OutsidePort.How {
            override fun localPort() = target()?.port
            override fun bind() = target()?.bind
            override fun reachable() = target()?.let(::tested)
            override fun servers() = ways.servers
            override fun ours() = OutsidePort.ownAddresses()
            override fun test(public: InetSocketAddress) = ways.test(public.port, bind(), public.address)
        },
        log, ways.times,
    )

    /** Only on the opening's own thread. */
    private fun tested(t: Target): Boolean? {
        if (t.surelyClosed) return false
        val place = Place(network(), t.outer)
        val now = System.nanoTime() / 1_000_000
        val s = seen?.takeIf { it.place == place } ?: Seen(place, now).also { seen = it }
        val due = now - s.since >= ways.settleMs && (s.askedAt == 0L || now - s.askedAt >= ASK_AGAIN_MS)
        if (s.open == null && due) {
            s.askedAt = now
            s.open = ways.test(t.outer, t.bind, null)
        }
        return s.open
    }

    /** Follows the setting; [total] is the session's count of incoming connections. True when [announced] changed. */
    fun step(on: Boolean, total: Long): Boolean {
        if (on) port.start() else port.stop()
        if (announced > 0 && total > lastTotal) incoming += total - lastTotal
        lastTotal = total
        val now = port.port ?: 0
        if (now == announced) return false
        announced = now
        return true
    }

    /** The old port is no longer announced. True when it was another than the listening one. */
    fun networkChanged(): Boolean {
        port.networkChanged()
        return forget()
    }

    fun stop() {
        port.stop()
        forget()
    }

    private fun forget(): Boolean = (announced != 0).also { announced = 0 }

    companion object {
        /** The test service had no answer: not asked again before. */
        private const val ASK_AGAIN_MS = 600_000L

        /** The IPv4 address of what the user chose to listen on: an address, or a network interface. */
        fun addressOf(chosen: String): InetAddress? = runCatching {
            if (chosen.all { it.isDigit() || it == '.' }) return InetAddress.getByName(chosen)
            NetworkInterface.getByName(chosen)?.inetAddresses?.asSequence()?.firstOrNull { it is Inet4Address }
        }.getOrNull()
    }
}
