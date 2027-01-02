package fr.lillite.partage.search

import fr.lillite.partage.core.LocalHosts
import fr.lillite.partage.core.net.Loopback
import fr.lillite.partage.core.net.NetGuard
import okhttp3.Dns
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import kotlin.concurrent.thread

/**
 * DG-72: the way to a site whose name the phone's network answers wrongly, for the app's web page.
 * The page's engine only knows the phone's resolver; the searches also ask encrypted DNS
 * ([FallbackDns.encrypted]). This relay, on the phone itself and only while such a page is open, gives the page
 * the same addresses. It only carries the bytes (CONNECT): the encryption stays between the page and
 * the site, whose certificate the page checks as always.
 *
 * Any app of the phone can reach it: it leads to [sites] only, on their encrypted port, so that it is
 * of no use for anything else. It resolves the name itself and connects to the very address it has
 * checked: never the phone, the home network nor I2P. It follows the app's network rules ([NetGuard]).
 */
class PageTunnel(
    sites: Set<String>,
    private val dns: Dns = Dns(Http.dns::encrypted),
    val sitePort: Int = HTTPS,
    private val allowed: (InetAddress) -> Boolean = ::onTheInternet,
) : Closeable {
    val sites: Set<String> = sites.mapTo(HashSet()) { it.lowercase() }

    private val server = ServerSocket(0, 50, Loopback.IPV4)
    private val open: MutableSet<Socket> = Collections.newSetFromMap(ConcurrentHashMap())
    private val room = Semaphore(MAX_CONNECTIONS)

    val port: Int get() = server.localPort

    init {
        thread(isDaemon = true, name = "page-relais") {
            while (!server.isClosed) {
                // (too many files open, for instance: a short rest instead of a busy loop)
                runCatching { server.accept() }.getOrNull()?.let(::welcome) ?: if (!server.isClosed) Thread.sleep(REST_MS) else Unit
            }
        }
    }

    private fun welcome(page: Socket) {
        if (!room.tryAcquire()) return page.close()
        thread(isDaemon = true, name = "page-relais-lien") {
            try {
                runCatching { kept(page) { serve(page) } }
            } finally {
                room.release()
            }
        }
    }

    override fun close() {
        server.close()
        open.toList().forEach { runCatching { it.close() } }
    }

    private fun kept(s: Socket, use: () -> Unit) {
        open += s
        try {
            s.use { if (!server.isClosed) use() }
        } finally {
            open -= s
        }
    }

    private fun serve(page: Socket) {
        page.soTimeout = HEADER_MS
        val wanted = asked(head(page.getInputStream()) ?: return)
        val refusal = when {
            wanted == null -> "405 Method Not Allowed"
            wanted.first.lowercase() !in sites || wanted.second != sitePort || LocalHosts.isI2pHost(wanted.first) -> "403 Forbidden"
            NetGuard.why() != null -> "503 Service Unavailable"
            reach(page, wanted.first) -> null
            else -> "502 Bad Gateway"
        }
        refusal?.let { answer(page, it) }
    }

    /** Carries [page] to the first address of [host] that answers; false when none did. */
    private fun reach(page: Socket, host: String): Boolean =
        runCatching { dns.lookup(host) }.getOrDefault(emptyList()).filter(allowed).take(MAX_ADDRESSES).any { a ->
            val site = Socket()
            var reached = false
            runCatching {
                kept(site) {
                    NetGuard.through(site) {
                        site.connect(InetSocketAddress(a, sitePort), CONNECT_MS)
                        reached = true
                        answer(page, "200 Connection Established")
                        page.soTimeout = 0
                        carry(page, site)
                    }
                }
            }
            reached
        }

    private fun answer(page: Socket, status: String) = page.getOutputStream().run {
        write("HTTP/1.1 $status\r\n\r\n".toByteArray())
        flush()
    }

    /** The bytes both ways, as they are, until both sides are done. */
    private fun carry(page: Socket, site: Socket) {
        val back = thread(isDaemon = true, name = "page-relais-retour") { copy(site, page) }
        copy(page, site)
        back.join()
    }

    private fun copy(from: Socket, to: Socket) {
        val whole = runCatching { from.getInputStream().copyTo(to.getOutputStream()) }.isSuccess
        // a clean end is passed on; a broken link ends both sides
        if (whole) runCatching { to.shutdownOutput() } else listOf(from, to).forEach { runCatching { it.close() } }
    }

    /** The request's lines, read byte by byte so that nothing of what follows is taken. */
    private fun head(from: InputStream): String? {
        val got = ByteArrayOutputStream()
        while (got.size() < MAX_HEAD) {
            val b = from.read()
            if (b < 0) return null
            got.write(b)
            if (b == '\n'.code && got.toString("ISO-8859-1").endsWith("\r\n\r\n")) return got.toString("ISO-8859-1")
        }
        return null
    }

    internal companion object {
        const val HTTPS = 443
        const val MAX_CONNECTIONS = 64
        const val MAX_ADDRESSES = 4
        const val MAX_HEAD = 8 * 1024
        const val HEADER_MS = 15_000
        const val CONNECT_MS = 8_000
        const val REST_MS = 100L
        private val CONNECT = Regex("""^CONNECT (\[[0-9A-Fa-f:.]+]|[^\s:/]+):(\d{1,5}) HTTP/1\.[01]\r\n""")

        /** A public address: not this phone, a private network, an operator's inner network (CGNAT) nor a group of machines. */
        fun onTheInternet(a: InetAddress): Boolean {
            val b = a.address
            if (LocalHosts.reachesLocal(a) || a.isMulticastAddress) return false
            if (b.size == IPV4_BYTES) return v4OnTheInternet(b)
            // IPv6 carrying an IPv4 address: compatible (::a.b.c.d), 6to4 (2002::/16), NAT64 (64:ff9b::/96)
            val inside = when {
                b.take(12).all { it.toInt() == 0 } -> b.copyOfRange(12, 16)
                b[0] == 0x20.toByte() && b[1] == 0x02.toByte() -> b.copyOfRange(2, 6)
                b[0] == 0x00.toByte() && b[1] == 0x64.toByte() && b[2] == 0xff.toByte() && b[3] == 0x9b.toByte() -> b.copyOfRange(12, 16)
                else -> return true
            }
            return !LocalHosts.reachesLocal(InetAddress.getByAddress(inside)) && v4OnTheInternet(inside)
        }

        private fun v4OnTheInternet(b: ByteArray): Boolean {
            val first = b[0].toInt() and 0xFF
            val cgnat = first == 100 && (b[1].toInt() and 0xC0) == 0x40
            return !cgnat && first < 224
        }

        private const val IPV4_BYTES = 4

        /** The host and port of a CONNECT request; null for anything else. */
        fun asked(head: String): Pair<String, Int>? = CONNECT.find(head)?.let { m ->
            val port = m.groupValues[2].toInt().takeIf { it in 1..65_535 } ?: return null
            m.groupValues[1].removeSurrounding("[", "]") to port
        }
    }
}
