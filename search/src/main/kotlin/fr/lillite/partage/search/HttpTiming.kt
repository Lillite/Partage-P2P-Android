package fr.lillite.partage.search

import fr.lillite.partage.core.Journal
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.Protocol
import okhttp3.Response
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy

/**
 * PF-F5, PF-F6, PF-F4: with the detailed Journal on for HTTP, each request writes where its time
 * went (name lookup, connection, TLS, first byte, total), whether it reused an open connection and
 * which protocol it spoke (HTTP/2 or 1.1). Off, it costs nothing: no listener is made.
 */
object HttpTiming : EventListener.Factory {
    override fun create(call: Call): EventListener =
        if (Journal.enabled(Journal.Level.DEBUG, TAG)) Timing() else EventListener.NONE

    const val TAG = "HTTP"

    /** One request's measures, in ms (null = the step did not happen: a reused connection has no lookup). */
    // One function per OkHttp step that is followed (EventListener): grouping them would make no sense.
    @Suppress("TooManyFunctions")
    internal class Timing(private val clock: () -> Long = System::nanoTime) : EventListener() {
        private val start = clock()

        // With fastFallback, several addresses are raced on several threads: volatile, first start kept.
        @Volatile private var dnsAt = 0L

        @Volatile private var connectAt = 0L

        @Volatile private var tlsAt = 0L

        @Volatile var dnsMs: Long? = null

        @Volatile var connectMs: Long? = null

        @Volatile var tlsMs: Long? = null

        @Volatile var firstByteMs: Long? = null

        /** A connection was opened for this call. */
        @Volatile var opened = false

        /** The call got a connection (opened or reused); false when it failed before. */
        @Volatile var acquired = false

        @Volatile var protocol: Protocol? = null

        private fun ms(since: Long) = (clock() - since) / 1_000_000

        override fun dnsStart(call: Call, domainName: String) { dnsAt = clock() }
        override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<java.net.InetAddress>) { dnsMs = ms(dnsAt) }
        override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
            if (!opened) connectAt = clock()
            opened = true
        }
        override fun secureConnectStart(call: Call) { tlsAt = clock() }
        override fun secureConnectEnd(call: Call, handshake: Handshake?) { tlsMs = ms(tlsAt) }
        override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) {
            connectMs = ms(connectAt)
        }
        override fun connectionAcquired(call: Call, connection: Connection) {
            acquired = true
            protocol = connection.protocol()
        }
        override fun responseHeadersEnd(call: Call, response: Response) { if (firstByteMs == null) firstByteMs = ms(start) }
        override fun callEnd(call: Call) = write(call, null)
        override fun callFailed(call: Call, ioe: IOException) = write(call, ioe)

        fun line(host: String, failed: IOException?): String = buildString {
            append("Minutage ").append(host).append(" :")
            dnsMs?.let { append(" nom ").append(it).append(" ms ·") }
            connectMs?.let { append(" connexion ").append(it).append(" ms ·") }
            tlsMs?.let { append(" TLS ").append(it).append(" ms ·") }
            firstByteMs?.let { append(" premier octet ").append(it).append(" ms ·") }
            append(" total ").append(ms(start)).append(" ms")
            when {
                opened -> append(" · nouvelle connexion")
                acquired -> append(" · connexion réutilisée")
                else -> append(" · aucune connexion")
            }
            protocol?.let { append(" · ").append(it) }
            failed?.let { append(" · échec ").append(it.javaClass.simpleName) }
        }

        private fun write(call: Call, failed: IOException?) {
            Journal.d(TAG, line(call.request().url.host, failed))
        }
    }
}
