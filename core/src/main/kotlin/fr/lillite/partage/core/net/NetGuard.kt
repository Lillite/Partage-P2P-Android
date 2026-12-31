package fr.lillite.partage.core.net

import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.Socket
import java.net.URL
import java.util.Collections
import java.util.WeakHashMap

/**
 * CF-83, VP-5, VP-6: the one place that says whether a request to the Internet may leave now. Every
 * part of the app that opens a connection of its own (files, lists, tests, UDP questions) asks here
 * first, as the shared HTTP client does. Connections to the phone itself or to the home network
 * (UPnP, TV, web interface) do not go through it.
 */
object NetGuard {
    /** Why nothing may leave (the app's rule), or null when requests may go. */
    @Volatile var blocked: (() -> String?)? = null

    class Held(why: String) : IOException(why)

    /** The requests under way, so that [cut] ends them. */
    private val live: MutableSet<HttpURLConnection> = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap()))

    /** The last ones, kept for sure: whoever reads an answer may keep its stream only. */
    private val recent = ArrayDeque<HttpURLConnection>()

    /** Plain sockets under way, closed by [cut] too. */
    private val sockets: MutableSet<Socket> = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap()))

    /** Runs [use] with [s], which [cut] closes; refused while everything is held. */
    fun <T> through(s: Socket, use: () -> T): T {
        sockets += s
        try {
            check() // asked once cut() knows it
            return use()
        } finally {
            sockets -= s
        }
    }

    fun why(): String? = blocked?.invoke()

    /** Throws [Held] when nothing may leave. */
    fun check() { why()?.let { throw Held(it) } }

    /** Opens (without connecting) a request to [url], refused while everything is held. */
    fun open(url: URL, proxy: Proxy? = null): HttpURLConnection {
        check()
        val c = (if (proxy != null) url.openConnection(proxy) else url.openConnection()) as HttpURLConnection
        synchronized(live) {
            live += c
            recent += c
            if (recent.size > RECENT) recent.removeFirst()
        }
        check() // asked again now that cut() knows it
        return c
    }

    /**
     * Ends the requests under way; returns how many were known. Never waits: on Android a disconnect
     * closes the socket at once, but on a desktop JVM it waits for the read under way.
     */
    fun cut(): Int {
        val now = synchronized(live) {
            recent.clear()
            live.toList().also { live.clear() }
        }
        synchronized(sockets) { sockets.toList() }.forEach { s -> runCatching { s.close() } }
        now.forEach { c -> Thread({ end(c) }, "coupure").apply { isDaemon = true }.start() }
        return now.size
    }

    private fun end(c: HttpURLConnection) {
        runCatching { c.disconnect() }
        // one that was only about to connect has nothing to close the first time
        Thread.sleep(AGAIN_MS)
        runCatching { c.disconnect() }
    }

    private const val RECENT = 32
    private const val AGAIN_MS = 1_000L
}
