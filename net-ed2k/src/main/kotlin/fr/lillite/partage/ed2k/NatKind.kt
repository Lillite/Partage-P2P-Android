package fr.lillite.partage.ed2k

import fr.lillite.partage.core.net.Stun
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress

/**
 * CX-62: how the box (or the operator, or the VPN) translates the phone's UDP traffic, measured
 * with STUN (RFC 5389 binding requests, the behaviour tests of RFC 5780 reduced to the mapping):
 * from one local socket, two different servers are asked which public address and port
 * they see.
 */
enum class NatKind {
    /** The servers see an address of the phone itself: no translation at all. */
    NONE,

    /** Both servers see the same public address and port: every peer reaches the same hole (« cône »). */
    CONE,

    /** Each server sees another public port: a hole made for one peer is useless to the others (« symétrique »). */
    SYMMETRIC,

    /** Fewer than two servers answered: nothing can be said. */
    UNKNOWN,
}

object NatKindProbe {
    /**
     * Asks the [servers] (« host:port », in order, until two different servers answer), each
     * for at most [timeoutMs], from one UDP socket. [ours] are the phone's own addresses. Blocking:
     * call it off the main thread. The servers learn only the phone's public address, as any server does.
     */
    fun probe(servers: List<String>, ours: Set<InetAddress>, timeoutMs: Int = 1_500): NatKind {
        fr.lillite.partage.core.net.NetGuard.check()
        val seen = ArrayList<Pair<InetSocketAddress, InetSocketAddress>>()
        DatagramSocket().use { s ->
            s.soTimeout = timeoutMs
            // a second answer from the same server address says nothing new of the mapping
            val targets = servers.asSequence().mapNotNull { resolve(it) }.distinct()
            for (to in targets) {
                ask(s, to)?.let { seen += to to it }
                if (seen.size >= 2) break
            }
        }
        return kindOf(seen.map { it.second }, ours)
    }

    /** The kind told by what the servers saw ([mapped], in the order they answered). */
    fun kindOf(mapped: List<InetSocketAddress>, ours: Set<InetAddress>): NatKind = when {
        mapped.any { it.address in ours } -> NatKind.NONE
        mapped.size < 2 -> NatKind.UNKNOWN
        mapped[0] == mapped[1] -> NatKind.CONE
        else -> NatKind.SYMMETRIC
    }

    private fun resolve(server: String): InetSocketAddress? = runCatching {
        val i = server.lastIndexOf(':')
        val a = InetAddress.getAllByName(server.substring(0, i).trim('[', ']')).firstOrNull { it is java.net.Inet4Address }
            ?: return null
        InetSocketAddress(a, server.substring(i + 1).toInt())
    }.getOrNull()

    private fun ask(s: DatagramSocket, to: InetSocketAddress): InetSocketAddress? {
        val tx = ByteArray(12).also { java.security.SecureRandom().nextBytes(it) }
        val req = Stun.request(tx)
        // UDP may lose the first try: two tries per server
        repeat(2) {
            if (runCatching { s.send(DatagramPacket(req, req.size, to)) }.isFailure) return null
            awaitAnswer(s, to, tx)?.let { return it }
        }
        return null
    }

    /** The answer of [to] to [tx] within the socket's timeout; other packets are skipped. */
    private fun awaitAnswer(s: DatagramSocket, to: InetSocketAddress, tx: ByteArray): InetSocketAddress? {
        val buf = ByteArray(512)
        val until = System.nanoTime() + s.soTimeout * 1_000_000L
        var found: InetSocketAddress? = null
        while (found == null && System.nanoTime() < until) {
            val p = DatagramPacket(buf, buf.size)
            if (runCatching { s.receive(p) }.isFailure) return null
            if (p.socketAddress == to) found = Stun.parse(buf, p.length, tx)
        }
        return found
    }
}
