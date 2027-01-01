package fr.lillite.partage.core.net

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.security.SecureRandom

/**
 * BD-7: STUN servers to fall back on for WebRTC (browser peers). libtorrent gives WebRTC a single
 * STUN server; when it does not answer, the phone behind a box (NAT) can no longer tell browsers its
 * public address and most WebRTC connections fail. The engine checks the user's server now and then
 * with one binding request, and while it stays silent uses the first fallback that answers. The
 * user's setting itself is never changed; once it answers again it is used again.
 */
object StunFallback {
    /** Same independent operators as eMule's built-in STUN servers (NatTraversal.DEFAULT_STUN). */
    val DEFAULT = listOf("stun.cloudflare.com:3478", "stun.nextcloud.com:443")

    /** One check every 30 minutes at most, and again after each change of network or setting. */
    const val EVERY_MS = 30 * 60_000L

    const val DEFAULT_PORT = 3478
    private const val MAX_ADDRESSES = 2
    private const val BUF = 548

    data class Server(val host: String, val port: Int)

    /** « host:port », « stun:host:port », « [v6]:port » or a bare host (port 3478); null for garbage. */
    fun server(text: String): Server? {
        var t = text.trim()
        if (t.startsWith("stun:", ignoreCase = true)) t = t.substring(5)
        if (t.isEmpty() || t.length > 255 || t.any { it.isWhitespace() || it == '/' || it == '@' }) return null
        val (host, port) = when {
            t.startsWith("[") -> {
                val end = t.indexOf(']').takeIf { it > 1 } ?: return null
                val rest = t.substring(end + 1)
                t.substring(1, end) to if (rest.isEmpty()) DEFAULT_PORT else rest.removePrefix(":").toIntOrNull() ?: return null
            }
            t.count { it == ':' } == 1 -> t.substringBefore(':') to (t.substringAfter(':').toIntOrNull() ?: return null)
            ':' in t -> return null
            else -> t to DEFAULT_PORT
        }
        if (host.isEmpty() || port !in 1..65535) return null
        return Server(host.lowercase(), port)
    }

    /**
     * The first of [preferred] then [fallbacks] that [answers], as it is written; null when none does
     * (then nothing is changed: the silence may be the network's, not the servers').
     */
    fun pick(preferred: String, fallbacks: List<String>, answers: (Server) -> Boolean): String? {
        val seen = HashSet<Server>()
        for (text in listOf(preferred) + fallbacks) {
            val s = server(text) ?: continue
            if (!seen.add(s)) continue
            if (runCatching { answers(s) }.getOrDefault(false)) return text.trim()
        }
        return null
    }

    /**
     * One STUN binding request to each of the first two addresses of [s], sent twice at most; true
     * when one of them gives a valid binding success (RFC 5389, same transaction).
     */
    fun answers(
        s: Server,
        timeoutMs: Int = 1_500,
        resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
    ): Boolean {
        val addresses = runCatching { resolve(s.host) }.getOrDefault(emptyList()).take(MAX_ADDRESSES)
        for (a in addresses) {
            val to = InetSocketAddress(a, s.port)
            DatagramSocket().use { sock ->
                sock.soTimeout = timeoutMs
                repeat(2) {
                    // CF-83: nothing leaves while the app holds the network (VPN lost, data not allowed)
                    if (NetGuard.why() != null) return false
                    val tx = ByteArray(12).also { random.nextBytes(it) }
                    if (runCatching { sock.send(DatagramPacket(Stun.request(tx), Stun.HEADER, to)) }.isFailure) return@use
                    val buf = ByteArray(BUF)
                    val end = System.nanoTime() + timeoutMs * 1_000_000L
                    while (System.nanoTime() < end) {
                        val p = DatagramPacket(buf, buf.size)
                        try {
                            sock.receive(p)
                        } catch (_: SocketTimeoutException) {
                            break
                        } catch (_: java.io.IOException) {
                            return@use
                        }
                        // only the server asked, with our own transaction: anything else is ignored
                        if (p.socketAddress == to && Stun.parse(buf, p.length, tx) != null) return true
                    }
                }
            }
        }
        return false
    }

    private val random = SecureRandom()
}

/**
 * BD-7: which STUN server WebRTC uses now, beside the user's setting. [chosen] is null while the
 * user's server is the one in use.
 */
class StunChoice(private val now: () -> Long = System::currentTimeMillis) {
    @Volatile var chosen: String? = null
        private set

    @Volatile private var checkedAt = 0L

    /** A check is due: never done, or [StunFallback.EVERY_MS] since the last one. */
    fun due(): Boolean = checkedAt == 0L || now() - checkedAt >= StunFallback.EVERY_MS

    /** Network or settings changed: check again at the next round; the user's server first. */
    fun reset() {
        checkedAt = 0L
    }

    /** The user's setting changed: their server is used again at once, until a check says otherwise. */
    fun forget() {
        chosen = null
        checkedAt = 0L
    }

    /**
     * Result of a check ([picked] from [StunFallback.pick]); true when the server in use changes.
     * No answer at all keeps what is in use.
     */
    fun settle(preferred: String, picked: String?): Boolean {
        checkedAt = now().coerceAtLeast(1L)
        if (picked == null) return false
        val next = picked.takeIf { StunFallback.server(it) != StunFallback.server(preferred) }
        if (next == chosen) return false
        chosen = next
        return true
    }
}
