package fr.lillite.partage.bittorrent.vuze.i2p

import fr.lillite.partage.bittorrent.i2p.I2pAddr
import java.io.BufferedReader
import java.io.Closeable
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * LF-19 tests: a SAM 3.3 bridge on the loopback, as i2pd's answers it for what [SamPrimarySession]
 * asks (HELLO, SESSION CREATE STYLE=MASTER, SESSION ADD DATAGRAM and RAW, NAMING LOOKUP NAME=ME),
 * and its UDP port: a datagram « 3.3 <id> <dest> FROM_PORT TO_PORT » reaches another session's
 * forward port (signed: with the sender's destination first) or a node of [net].
 */
internal class FakeSam(private val net: I2pNet) : Closeable {
    private val loopback = InetAddress.getLoopbackAddress()
    private val tcp = ServerSocket(0, 50, loopback)
    private val udp = DatagramSocket(InetSocketAddress(loopback, 0))
    val port: Int get() = tcp.localPort
    val udpPort: Int get() = udp.localPort
    val lines = CopyOnWriteArrayList<String>()

    /** Destinations kept by their private key: the same key gives the same destination back. */
    private val keys = ConcurrentHashMap<String, String>()
    private val controls = ConcurrentHashMap<String, Socket>()

    /** What the bridge refused (none expected). */
    val errors: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()

    /** As a router restarting: closes the control socket of the session [id], which ends it. */
    fun closeSession(id: String) {
        controls.remove(id)?.close()
    }

    inner class Session(val id: String, override val dest: String) : I2pNet.Endpoint {
        @Volatile override var port = 0

        @Volatile var signedTo = 0

        @Volatile var rawTo = 0

        override fun signed(from: String, fromPort: Int, payload: ByteArray) {
            val b = "$from FROM_PORT=$fromPort TO_PORT=$port\n".toByteArray() + payload
            udp.send(DatagramPacket(b, b.size, loopback, signedTo))
        }

        override fun raw(payload: ByteArray) = udp.send(DatagramPacket(payload, payload.size, loopback, rawTo))
    }

    private val sessions = ConcurrentHashMap<String, Session>()

    init {
        Thread({ accept() }, "faux-sam").apply { isDaemon = true }.start()
        Thread({ datagrams() }, "faux-sam-udp").apply { isDaemon = true }.start()
    }

    private fun accept() {
        while (!tcp.isClosed) {
            val s = runCatching { tcp.accept() }.getOrNull() ?: return
            Thread({ control(s) }, "faux-sam-session").apply { isDaemon = true }.start()
        }
    }

    private fun create(w: List<String>): Pair<Session, String> {
        val key = w.first { it.startsWith("DESTINATION=") }.substringAfter('=')
        val priv = if (key == "TRANSIENT") I2pNet.destination() + "A".repeat(300) else key
        val dest = keys.getOrPut(priv) { priv.dropLast(300) }
        val id = w.first { it.startsWith("ID=") }.substringAfter('=').dropLast(1)
        return Session(id, dest).also { sessions[id] = it } to priv
    }

    private fun add(m: Session, l: String, w: List<String>) {
        val forward = w.first { it.startsWith("PORT=") }.substringAfter('=').toInt()
        if (" STYLE=DATAGRAM " in " $l ") {
            m.signedTo = forward
            m.port = w.first { it.startsWith("LISTEN_PORT=") }.substringAfter('=').toInt()
        } else {
            m.rawTo = forward
        }
        if (m.signedTo > 0 && m.rawTo > 0) net.add(m)
    }

    private fun control(s: Socket) {
        var mine: Session? = null
        s.use {
            val input = BufferedReader(InputStreamReader(s.getInputStream()))
            val out = s.getOutputStream()
            fun say(l: String) = out.write("$l\n".toByteArray())
            while (true) {
                val l = runCatching { input.readLine() }.getOrNull() ?: break
                lines += l
                val w = l.split(' ')
                when {
                    l.startsWith("HELLO VERSION") -> say("HELLO REPLY RESULT=OK VERSION=3.3")

                    l.startsWith("SESSION CREATE") -> {
                        val (session, priv) = create(w)
                        mine = session
                        controls[session.id] = s
                        say("SESSION STATUS RESULT=OK DESTINATION=$priv")
                    }

                    l.startsWith("SESSION ADD") -> {
                        add(mine!!, l, w)
                        say("SESSION STATUS RESULT=OK")
                    }

                    l == "NAMING LOOKUP NAME=ME" -> say("NAMING REPLY RESULT=OK NAME=ME VALUE=${mine!!.dest}")

                    else -> say("UNKNOWN RESULT=I2P_ERROR")
                }
                out.flush()
            }
        }
        mine?.let { sessions.remove(it.id) }
    }

    private fun datagrams() {
        val buf = ByteArray(65_536)
        while (!udp.isClosed) {
            val p = DatagramPacket(buf, buf.size)
            runCatching { udp.receive(p) }.getOrNull() ?: return
            val b = buf.copyOf(p.length)
            val nl = b.indexOf('\n'.code.toByte())
            val head = String(b, 0, nl).split(' ')
            val sub = head[1]
            val from = sessions[sub.dropLast(1)] ?: continue
            val fromPort = head.first { it.startsWith("FROM_PORT=") }.substringAfter('=').toInt()
            val toPort = head.first { it.startsWith("TO_PORT=") }.substringAfter('=').toInt()
            val payload = b.copyOfRange(nl + 1, b.size)
            val link = net.link { from }
            // the sender's own destination comes from its session, never from the datagram
            if (sub.endsWith("q")) link.sendRepliable(head[2], toPort, payload) else link.sendRaw(head[2], toPort, payload)
            // a wrong FROM_PORT is kept for the test to fail on clearly, the bridge's thread lives on
            if (fromPort != from.port) errors += "FROM_PORT $fromPort ≠ ${from.port}"
        }
    }

    fun hashOf(id: String): ByteArray? = sessions[id]?.dest?.let(I2pAddr::hashOf)

    override fun close() {
        runCatching { tcp.close() }
        runCatching { udp.close() }
    }
}
