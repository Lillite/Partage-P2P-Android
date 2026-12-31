package fr.lillite.partage.ed2k

import org.dkf.jed2k.ServerConnection
import org.dkf.jed2k.crypt.UdpObfuscation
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
        // later, an answer for someone else's request: we are the target
        clock[0] += ServerNatT.REPEAT_MS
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

    // ---- TM-1: Lugdunum's callback, and clients of servers where we are not logged in ----

    private val server = InetSocketAddress(InetAddress.getByAddress(byteArrayOf(1, 2, 3, 4)), 4661)
    private val lugdunum = ServerConnection.SRVCAP_NATTRAVERSAL
    private val key = 0x5A17C0DE

    private inner class Raw(n: ServerNatT) {
        /** What the server reads (decrypted), and where it was sent. */
        val got = mutableListOf<Pair<ByteArray, InetSocketAddress>>()
        val wanted = mutableListOf<InetSocketAddress>()
        init {
            n.rawSend = { d, to -> got += UdpObfuscation.decryptToServer(d, d.size, key)!! to to }
            n.wantKey = { wanted += it }
        }
        fun u32(i: Int, at: Int) = ByteBuffer.wrap(got[i].first).order(ByteOrder.LITTLE_ENDIAN).getInt(at)
    }

    private fun access(flags: Long = ServerUdpAccess.UDP_FLAG_FOREIGN_CALLBACK, at: InetSocketAddress = server) = ServerUdpAccess(at, key, 4673, flags)

    private fun wake(id: Int, crypt: Int = 0, hash: ByteArray? = null): ByteArray =
        ByteBuffer.allocate(11 + (hash?.size ?: 0)).order(ByteOrder.LITTLE_ENDIAN)
            .put(byteArrayOf(5, 6, 7, 8)).putShort(40000.toShort()).putInt(id).put(crypt.toByte()).also { b -> hash?.let(b::put) }.array()

    private fun fromServer(op: Byte, body: ByteArray, k: Int = key) =
        UdpObfuscation.encryptFromServer(byteArrayOf(0xE3.toByte(), op) + body, k, java.util.Random(4))!!

    @Test fun server_way_obfuscation_reads_back_in_its_own_direction_only() {
        val plain = ByteArray(27) { it.toByte() }
        val up = UdpObfuscation.encryptToServer(plain, key, java.util.Random(1))!!
        assertArrayEquals(plain, UdpObfuscation.decryptToServer(up, up.size, key))
        assertNull(UdpObfuscation.decryptFromServer(up, up.size, key))
        assertNull(UdpObfuscation.decryptToServer(up, up.size, key + 1))
        assertNull(UdpObfuscation.encryptToServer(plain, 0, java.util.Random(1)))
    }

    @Test fun lugdunum_callback_waits_for_the_key_then_the_answer_makes_us_dial() {
        val clock = longArrayOf(1_000_000)
        val got = mutableListOf<NatRendezvous>()
        val n = natt(clock, mutableListOf(), got)
        val raw = Raw(n)
        val link = FakeLink()
        val k = n.stateOf(link)
        n.login(k, 5, lugdunum, true)
        assertEquals("its key is asked at login", listOf(server), raw.wanted)
        val file = Hash.random(false)
        assertFalse("an even low ID does not read callbacks", n.ask(k, 78, file))
        assertTrue(n.ask(k, 77, file))
        assertTrue("nothing without the key", raw.got.isEmpty())
        n.onServerStatus(access(flags = 0))
        clock[0] += 1_000; n.tick(k, clock[0])
        val (d, to) = raw.got.single()
        assertEquals(4673, to.port)
        assertEquals(10, d.size)
        assertEquals(ServerNatT.OP_NAT_CALLBACKREQUEST, d[1])
        assertEquals(77, raw.u32(0, 2)); assertEquals("we say our ID there", 5, raw.u32(0, 6))
        assertTrue("0x60 is not for Lugdunum", link.sent.isEmpty())
        // the other asks for us in return, over TCP or UDP: that is its address
        assertTrue(n.onServerDatagram(fromServer(ServerNatT.OP_NAT_CALLBACKREQUESTED_UDP, wake(77)), InetSocketAddress(server.address, 4673)))
        val r = got.single()
        assertTrue(r.dial)
        assertArrayEquals(file.value, r.fileHash)
        assertEquals(JoinWay.SERVER, r.way)
        assertEquals(1, n.stats.callbackAnswers)
        clock[0] += 60_000; n.tick(k, clock[0])
        assertEquals("answered: not asked again", 1, raw.got.size)
    }

    @Test fun woken_through_lugdunum_we_punch_and_ask_for_the_other_in_return() {
        val clock = longArrayOf(1_000_000)
        val got = mutableListOf<NatRendezvous>()
        val n = natt(clock, mutableListOf(), got)
        val raw = Raw(n)
        val k = n.stateOf(FakeLink())
        n.login(k, 5, lugdunum, true)
        n.onServerStatus(access())
        n.packet(k, ServerConnection.OP_NATT_WAKE, wake(77))
        assertFalse(got.single().dial)
        assertEquals("dials all the same if the other does not", ServerNatT.WAKE_DIAL_MS, got.single().dialAfterMs)
        assertEquals(77, raw.u32(0, 2))
        // the server repeats itself: nothing more
        n.packet(k, ServerConnection.OP_NATT_WAKE, wake(77))
        assertEquals(1, got.size); assertEquals(1, raw.got.size)
    }

    @Test fun a_lost_reverse_request_is_repeated_twice_at_most() {
        val clock = longArrayOf(1_000_000)
        val got = mutableListOf<NatRendezvous>()
        val n = natt(clock, mutableListOf(), got)
        val raw = Raw(n)
        val k = n.stateOf(FakeLink())
        n.login(k, 5, lugdunum, true)
        n.packet(k, ServerConnection.OP_NATT_WAKE, wake(77))
        assertTrue("the key is not known yet", raw.got.isEmpty())
        n.onServerStatus(access())
        val answers = (1..9).count { clock[0] += 1_000; val before = raw.got.size; n.packet(k, ServerConnection.OP_NATT_WAKE, wake(77)); raw.got.size > before }
        assertEquals(ServerNatT.REVERSE_RESENDS, answers)
        assertEquals("one meeting", 1, got.size)
        assertTrue(got.single().woken)
    }

    /** Two apps that both answer must not go on answering each other. */
    @Test fun the_requester_does_not_answer_a_repeated_answer() {
        val clock = longArrayOf(1_000_000)
        val got = mutableListOf<NatRendezvous>()
        val n = natt(clock, mutableListOf(), got)
        val raw = Raw(n)
        val k = n.stateOf(FakeLink())
        n.login(k, 5, lugdunum, true)
        n.onServerStatus(access())
        assertTrue(n.ask(k, 77, Hash.random(false)))
        n.packet(k, ServerConnection.OP_NATT_WAKE, wake(77))
        clock[0] += 5_000
        n.packet(k, ServerConnection.OP_NATT_WAKE, wake(77))
        assertEquals(1, raw.got.size)
        assertEquals(1, got.size)
        assertFalse(got.single().woken)
    }

    /** ed2k-server sends each 0x61 three times, and a source comes back in every answer of the servers. */
    @Test fun a_client_already_joined_is_not_introduced_again() {
        val clock = longArrayOf(1_000_000)
        val got = mutableListOf<NatRendezvous>()
        val n = natt(clock, mutableListOf(), got)
        val link = FakeLink()
        val k = n.stateOf(link)
        n.login(k, 5, ServerConnection.SRV_TCPFLG_LOWID_HOLEPUNCH, false)
        val file = Hash.random(false)
        assertTrue(n.ask(k, 77, file))
        repeat(3) { n.packet(k, ServerConnection.OP_HOLEPUNCH_INFO, info(29)); clock[0] += 1_500 }
        assertEquals("the repeats change nothing", 1, got.size)
        assertArrayEquals(file.value, got.single().fileHash)
        var open = true
        n.linked = { peer, _ -> open && peer == got[0].peer }
        clock[0] += 3_600_000
        assertTrue(n.ask(k, 77, file))
        assertEquals("joined: the server is left alone", 1, link.sent.size)
        open = false
        assertTrue(n.ask(k, 77, file))
        assertEquals(2, link.sent.size)
    }

    @Test fun nothing_is_asked_when_encryption_is_required() {
        val n = ServerNatT(userHash = { ByteArray(16) }, udpPort = { 4672 }, cryptMode = { 3 })
        n.udpSend = { _, _, _, _ -> }
        n.transport = NatPunchTransport { }
        assertEquals("not announced to servers", 0, n.clientUdpPort())
    }

    @Test fun introductions_nobody_asked_for_are_limited() {
        val clock = longArrayOf(1_000_000)
        val got = mutableListOf<NatRendezvous>()
        val n = natt(clock, mutableListOf(), got)
        val k = n.stateOf(FakeLink())
        n.login(k, 5, lugdunum, true)
        for (i in 1..200) { n.packet(k, ServerConnection.OP_NATT_WAKE, wake(100 + 2 * i)) }
        assertEquals(ServerNatT.ACTIONS_PER_MINUTE, got.size)
        clock[0] += 61_000
        n.packet(k, ServerConnection.OP_NATT_WAKE, wake(9))
        assertEquals(ServerNatT.ACTIONS_PER_MINUTE + 1, got.size)
    }

    @Test fun a_client_of_another_server_is_introduced_by_that_server() {
        val clock = longArrayOf(1_000_000)
        val got = mutableListOf<NatRendezvous>()
        val n = natt(clock, mutableListOf(), got)
        val raw = Raw(n)
        val file = Hash.random(false)
        assertFalse("no key yet", n.askForeign(server, 77, file))
        assertEquals(listOf(server), raw.wanted)
        n.onServerStatus(access(flags = 0))
        assertFalse("the server does not offer it", n.askForeign(server, 77, file))
        n.onServerStatus(access())
        assertTrue(n.askForeign(server, 77, file))
        val d = raw.got.single().first
        assertEquals(27, d.size)
        assertEquals(77, raw.u32(0, 2)); assertEquals("no ID of ours there", 0, raw.u32(0, 6))
        assertArrayEquals(ByteArray(16) { 0x20 }, d.copyOfRange(11, 27))
        val hash = ByteArray(16) { 0x33 }
        val answer = fromServer(ServerNatT.OP_NAT_CALLBACKREQUESTED_UDP, wake(77, 0x81, hash))
        assertFalse("not from another address", n.onServerDatagram(answer, InetSocketAddress(InetAddress.getByAddress(byteArrayOf(9, 9, 9, 9)), 4673)))
        assertTrue(n.onServerDatagram(answer, InetSocketAddress(server.address, 4673)))
        val r = got.single()
        assertTrue(r.dial)
        assertArrayEquals(hash, r.peerHash); assertArrayEquals(file.value, r.fileHash)
        assertEquals(JoinWay.OTHER_SERVER, r.way)
        n.foreignTick(clock[0] + 6_000)
        assertEquals("answered: not asked again", 1, raw.got.size)
        assertFalse("the same client is not asked twice", n.askForeign(server, 77, file))
    }

    @Test fun other_servers_are_never_asked_more_than_they_accept() {
        val clock = longArrayOf(1_000_000)
        val n = natt(clock, mutableListOf(), mutableListOf())
        val raw = Raw(n)
        n.onServerStatus(access())
        val f = Hash.random(false)
        assertEquals("a burst", ServerNatT.FOREIGN_BURST, (1..50).count { n.askForeign(server, 2 * it + 1, f) })
        var all = ServerNatT.FOREIGN_BURST
        for (s in 1..300) { clock[0] += 1_000; if (n.askForeign(server, 1001 + 2 * s, f)) all++ }
        assertEquals("clients in 10 minutes", ServerNatT.FOREIGN_TARGETS, all)
        assertEquals("each said once, resends apart", all, raw.got.size)
        // another network: the keys were for the old address
        n.networkChanged()
        clock[0] += 700_000
        assertFalse(n.askForeign(server, 5, f))
    }
}
