package fr.lillite.partage.core.net

import java.io.File
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.ServerSocket

/**
 * CX-61: one way to draw a new listening port for every network. A drawn port stays out of:
 * - the system's dynamic range (Android and Linux: 32768–60999), where each outgoing connection
 *   takes its source port, so a port drawn there can be taken by the phone itself before we listen;
 * - the ports BitTorrent clients use by default (6881–6999), slowed down by some operators and
 *   company networks;
 * - the ports of the services that open the box or work on the Wi-Fi (UPnP 1900, NAT-PMP and PCP
 *   5351, mDNS 5353, LSD 6771), and those of I2P's own services (proxy 4444, SAM 7656, I2CP 7654,
 *   console 7070);
 * - the ports below 1024, which an app cannot listen on.
 *
 * Only a new port is drawn this way: a port already chosen, kept or typed by the user never moves.
 */
object PortDraw {
    /** The kernel's default dynamic range, used when the phone does not let us read its own. */
    val DEFAULT_DYNAMIC = 32768..60999

    /** Ports BitTorrent clients use by default, slowed down by some networks. */
    val BITTORRENT_DEFAULTS = 6881..6999

    /** The services' ports never drawn (see the class). */
    val RESERVED = setOf(1900, 4444, 5351, 5353, 6771, 7070, 7654, 7656)

    /** The phone's dynamic range, read once from the kernel (« 32768\t60999 »). */
    val dynamic: IntRange by lazy { dynamicRange() }

    /** [file] as « first last », else [DEFAULT_DYNAMIC] (unreadable, or a range that makes no sense). */
    fun dynamicRange(file: File = File("/proc/sys/net/ipv4/ip_local_port_range")): IntRange = runCatching {
        val (a, b) = file.readText().trim().split(Regex("\\s+")).map { it.toInt() }
        if (a in 1..b && b <= 65535) a..b else null
    }.getOrNull() ?: DEFAULT_DYNAMIC

    /** [port] may be drawn: not in any of the ranges the class lists. */
    fun allowed(port: Int, dynamic: IntRange = this.dynamic): Boolean =
        port in 1024..65535 && port !in dynamic && port !in BITTORRENT_DEFAULTS && port !in RESERVED

    /**
     * A port of [range] that is [allowed] (with [alsoAllowed] true, for a second port drawn with it),
     * not in [taken] (the other networks' ports) and [free] on the phone. When [range] has no such
     * port (200 draws, then every allowed port in a random order), a free one of [range] not in [taken]: a
     * port the phone may take is better than no port at all.
     */
    fun draw(
        range: IntRange,
        taken: Set<Int> = emptySet(),
        random: java.util.Random = java.util.Random(),
        free: (Int) -> Boolean = ::free,
        dynamic: IntRange = this.dynamic,
        alsoAllowed: (Int) -> Boolean = { true },
    ): Int {
        val ok = { p: Int -> allowed(p, dynamic) && alsoAllowed(p) && p !in taken }
        val count = range.last - range.first + 1
        repeat(200) {
            val p = range.first + random.nextInt(count)
            if (ok(p) && free(p)) return p
        }
        // then at random among the allowed ones (never the same first port on every phone)
        return pick(range.filter(ok), random, free)
            ?: pick(range.filter { it !in taken }, random, free)
            ?: range.first
    }

    /** A [free] port of [ports], tried in a random order. */
    private fun pick(ports: List<Int>, random: java.util.Random, free: (Int) -> Boolean): Int? =
        ports.shuffled(random).firstOrNull(free)

    /** Nothing listens on [port] in TCP nor in UDP. */
    fun free(port: Int): Boolean =
        runCatching { ServerSocket().use { it.bind(InetSocketAddress(port)) } }.isSuccess &&
            runCatching { DatagramSocket(InetSocketAddress(port)).close() }.isSuccess
}
