package fr.lillite.partage.bittorrent.i2p

import java.io.BufferedReader
import java.io.Closeable
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * LF-19: a destination of our own on the I2P router, held by a SAM 3.3 PRIMARY (« MASTER ») session,
 * with the two datagram subsessions an I2P DHT node needs: signed datagrams on [queryPort], raw ones
 * on [queryPort] + 1, both forwarded to the local ports of [link]. The session lives as long as its
 * control socket: [close] ends it and the router drops the destination.
 *
 * [privateKey] (SAM's base 64 private key) keeps the same destination from one run to the next; null
 * makes a new one. The opening blocks until the router has built the session's tunnels (a minute
 * or two on a young router).
 */
class SamPrimarySession private constructor(
    private val control: Socket,
    val link: SamUdpLink,
    /** Our destination (base 64), as others write to it. */
    val destination: String,
    /** The private key to give back next time for the same destination. */
    val privateKey: String,
    input: BufferedReader,
) : Closeable {
    /** The router closed the control socket (restarted, stopped): the session and its destination are gone. */
    @Volatile private var closedByRouter = false

    /** Called once, from the control socket's reader, when the session ends (by the router or by [close]). */
    @Volatile var onClosed: () -> Unit = {}

    init {
        // read to the end: a socket closed by the other side shows only to a reader; SAM's PING is answered
        Thread({
            runCatching {
                while (true) {
                    val l = input.readLine() ?: break
                    if (l.startsWith("PING")) control.getOutputStream().line("PONG" + l.removePrefix("PING"))
                }
            }
            closedByRouter = true
            runCatching { onClosed() }
        }, "sam-chat-controle").apply { isDaemon = true }.start()
    }

    override fun close() {
        runCatching { link.close() }
        runCatching { control.close() }
    }

    val isOpen: Boolean get() = !closedByRouter && !control.isClosed && control.isConnected

    companion object {
        /**
         * Opens the session [id] on the SAM bridge at [samHost]:[samPort] (datagrams to its UDP port
         * [samUdpPort]); [tunnels] adds I2CP options (« inbound.quantity=2 … »). Throws on a refusal.
         */
        @Suppress("ThrowsCount") // each refused step of SAM's handshake says which one
        fun open(
            samHost: InetAddress,
            samPort: Int,
            samUdpPort: Int,
            id: String,
            queryPort: Int,
            privateKey: String?,
            tunnels: String = DEFAULT_TUNNELS,
            timeoutMs: Int = OPEN_TIMEOUT_MS,
        ): SamPrimarySession {
            require(id.matches(Regex("[A-Za-z0-9]{1,24}")) && queryPort in 1..65_533)
            require(privateKey == null || privateKey.matches(Regex("[A-Za-z0-9~=-]{500,4096}")))
            val s = Socket()
            val link = SamUdpLink(samHost, samUdpPort, id, queryPort)
            try {
                s.connect(InetSocketAddress(samHost, samPort), CONNECT_TIMEOUT_MS)
                s.soTimeout = timeoutMs
                val out = s.getOutputStream()
                val input = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.US_ASCII))
                fun ask(line: String, expect: String): String {
                    out.line(line)
                    val reply = input.readLine() ?: throw IOException("SAM : connexion fermée")
                    if (!reply.startsWith(expect) || value(reply, "RESULT") != "OK") throw IOException("SAM : ${reply.take(MAX_SHOWN)}")
                    return reply
                }
                ask("HELLO VERSION MIN=3.3 MAX=3.3", "HELLO REPLY")
                val created = ask(
                    "SESSION CREATE STYLE=MASTER ID=${id}m DESTINATION=${privateKey ?: "TRANSIENT"} SIGNATURE_TYPE=7 i2cp.leaseSetEncType=4,0 $tunnels",
                    "SESSION STATUS",
                )
                val key = value(created, "DESTINATION") ?: throw IOException("SAM : clé absente")
                ask("SESSION ADD STYLE=DATAGRAM ID=${id}q FROM_PORT=$queryPort LISTEN_PORT=$queryPort HOST=127.0.0.1 PORT=${link.queryIn.localPort}", "SESSION STATUS")
                ask(
                    "SESSION ADD STYLE=RAW ID=${id}r FROM_PORT=$queryPort LISTEN_PORT=${queryPort + 1} PROTOCOL=18 LISTEN_PROTOCOL=18 HOST=127.0.0.1 PORT=${link.replyIn.localPort}",
                    "SESSION STATUS",
                )
                val me = ask("NAMING LOOKUP NAME=ME", "NAMING REPLY")
                val dest = value(me, "VALUE")?.takeIf { I2pAddr.hashOf(it) != null } ?: throw IOException("SAM : destination absente")
                // the session lives on: no more reading timeout on the control socket
                s.soTimeout = 0
                return SamPrimarySession(s, link, dest, key, input)
            } catch (e: IOException) {
                runCatching { link.close() }
                runCatching { s.close() }
                throw e
            }
        }

        /** The value of KEY=value in a SAM reply line (values hold no spaces, but MESSAGE="…" may). */
        internal fun value(line: String, key: String): String? {
            val quoted = Regex("""(?:^| )$key="([^"]*)"""").find(line)?.groupValues?.get(1)
            return quoted ?: line.split(' ').firstOrNull { it.startsWith("$key=") }?.substringAfter('=')
        }

        private fun OutputStream.line(s: String) {
            write("$s\n".toByteArray(Charsets.US_ASCII))
            flush()
        }

        /** Two tunnels each way of three hops: BiglyBT's chat client asks the same (I2PHelperRouter « 3 hops »). */
        const val DEFAULT_TUNNELS = "inbound.quantity=2 outbound.quantity=2 inbound.length=3 outbound.length=3"
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val OPEN_TIMEOUT_MS = 5 * 60_000
        private const val MAX_SHOWN = 160
    }
}
