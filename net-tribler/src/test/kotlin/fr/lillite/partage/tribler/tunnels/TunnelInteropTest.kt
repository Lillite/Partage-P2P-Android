package fr.lillite.partage.tribler.tunnels

import fr.lillite.partage.tribler.Ipv8PrivateKey
import fr.lillite.partage.tribler.TriblerNode
import fr.lillite.partage.tribler.TunnelOptions
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * LH-13, LH-14, LH-21: our tunnels against three real tunnel nodes (py-ipv8's TunnelCommunity on
 * ipv8-rust-tunnels as published, interop/tunnels-pair.py), on 127.0.0.1. Our walk learns their
 * flags and they learn ours (none: we neither relay nor exit); a SOCKS5 UDP association through one
 * hop carries a DHT ping to an echo server and back. Runs when the engine library is there
 * (java.library.path) and the CI gives tribler.python and tribler.pyipv8.
 */
class TunnelInteropTest {
    @Test(timeout = 150_000)
    fun circuitThroughRealTunnelNodes() {
        val python = System.getProperty("tribler.python")
        val pyipv8 = System.getProperty("tribler.pyipv8")
        assumeTrue("tribler.python et tribler.pyipv8 absents", python != null && pyipv8 != null)
        assumeTrue("moteur des tunnels absent", NativeTunnels.load() == null)
        val script = File(System.getProperty("tribler.interop") ?: "interop", "tunnels-pair.py")
        val proc = ProcessBuilder(python, "-I", script.absolutePath).apply { environment()["PYIPV8_SRC"] = pyipv8 }
            .redirectError(ProcessBuilder.Redirect.DISCARD).start()
        try {
            val lines = LinkedBlockingQueue<JsonObject>()
            Thread {
                // the Rust engine logs on stdout too: only our JSON lines count
                val log = System.getProperty("tunnels.log")?.let { File(it).printWriter() }
                proc.inputStream.bufferedReader().forEachLine { l ->
                    if (l.startsWith("{")) runCatching { lines.put(Json.parseToJsonElement(l) as JsonObject) } else log?.apply { println(l); flush() }
                }
            }.apply { isDaemon = true }.start()
            fun next(what: String, test: (JsonObject) -> Boolean = { true }): JsonObject {
                while (true) {
                    val o = lines.poll(60, TimeUnit.SECONDS) ?: error("les nœuds n'ont pas dit « $what »")
                    if (what in o && test(o)) return o
                }
            }
            val ports = next("ready")["ready"]!!.jsonArray.map { it.jsonPrimitive.int }
            val them = ports.map { InetSocketAddress("127.0.0.1", it) }
            val key = Ipv8PrivateKey.generate()
            DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { echo ->
                Thread {
                    val buf = ByteArray(2048)
                    while (!echo.isClosed) {
                        val p = DatagramPacket(buf, buf.size)
                        runCatching { echo.receive(p) }.onFailure { return@Thread }
                        runCatching { echo.send(DatagramPacket(p.data, p.length, p.socketAddress)) }
                    }
                }.apply { isDaemon = true }.start()
                TriblerNode(key, bootstrap = { them }, tunnels = TunnelOptions(minCircuits = 1, maxCircuits = 2)).use { node ->
                    node.start()
                    val tc = node.tunnelCommunity!!
                    // our walk learned their flags (relay + BitTorrent exit + IPv8 exit)
                    val deadline = System.currentTimeMillis() + 60_000
                    while (tc.candidates().size < 3 && System.currentTimeMillis() < deadline) Thread.sleep(200)
                    val c = tc.candidates()
                    assertEquals(c.toString(), 3, c.size)
                    assertTrue(c.all { it.flags == TunnelFlags.RELAY or TunnelFlags.EXIT_BT or TunnelFlags.EXIT_IPV8 })
                    // they learned ours: none
                    val mid = key.public.mid.joinToString("") { "%02x".format(it) }
                    val seen = next("flags") { mid in it["flags"]!!.jsonObject }
                    assertEquals("[]", seen["flags"]!!.jsonObject[mid].toString())
                    // the engine got them
                    while (node.tunnelEngine()!!.counts().peers < 3 && System.currentTimeMillis() < deadline) Thread.sleep(200)
                    assertEquals(3, node.tunnelEngine()!!.counts().peers)

                    // a SOCKS5 UDP association through one hop
                    val engine = node.tunnelEngine()!!
                    val socksPort = engine.socks5(0, 1)
                    assertTrue(socksPort > 0)
                    Socket("127.0.0.1", socksPort).use { tcp ->
                        tcp.soTimeout = 10_000
                        val out = tcp.getOutputStream()
                        val inp = DataInputStream(tcp.getInputStream())
                        out.write(byteArrayOf(5, 1, 0))
                        assertArrayEquals(byteArrayOf(5, 0), ByteArray(2).also { inp.readFully(it) })
                        DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { udp ->
                            out.write(byteArrayOf(5, 3, 0, 1, 127, 0, 0, 1) + port(udp.localPort))
                            val head = ByteArray(4).also { inp.readFully(it) }
                            assertEquals(0, head[1].toInt())
                            val relay = InetSocketAddress(InetAddress.getByAddress(ByteArray(4).also { inp.readFully(it) }), inp.readUnsignedShort())
                            val target = if (relay.address.isAnyLocalAddress) InetSocketAddress("127.0.0.1", relay.port) else relay
                            val ping = "d1:ad2:id20:abcdefghij0123456789e1:q4:ping1:t2:aa1:y1:qe".toByteArray()
                            val frame = byteArrayOf(0, 0, 0, 1, 127, 0, 0, 1) + port(echo.localPort) + ping
                            udp.soTimeout = 1_000
                            var back: ByteArray? = null
                            val until = System.currentTimeMillis() + 90_000
                            while (back == null && System.currentTimeMillis() < until) {
                                udp.send(DatagramPacket(frame, frame.size, target))
                                val buf = ByteArray(2048)
                                val p = DatagramPacket(buf, buf.size)
                                try {
                                    udp.receive(p)
                                    back = buf.copyOf(p.length)
                                } catch (_: SocketTimeoutException) {
                                }
                            }
                            assertTrue("aucune réponse par le tunnel : ${engine.counts()}", back != null)
                            // SOCKS5 UDP header (10 bytes for IPv4), then the very bytes the echo sent back
                            assertArrayEquals(ping, back!!.copyOfRange(10, back.size))
                            assertTrue(engine.counts().ready >= 1)
                        }
                    }
                }
            }
        } finally {
            proc.outputStream.close()
            proc.waitFor(10, TimeUnit.SECONDS)
            proc.destroyForcibly()
        }
    }

    private fun port(p: Int) = byteArrayOf((p shr 8).toByte(), p.toByte())
}
