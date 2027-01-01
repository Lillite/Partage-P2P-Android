package fr.lillite.partage.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import kotlin.concurrent.thread

/** BD-7: STUN servers to fall back on for WebRTC. */
class StunFallbackTest {
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val resolve: (String) -> List<InetAddress> = { listOf(loopback) }

    /** A local STUN server: answers each binding request with [answer](request). */
    private fun server(answer: (ByteArray) -> ByteArray?): DatagramSocket {
        val s = DatagramSocket(0, loopback)
        thread(isDaemon = true) {
            val buf = ByteArray(548)
            while (!s.isClosed) {
                val p = DatagramPacket(buf, buf.size)
                runCatching { s.receive(p) }.onFailure { return@thread }
                val reply = answer(buf.copyOf(p.length)) ?: continue
                runCatching { s.send(DatagramPacket(reply, reply.size, p.socketAddress)) }
            }
        }
        return s
    }

    private fun success(req: ByteArray, tx: ByteArray = req.copyOfRange(8, 20)): ByteArray {
        val b = ByteBuffer.allocate(32).putShort(0x0101).putShort(12).putInt(0x2112A442).put(tx)
        // XOR-MAPPED-ADDRESS 203.0.113.7:4242
        b.putShort(0x0020).putShort(8).put(0).put(1).putShort((4242 xor 0x2112).toShort())
        val ip = byteArrayOf(203.toByte(), 0, 113, 7)
        val m = byteArrayOf(0x21, 0x12, 0xA4.toByte(), 0x42)
        for (i in 0..3) b.put((ip[i].toInt() xor m[i].toInt()).toByte())
        return b.array()
    }

    /** A UDP port nobody answers on (bound, then closed). */
    private fun silentPort(): Int = DatagramSocket(0, loopback).use { it.localPort }

    @Test fun `BD-7 the fallback is used while the user's server is silent`() {
        val good = server { success(it) }
        good.use {
            val silent = "127.0.0.1:${silentPort()}"
            val fallback = "127.0.0.1:${it.localPort}"
            val picked = StunFallback.pick(silent, listOf(fallback)) { s -> StunFallback.answers(s, 300, resolve) }
            assertEquals(fallback, picked)
        }
    }

    @Test fun `BD-7 the user's server is kept first when it answers`() {
        val a = server { success(it) }
        val b = server { success(it) }
        a.use { b.use {
            val mine = "127.0.0.1:${a.localPort}"
            val asked = ArrayList<Int>()
            val picked = StunFallback.pick(mine, listOf("127.0.0.1:${b.localPort}")) { s -> asked.add(s.port)
                StunFallback.answers(s, 300, resolve) }
            assertEquals(mine, picked)
            assertEquals(listOf(a.localPort), asked)
        } }
    }

    @Test fun `BD-7 no answer anywhere changes nothing`() {
        val picked = StunFallback.pick("127.0.0.1:${silentPort()}", listOf("127.0.0.1:${silentPort()}")) { s -> StunFallback.answers(s, 200, resolve) }
        assertNull(picked)
        val c = StunChoice { 1_000L }
        assertFalse(c.settle("a:1", null))
        assertNull(c.chosen)
    }

    @Test fun `BD-7 an answer for another transaction or a non-STUN packet does not count`() {
        val wrongTx = server { success(it, ByteArray(12)) }
        val junk = server { ByteArray(20) { 1 } }
        val error = server { req -> success(req).also { it[0] = 0x01
            it[1] = 0x11 } }
        listOf(wrongTx, junk, error).forEach { s ->
            s.use { assertFalse(StunFallback.answers(StunFallback.Server("x", it.localPort), 200, resolve)) }
        }
    }

    @Test fun `BD-7 nothing is sent while the network is held`() {
        var asked = 0
        val good = server { asked++
            success(it) }
        val before = NetGuard.blocked
        NetGuard.blocked = { "VPN perdu" }
        try {
            good.use { assertFalse(StunFallback.answers(StunFallback.Server("x", it.localPort), 200, resolve)) }
        } finally {
            NetGuard.blocked = before
        }
        assertEquals(0, asked)
    }

    @Test fun `BD-7 a host that does not resolve is silent, not an error`() {
        assertFalse(StunFallback.answers(StunFallback.Server("nowhere.invalid", 3478), 200) { throw java.net.UnknownHostException(it) })
    }

    @Test fun `BD-7 server addresses are read like libtorrent's setting`() {
        assertEquals(StunFallback.Server("stun.l.google.com", 19302), StunFallback.server(" stun.l.google.com:19302 "))
        assertEquals(StunFallback.Server("stun.example", 3478), StunFallback.server("stun:stun.example"))
        assertEquals(StunFallback.Server("2001:db8::1", 3478), StunFallback.server("[2001:db8::1]:3478"))
        assertEquals(StunFallback.Server("2001:db8::1", 3478), StunFallback.server("[2001:db8::1]"))
        listOf("", "a:b", "a:0", "a:70000", "2001:db8::1", "user@a:1", "http://a/", "a b:1").forEach { assertNull(it, StunFallback.server(it)) }
    }

    @Test fun `BD-7 duplicates and garbage in the list are skipped`() {
        val asked = ArrayList<StunFallback.Server>()
        StunFallback.pick("a.example:1", listOf("A.example:1", "", "bad:x", "b.example:2")) { asked.add(it)
            false }
        assertEquals(listOf(StunFallback.Server("a.example", 1), StunFallback.Server("b.example", 2)), asked)
    }

    @Test fun `BD-7 the choice follows the checks and the user's setting`() {
        var t = 10_000L
        val c = StunChoice { t }
        assertTrue(c.due())
        assertTrue(c.settle("mine:1", "fallback:2"))
        assertEquals("fallback:2", c.chosen)
        assertFalse(c.due())
        t += StunFallback.EVERY_MS - 1
        assertFalse(c.due())
        t += 1
        assertTrue(c.due())
        // silence everywhere: the fallback in use stays
        assertFalse(c.settle("mine:1", null))
        assertEquals("fallback:2", c.chosen)
        // the user's server answers again: it is used again
        assertTrue(c.settle("mine:1", " MINE:1"))
        assertNull(c.chosen)
        c.settle("mine:1", "fallback:2")
        c.reset()
        assertTrue(c.due())
        assertEquals("fallback:2", c.chosen)
        c.forget()
        assertNull(c.chosen)
        assertTrue(c.due())
    }

    @Test fun `BD-7 an answer over IPv6 counts`() {
        // XOR-MAPPED-ADDRESS of family 2 (IPv6): Stun.parse reads IPv4 only, the check needs the header only
        val v6 = server { req ->
            val tx = req.copyOfRange(8, 20)
            ByteBuffer.allocate(44).putShort(0x0101).putShort(24).putInt(0x2112A442).put(tx)
                .putShort(0x0020).putShort(20).put(0).put(2).putShort(1).put(ByteArray(16) { 7 }).array()
        }
        v6.use { assertTrue(StunFallback.answers(StunFallback.Server("x", it.localPort), 300, resolve)) }
    }

    @Test fun `BD-7 a check started before a change of network settles nothing`() {
        var t = 5_000L
        val c = StunChoice { t }
        val started = c.generation
        c.reset() // network changed while the check ran
        assertFalse(c.settle("mine:1", "fallback:2", started))
        assertNull(c.chosen)
        assertTrue("checked again at the next round", c.due())
        assertTrue(c.settle("mine:1", "fallback:2", c.generation))
        t += 1
        val again = c.generation
        c.forget()
        assertFalse(c.settle("mine:1", "fallback:3", again))
        assertNull(c.chosen)
    }

    @Test fun `BD-7 at most eight fallbacks are tried`() {
        var asked = 0
        StunFallback.pick("mine.example:1", (1..50).map { "f$it.example:1" }) { asked++
            false }
        assertEquals(1 + StunFallback.MAX_FALLBACKS, asked)
    }

    @Test fun `BD-7 no DNS question while the network is held`() {
        var resolved = 0
        val before = NetGuard.blocked
        NetGuard.blocked = { "VPN perdu" }
        try {
            assertFalse(StunFallback.answers(StunFallback.Server("x.example", 1), 200) { resolved++
                listOf(loopback) })
        } finally {
            NetGuard.blocked = before
        }
        assertEquals(0, resolved)
    }

    @Test fun `BD-7 the built-in fallbacks are valid and differ from the usual default`() {
        assertTrue(StunFallback.DEFAULT.isNotEmpty())
        StunFallback.DEFAULT.forEach { assertTrue(it, StunFallback.server(it) != null) }
        assertFalse(StunFallback.DEFAULT.any { "google" in it })
    }
}
