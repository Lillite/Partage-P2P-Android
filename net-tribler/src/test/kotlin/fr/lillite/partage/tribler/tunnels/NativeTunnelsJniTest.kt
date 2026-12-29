package fr.lillite.partage.tribler.tunnels

import fr.lillite.partage.tribler.Ipv8PrivateKey
import fr.lillite.partage.tribler.Packets
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * The JNI façade of the tunnel engine (native/tunnels/src/lib.rs) on its own, without py-ipv8: every
 * entry point it offers Kotlin, the engine's onPacket callback on one of its own threads (onSeeder
 * needs a real hidden seeder: TunnelInteropTest and AnonymousDownloadTest), and the error paths (an
 * engine or JNI error is an IllegalStateException with its cause, the process never aborts;
 * TunnelTransport turns any exception into its default value). Runs where the library is (java.library.path), like
 * [TunnelInteropTest]: the tunnels job of interop.yml.
 */
class NativeTunnelsJniTest {
    private class Collector : NativeTunnels.Receiver {
        val got = LinkedBlockingQueue<Triple<String, Int, ByteArray>>()
        override fun onPacket(ip: String, port: Int, data: ByteArray) {
            got.put(Triple(ip, port, data))
        }
        override fun onSeeder(infohash: ByteArray, ip: String, port: Int) = Unit
    }

    @Before fun library() = assumeTrue("moteur des tunnels absent", NativeTunnels.load() == null)

    private inline fun <reified T : Throwable> thrown(block: () -> Unit): T {
        try {
            block()
        } catch (e: Throwable) {
            if (e is T) return e
            throw AssertionError("attendu ${T::class.java.simpleName}, reçu $e", e)
        }
        fail("aucune exception")
        error("inaccessible")
    }

    @Test(timeout = 60_000)
    fun packetsBothWaysThroughTheEngineSocket() {
        val receiver = Collector()
        val handle = NativeTunnels.open("127.0.0.1", 0, receiver)
        try {
            val port = NativeTunnels.localPort(handle)
            assertTrue("port $port", port in 1..65535)
            DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { peer ->
                peer.soTimeout = 10_000
                // an IPv8 packet (version 2 prefix, at least the 22 bytes of a community prefix) that no
                // Rust community takes reaches onPacket, from an engine thread attached to the JVM
                val hello = byteArrayOf(0x00, 0x02) + ByteArray(20) { 7 } + "bonjour du pair".toByteArray()
                peer.send(DatagramPacket(hello, hello.size, InetAddress.getByName("127.0.0.1"), port))
                val (ip, from, data) = receiver.got.poll(10, TimeUnit.SECONDS) ?: error("onPacket jamais appelé")
                assertEquals("127.0.0.1", ip)
                assertEquals(peer.localPort, from)
                assertArrayEquals(hello, data)
                // and the other way: send() goes out of the engine's socket
                val back = ByteArray(300) { it.toByte() }
                assertTrue(NativeTunnels.send(handle, "127.0.0.1", peer.localPort, back))
                val p = DatagramPacket(ByteArray(2048), 2048)
                peer.receive(p)
                assertEquals(port, p.port)
                assertArrayEquals(back, p.data.copyOf(p.length))
                // what is not IPv8 stays in the engine (dropped there, as before)
                val other = ByteArray(40) { 9 }
                peer.send(DatagramPacket(other, other.size, InetAddress.getByName("127.0.0.1"), port))
                assertEquals(null, receiver.got.poll(1, TimeUnit.SECONDS))
                // many callbacks in a row (local references freed with each call's frame): 2 000
                // packets in batches of 100, each batch received before the next (no lost datagram
                // on a slow machine)
                repeat(20) { lot ->
                    repeat(100) { peer.send(DatagramPacket(hello, hello.size, InetAddress.getByName("127.0.0.1"), port)) }
                    var n = 0
                    while (n < 100 && receiver.got.poll(10, TimeUnit.SECONDS) != null) n++
                    assertTrue("lot $lot : seulement $n paquets reçus", n >= 90)
                }
            }
            assertEquals("{\"running\":false}", NativeTunnels.counts(handle))
        } finally {
            NativeTunnels.close(handle, 1)
        }
    }

    @Test(timeout = 60_000)
    fun everyCallOfAStartedCommunity() {
        val handle = NativeTunnels.open("127.0.0.1", 0, Collector())
        try {
            val prefix = Packets.prefix(ByteArray(20) { (it * 11).toByte() })
            assertTrue(NativeTunnels.start(handle, Ipv8PrivateKey.generate().bin, prefix, 0, 0, 0))
            val keys = arrayOf(Ipv8PrivateKey.generate().public.bin, Ipv8PrivateKey.generate().public.bin, Ipv8PrivateKey.generate().public.bin)
            // an unreadable address and a key that is not one are skipped, the others kept
            val ips = arrayOf("127.0.0.1", "pas une adresse", "127.0.0.1", "127.0.0.1")
            val kept = NativeTunnels.setPeers(handle, ips, intArrayOf(7001, 7002, 7003, 7004), arrayOf(keys[0], keys[1], ByteArray(3), keys[2]), intArrayOf(1, 2, 4, 0))
            assertEquals(2, kept)
            val counts = NativeTunnels.counts(handle)
            assertTrue(counts, counts.startsWith("{\"running\":true,"))
            assertTrue(counts, "\"peers\":2" in counts)
            // arrays of different lengths: jni 0.22 checks the bounds itself (0.21 left an
            // ArrayIndexOutOfBoundsException), never an abort; the node still works
            val short = thrown<IllegalStateException> { NativeTunnels.setPeers(handle, ips, IntArray(1), arrayOf(keys[0]), IntArray(1)) }
            assertEquals("Index out of bounds", short.message)
            assertTrue(NativeTunnels.counts(handle).startsWith("{\"running\":true,"))
            NativeTunnels.setFlags(handle, 0)
            NativeTunnels.setWan(handle, "127.0.0.1", 7000)
            val socks = NativeTunnels.socks5(handle, 0, 1)
            assertTrue("port SOCKS5 $socks", socks in 1..65535)
            val infohash = ByteArray(20) { 5 }
            assertTrue(NativeTunnels.joinSwarm(handle, infohash, 1, false))
            NativeTunnels.leaveSwarm(handle, infohash)
        } finally {
            NativeTunnels.close(handle, 1)
        }
    }

    @Test(timeout = 60_000)
    fun engineErrorsAreIllegalStateExceptions() {
        val bad = thrown<IllegalStateException> { NativeTunnels.open("pas une adresse", 0, Collector()) }
        assertNotNull(bad.message)
        assertTrue(bad.message, bad.message!!.isNotBlank())
        assertEquals("nœud fermé", thrown<IllegalStateException> { NativeTunnels.localPort(0) }.message)
        assertEquals("nœud fermé", thrown<IllegalStateException> { NativeTunnels.counts(0) }.message)
        val handle = NativeTunnels.open("127.0.0.1", 0, Collector())
        try {
            assertEquals("port hors limites", thrown<IllegalStateException> { NativeTunnels.send(handle, "127.0.0.1", 70_000, ByteArray(1)) }.message)
            // setPeers before start: no community yet
            thrown<IllegalStateException> { NativeTunnels.setPeers(handle, arrayOf(), IntArray(0), arrayOf(), IntArray(0)) }
        } finally {
            NativeTunnels.close(handle, 1)
        }
        // closing the empty handle is a no-op, as before
        NativeTunnels.close(0, 1)
    }
}
