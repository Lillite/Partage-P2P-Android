package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.net.Loopback
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

/** A byte stream to a peer reached another way than jed2k's IPv4 TCP (IPv6, NAT traversal). */
interface PeerStream : Closeable {
    val input: InputStream
    val output: OutputStream
    /** "IPv6" or "NAT-T", for the screens. */
    val kind: String
    /** The peer's real address, for the screens. */
    val remote: String
}

/** A plain TCP socket as a [PeerStream] (IPv6 connections). */
class SocketStream(private val s: Socket, override val kind: String) : PeerStream {
    override val input: InputStream get() = s.getInputStream()
    override val output: OutputStream get() = s.getOutputStream()
    override val remote: String get() = (s.remoteSocketAddress as? InetSocketAddress)?.let { "[${it.address.hostAddress}]:${it.port}" } ?: "?"
    override fun close() { runCatching { s.close() } }
}

/**
 * jed2k speaks IPv4 TCP only. A connection that arrives another way is handed to it over
 * a loopback TCP socket: outgoing, jed2k connects to a local port as if it were the peer;
 * incoming, the bridge connects to jed2k's listening port. jed2k then runs the whole eD2k
 * protocol unchanged (hello, identification, uploads, downloads).
 */
class PeerBridge(private val listen: (InetAddress) -> ServerSocket = { ServerSocket(0, 4, it) }) {
    data class Link(val kind: String, val remote: String, val since: Long, val userHash: String?, val outgoing: Boolean)

    /** Live joins, by the "host:port" jed2k sees as the remote end. */
    private val links = ConcurrentHashMap<String, Link>()
    /** Loopback addresses jed2k connects to for outgoing links ("host:port"). */
    private val listeners = ConcurrentHashMap<String, Link>()
    private val loopback: InetAddress = Loopback.IPV4

    private fun key(a: InetSocketAddress) = a.address.hostAddress + ":" + a.port

    /** True when jed2k's connection from [a] is one of ours (its IP means nothing then). */
    /** True while at least one bridge is open or waiting. */
    val active: Boolean get() = links.isNotEmpty() || listeners.isNotEmpty()

    fun isBridged(a: InetSocketAddress?): Boolean = a != null && (links.containsKey(key(a)) || listeners.containsKey(key(a)))

    fun linkOf(a: InetSocketAddress?): Link? = a?.let { links[key(it)] ?: listeners[key(it)] }

    fun links(): List<Link> = links.values.sortedBy { it.since }

    fun hasLinkTo(userHash: String): Boolean = links.values.any { it.userHash == userHash }

    /**
     * Outgoing: returns the loopback address jed2k must connect to (added as a source). Each
     * connection jed2k makes there is joined to a stream from [open] ([first] for the first
     * one, when already open), so that jed2k can come back later (reasks, a new session).
     * After [idleMs] without a connection, the address closes. Null, with [first] closed, when the
     * phone has no socket left to give.
     */
    fun outgoing(kind: String, remote: String, userHash: String?, first: PeerStream?, idleMs: Long = IDLE_MS, open: () -> PeerStream?): InetSocketAddress? {
        val ss = runCatching { listen(loopback) }.onFailure { Journal.w(TAG, "Pont $kind impossible : ${it.message}") }.getOrNull()
        if (ss == null) {
            first?.close()
            return null
        }
        ss.soTimeout = idleMs.toInt().coerceAtLeast(1_000)
        val at = InetSocketAddress(loopback, ss.localPort)
        listeners[key(at)] = Link(kind, remote, System.currentTimeMillis(), userHash, true)
        val active = java.util.concurrent.atomic.AtomicInteger()
        Thread({
            var pending = first
            try {
                while (!ss.isClosed) {
                    val c = runCatching { ss.accept() }.getOrNull() ?: break
                    val stream = pending ?: runCatching { open() }.getOrNull()
                    pending = null
                    if (stream == null) { runCatching { c.close() }; continue }
                    val seen = InetSocketAddress(c.inetAddress, c.port)
                    // jed2k's end: the key is its local address, which it reports as the peer's
                    active.incrementAndGet()
                    Thread({
                        try { join(c, stream, seen, Link(stream.kind, stream.remote, System.currentTimeMillis(), userHash, true)) }
                        finally { if (active.decrementAndGet() == 0 && ss.isClosed) listeners.remove(key(at)) }
                    }, "pont-$kind").apply { isDaemon = true; start() }
                }
            } finally {
                runCatching { ss.close() }
                pending?.close()
                if (active.get() == 0) listeners.remove(key(at))
            }
        }, "pont-$kind-attente").apply { isDaemon = true; start() }
        return at
    }

    /** Incoming: connects [stream] to jed2k's listening socket [target]. */
    fun incoming(stream: PeerStream, target: InetSocketAddress, userHash: String?) {
        Thread({
            val c = Socket()
            val ok = runCatching {
                // jed2k sees our local address: bind it on the target's address so that it stays local.
                c.bind(InetSocketAddress(if (target.address.isAnyLocalAddress) loopback else target.address, 0))
                c.connect(if (target.address.isAnyLocalAddress) InetSocketAddress(loopback, target.port) else target, 5_000)
            }.isSuccess
            if (!ok) { runCatching { c.close() }; stream.close(); return@Thread }
            val seen = InetSocketAddress(c.localAddress, c.localPort)
            join(c, stream, seen, Link(stream.kind, stream.remote, System.currentTimeMillis(), userHash, false))
        }, "pont-${stream.kind}-entrant").apply { isDaemon = true; start() }
    }

    private fun join(c: Socket, stream: PeerStream, at: InetSocketAddress, link: Link) {
        links[key(at)] = link
        runCatching { c.tcpNoDelay = true } // refused by a socket its other end already left
        Journal.d(TAG, "Pont ${stream.kind} ouvert avec ${stream.remote}")
        val done = java.util.concurrent.atomic.AtomicBoolean()
        fun end() {
            if (!done.compareAndSet(false, true)) return
            runCatching { c.close() }
            stream.close()
            links.remove(key(at))
            Journal.d(TAG, "Pont ${stream.kind} fermé avec ${stream.remote}")
        }
        Thread({ pump({ c.getInputStream() }, { stream.output }); end() }, "pont-sortie").apply { isDaemon = true; start() }
        pump({ stream.input }, { c.getOutputStream() })
        end()
    }

    /** The streams are asked for here: a socket closed meanwhile refuses them, which ends the join and nothing else. */
    private fun pump(source: () -> InputStream, target: () -> OutputStream) {
        val buf = ByteArray(16 * 1024)
        runCatching {
            val from = source()
            val to = target()
            while (true) {
                val n = from.read(buf)
                if (n < 0) break
                if (n > 0) { to.write(buf, 0, n); to.flush() }
            }
        }
    }

    private companion object {
        const val TAG = "eMule client"
        const val IDLE_MS = 30 * 60_000L
    }
}
