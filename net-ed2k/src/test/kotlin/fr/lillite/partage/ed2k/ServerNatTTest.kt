package fr.lillite.partage.ed2k

import org.dkf.jed2k.ServerConnection
import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.server.CallbackRequestIncoming
import org.dkf.jed2k.protocol.server.IdChange
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ServerNatTTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    @Test fun proof_matches_the_server_test_vector() {
        // ed2k-server README: token 000102…0f, user hash 101112…1f, counter 1
        val token = ByteArray(16) { it.toByte() }
        val hash = ByteArray(16) { (0x10 + it).toByte() }
        assertArrayEquals(hex("57f631c901f652e692307db3ea25be83"), ServerNatT.mac(token, hash, 1))
        val p = ServerNatT.keepalivePayload(hash, token, true, 1)
        assertEquals(36, p.size)
        assertArrayEquals(hash, p.copyOf(16))
        assertArrayEquals(byteArrayOf(1, 0, 0, 0), p.copyOfRange(16, 20))
        assertEquals(16, ServerNatT.keepalivePayload(hash, null, false, 1).size)
        assertEquals(32, ServerNatT.keepalivePayload(hash, token, false, 1).size)
    }

    private fun info(size: Int): ByteArray {
        val b = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        b.put(byteArrayOf(5, 6, 7, 8)).putShort(4662).putShort(50000.toShort()).put(ByteArray(16) { 0xA })
        if (size >= 25) b.put(0)
        if (size >= 29) b.putInt(77)
        if (size >= 30) b.put(3)
        if (size >= 36) b.put(byteArrayOf(9, 9, 9, 9)).putShort(40000.toShort())
        return b.array()
    }

    @Test fun reads_every_length_of_0x61() {
        val short = ServerNatT.parseInfo(info(25))!!
        assertEquals(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(5, 6, 7, 8)), 50000), short.peer)
        assertEquals(4662, short.tcpPort)
        assertNull(short.peerId)
        assertEquals(-1, short.peerCrypt)
        assertEquals(77, ServerNatT.parseInfo(info(29))!!.peerId)
        assertEquals(3, ServerNatT.parseInfo(info(30))!!.peerCrypt)
        assertEquals(40000, ServerNatT.parseInfo(info(36))!!.own!!.port)
        assertNull(ServerNatT.parseInfo(ByteArray(24)))
    }

    @Test fun reads_the_wake_up_with_and_without_hash() {
        // the server's own test frames: 5.6.7.8, port 40000, requester 11, crypt 0
        val plain = byteArrayOf(5, 6, 7, 8, 0x40, 0x9C.toByte(), 11, 0, 0, 0, 0)
        val w = ServerNatT.parseWake(plain)!!
        assertEquals(40000, w.peer.port)
        assertEquals(11, w.requesterId)
        assertNull(w.hash)
        val hashed = byteArrayOf(5, 6, 7, 8, 0x40, 0x9C.toByte(), 0, 0, 0, 0, (0x03 or 0x80).toByte()) + ByteArray(16) { 0xA }
        val h = ServerNatT.parseWake(hashed)!!
        assertEquals(0, h.requesterId)
        assertNotNull(h.hash)
    }

    private class FakeLink : ServerNatT.Link {
        val sent = mutableListOf<Pair<Byte, ByteArray>>()
        override val address = InetSocketAddress(InetAddress.getByAddress(byteArrayOf(1, 2, 3, 4)), 4661)
        override val name = "test"
        override fun sendRaw(opcode: Byte, payload: ByteArray) { sent += opcode to payload }
    }

    private fun natt(clock: LongArray, udp: MutableList<Pair<ByteArray, InetSocketAddress>>, got: MutableList<NatRendezvous>) =
        ServerNatT(userHash = { ByteArray(16) { 0x20 } }, udpPort = { 4672 }, cryptMode = { 1 }, now = { clock[0] }).apply {
            udpSend = { _, _, p, to -> udp += p to to }
            transport = NatPunchTransport { got += it }
        }

    @Test fun silent_without_transport() {
        val n = ServerNatT(userHash = { ByteArray(16) }, udpPort = { 4672 }, cryptMode = { 1 })
        assertEquals(0, n.clientUdpPort())
        val link = FakeLink()
        val key = n.stateOf(link)
        n.login(key, 5, ServerConnection.SRV_TCPFLG_LOWID_HOLEPUNCH, false)
        assertFalse(n.ask(key, 9, Hash.random(false)))
        assertTrue(link.sent.isEmpty())
    }

    @Test fun requester_flow() {
        val clock = longArrayOf(1_000_000)
        val udp = mutableListOf<Pair<ByteArray, InetSocketAddress>>()
        val got = mutableListOf<NatRendezvous>()
        val n = natt(clock, udp, got)
        assertEquals(4672, n.clientUdpPort())
        val link = FakeLink()
        val key = n.stateOf(link)
        // a server without 0x20000: no request
        n.login(key, 5, 0, false)
        assertFalse(n.ask(key, 77, Hash.random(false)))
        n.login(key, 5, ServerConnection.SRV_TCPFLG_LOWID_HOLEPUNCH, false)
        assertEquals("keepalive at login", 1, udp.size)
        assertEquals(4665, udp[0].second.port)
        val file = Hash.random(false)
        assertTrue(n.ask(key, 77, file))
        assertEquals(1, link.sent.size)
        assertEquals(ServerConnection.OP_HOLEPUNCH_REQUEST, link.sent[0].first)
        val req = ByteBuffer.wrap(link.sent[0].second).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(77, req.int)
        assertEquals(4672, req.short.toInt() and 0xFFFF)
        // re-sent every 10 s, 3 times in all
        clock[0] += 10_000; n.tick(key, clock[0])
        clock[0] += 10_000; n.tick(key, clock[0])
        clock[0] += 10_000; n.tick(key, clock[0])
        assertEquals(3, link.sent.size)
        // the answer names peer 77: ours, with the file, and we dial (role 0)
        n.packet(key, ServerConnection.OP_HOLEPUNCH_INFO, info(30))
        assertEquals(1, got.size)
        assertArrayEquals(file.value, got[0].fileHash)
        assertTrue(got[0].dial)
        assertTrue(got[0].binding)
        // an answer for someone else's request: we are the target
        n.packet(key, ServerConnection.OP_HOLEPUNCH_INFO, info(30).also { it[24] = 1 })
        assertNull(got[1].fileHash)
        assertFalse(got[1].dial)
    }

    @Test fun target_wake_up_sends_keepalives_and_punches() {
        val clock = longArrayOf(1_000_000)
        val udp = mutableListOf<Pair<ByteArray, InetSocketAddress>>()
        val got = mutableListOf<NatRendezvous>()
        val n = natt(clock, udp, got)
        val key = n.stateOf(FakeLink())
        n.login(key, 5, ServerConnection.SRV_TCPFLG_LOWID_HOLEPUNCH, true)
        udp.clear()
        n.packet(key, ServerConnection.OP_NATT_WAKE, byteArrayOf(5, 6, 7, 8, 0x40, 0x9C.toByte(), 11, 0, 0, 0, 1))
        assertEquals(1, got.size)
        assertFalse(got[0].dial)
        Thread.sleep(1_500)
        assertEquals("0x9F at 0, 0.5 and 1 s", 3, synchronized(udp) { udp.size })
        // our own ID reflected: ignored
        n.packet(key, ServerConnection.OP_NATT_WAKE, byteArrayOf(5, 6, 7, 8, 0x40, 0x9C.toByte(), 5, 0, 0, 0, 1))
        assertEquals(1, got.size)
    }

    @Test fun failure_ends_the_request_and_crypt_rules_hold() {
        val clock = longArrayOf(1_000_000)
        val got = mutableListOf<NatRendezvous>()
        val n = natt(clock, mutableListOf(), got)
        val link = FakeLink()
        val key = n.stateOf(link)
        n.login(key, 5, ServerConnection.SRV_TCPFLG_LOWID_HOLEPUNCH, false)
        assertTrue(n.ask(key, 77, Hash.random(false)))
        n.packet(key, ServerConnection.OP_HOLEPUNCH_FAIL, byteArrayOf(77, 0, 0, 0, 2))
        clock[0] += 10_000; n.tick(key, clock[0])
        assertEquals("no resend after 0x62", 1, link.sent.size)
        // a peer that requires obfuscation with us at « support »: fine; with us off: refused
        val off = ServerNatT(userHash = { ByteArray(16) }, udpPort = { 4672 }, cryptMode = { 0 }).apply {
            udpSend = { _, _, _, _ -> }
            transport = NatPunchTransport { got += it }
        }
        val k2 = off.stateOf(FakeLink())
        off.packet(k2, ServerConnection.OP_HOLEPUNCH_INFO, info(30).also { it[29] = 0x07 })
        assertEquals(0, got.size)
    }

    @Test fun long_id_change_and_callback_with_hash() {
        val idc = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(5).putInt(0x1205DD).putInt(4661).putInt(0x04030201).putInt(4661).putInt(51000).array()
        val v = IdChange()
        v.get(ByteBuffer.wrap(idc).order(ByteOrder.LITTLE_ENDIAN), 24)
        assertEquals(5, v.clientId)
        assertEquals(51000, v.seenTcpPort)
        val cb = ByteBuffer.allocate(23).order(ByteOrder.LITTLE_ENDIAN)
            .put(byteArrayOf(1, 2, 3, 4)).putShort(4662).put(0x03).put(ByteArray(16) { 7 }).array()
        val r = CallbackRequestIncoming()
        r.get(ByteBuffer.wrap(cb).order(ByteOrder.LITTLE_ENDIAN), 23)
        assertEquals(4662, r.point.port)
        assertEquals(3, r.cryptOptions)
        assertArrayEquals(ByteArray(16) { 7 }, r.userHash)
        val old = CallbackRequestIncoming()
        old.get(ByteBuffer.wrap(cb.copyOf(6)).order(ByteOrder.LITTLE_ENDIAN), 6)
        assertNull(old.userHash)
    }
}
