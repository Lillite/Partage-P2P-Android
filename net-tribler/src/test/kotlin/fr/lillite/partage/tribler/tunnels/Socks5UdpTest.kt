package fr.lillite.partage.tribler.tunnels

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketException
import kotlin.concurrent.thread

/** LH-18: the SOCKS5 UDP framing (RFC 1928, section 7) and the association, against a server of our own. */
class Socks5UdpTest {
    @Test
    fun framesRoundTripInBothFamilies() {
        for (to in listOf(InetSocketAddress("192.0.2.7", 7759), InetSocketAddress("2001:db8::5", 443))) {
            val data = byteArrayOf(0, 2, 9, 8, 7)
            val framed = Socks5UdpTransport.wrap(to, data)!!
            assertArrayEquals(byteArrayOf(0, 0, 0), framed.copyOfRange(0, 3))
            val (from, back) = Socks5UdpTransport.unwrap(framed, framed.size)!!
            assertEquals(to, from)
            assertArrayEquals(data, back)
        }
    }

    @Test
    fun refusesFragmentsNamesAndShortFrames() {
        val ok = Socks5UdpTransport.wrap(InetSocketAddress("192.0.2.7", 1), byteArrayOf(1))!!
        assertNull(Socks5UdpTransport.unwrap(ok.copyOf().also { it[2] = 1 }, ok.size)) // a fragment
        assertNull(Socks5UdpTransport.unwrap(ok.copyOf().also { it[3] = 3 }, ok.size)) // a name: never resolved
        assertNull(Socks5UdpTransport.unwrap(ok, 6))
    }

    @Test
    fun associatesAndOnlyTalksToTheRelay() {
        DatagramSocket(0, InetAddress.getLoopbackAddress()).use { relay ->
            ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
                thread(isDaemon = true) {
                    server.accept().use { c ->
                        val inp = DataInputStream(c.getInputStream())
                        val out = c.getOutputStream()
                        assertArrayEquals(byteArrayOf(5, 1, 0), ByteArray(3).also { inp.readFully(it) })
                        out.write(byteArrayOf(5, 0))
                        assertArrayEquals(byteArrayOf(5, 3, 0, 1, 0, 0, 0, 0, 0, 0), ByteArray(10).also { inp.readFully(it) })
                        // the relay given as 0.0.0.0: « the server's own address »
                        out.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, (relay.localPort ushr 8).toByte(), relay.localPort.toByte()))
                        runCatching { inp.read() } // held open until the transport closes
                    }
                }
                val got = java.util.concurrent.LinkedBlockingQueue<Pair<InetSocketAddress, ByteArray>>()
                val socket = Socks5UdpTransport.Loopback.socket(0)
                assertTrue(socket.localAddress.isLoopbackAddress)
                Socks5UdpTransport.factory(server.localPort).open(socket) { from, data -> got.put(from to data) }.use { t ->
                    val peer = InetSocketAddress("192.0.2.9", 6421)
                    assertTrue(t.send(peer, byteArrayOf(0, 2, 42)))
                    val buf = ByteArray(64)
                    val p = DatagramPacket(buf, buf.size)
                    relay.soTimeout = 5_000
                    relay.receive(p)
                    val (to, data) = Socks5UdpTransport.unwrap(buf, p.length)!!
                    assertEquals(peer, to)
                    assertArrayEquals(byteArrayOf(0, 2, 42), data)
                    // a datagram from anyone but the relay is dropped
                    DatagramSocket(0, InetAddress.getLoopbackAddress()).use { stranger ->
                        val fake = Socks5UdpTransport.wrap(peer, byteArrayOf(0, 2, 66))!!
                        stranger.send(DatagramPacket(fake, fake.size, p.socketAddress))
                    }
                    val answer = Socks5UdpTransport.wrap(peer, byteArrayOf(0, 2, 43))!!
                    relay.send(DatagramPacket(answer, answer.size, p.socketAddress))
                    val (from, back) = got.poll(5, java.util.concurrent.TimeUnit.SECONDS)!!
                    assertEquals(peer, from)
                    assertArrayEquals(byteArrayOf(0, 2, 43), back)
                    assertNull(got.poll(300, java.util.concurrent.TimeUnit.MILLISECONDS))
                }
            }
        }
    }

    @Test(expected = SocketException::class)
    fun aRefusedAssociationThrows() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            thread(isDaemon = true) {
                server.accept().use { c ->
                    DataInputStream(c.getInputStream()).readFully(ByteArray(3))
                    c.getOutputStream().write(byteArrayOf(5, 0))
                    DataInputStream(c.getInputStream()).readFully(ByteArray(10))
                    c.getOutputStream().write(byteArrayOf(5, 7, 0, 1, 0, 0, 0, 0, 0, 0)) // command not supported
                }
            }
            Socks5UdpTransport.factory(server.localPort).open(Socks5UdpTransport.Loopback.socket(0)) { _, _ -> }
        }
    }
}
