package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Category
import fr.lillite.partage.core.SearchQuery
import org.dkf.jed2k.kad.IndexedImpl
import org.dkf.jed2k.kad.KadGuard
import org.dkf.jed2k.kad.KadSearchExpr
import org.dkf.jed2k.kad.NodeImpl
import org.dkf.jed2k.protocol.Endpoint
import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.kad.KadId
import org.dkf.jed2k.protocol.kad.KadSearchEntry
import org.dkf.jed2k.protocol.server.search.SearchRequest
import org.dkf.jed2k.protocol.tag.Tag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Kad search plan and filters, search expressions, protections and index limits. */
class KadRulesTest {
    private fun entry(name: String, size: Long, type: String? = null, id: KadId = KadId(Hash.random(false))) =
        KadSearchEntry(id).apply {
            info.add(Tag.tag(Tag.TAG_FILENAME, null, name))
            info.add(Tag.varInt(Tag.TAG_FILESIZE, size))
            type?.let { info.add(Tag.tag(Tag.TAG_FILETYPE, null, it)) }
        }

    private fun bytes(r: SearchRequest): ByteArray {
        val b = ByteBuffer.allocate(r.bytesCount()).order(ByteOrder.LITTLE_ENDIAN)
        r.put(b)
        return b.array()
    }

    /**
     * eMule/eMuleAI refuse a serving buddy that they asked for a firewall check less than 180 s ago
     * (CClientList::IsKadFirewallCheckIP): our answer waits for the end of that window when it can
     * still pass their NAT.
     */
    @Test fun buddyAnswerWaitsForTheFirewallCheckWindow() {
        val now = 1_000_000L
        assertEquals(now, NodeImpl.buddyAnswerTime(null, now))
        assertEquals(now, NodeImpl.buddyAnswerTime(now - NodeImpl.FIREWALL_COLLISION_MS, now))
        // firewall check 90 s before the request: answered 92 s later, before their NAT forgets us
        val fw = now - 90_000
        assertEquals(fw + NodeImpl.FIREWALL_COLLISION_MS, NodeImpl.buddyAnswerTime(fw, now))
        assertTrue(NodeImpl.buddyAnswerTime(fw, now) - now <= NodeImpl.ANSWER_DEADLINE_MS)
        // eMuleAI case seen in the interop test (check at 73 s, request at 134 s): 121 s would be
        // too late, as would a check just before the request
        assertEquals(-1L, NodeImpl.buddyAnswerTime(now - 61_000, now))
        assertEquals(-1L, NodeImpl.buddyAnswerTime(now - 1_000, now))
    }

    /** A node rechecking its port after 5 minutes (small network) must get its TCP test again. */
    @Test fun tcpProbeLimitAllowsOurOwnRecheck() {
        assertTrue(org.dkf.jed2k.kad.DhtTracker.PROBE_EVERY_MS < org.dkf.jed2k.kad.FirewallCheck.RECHECK_SMALL_MS)
    }

    /** CX-56: what Kad proved on the old network (TCP reached, UDP from unknown nodes) is forgotten on a new one. */
    @Test fun firewallCheckForgetsTheOldNetwork() {
        val f = org.dkf.jed2k.kad.FirewallCheck()
        val node = Endpoint(0x0A000001, 4672)
        f.begin()
        f.asked(node)
        f.ack(node)
        f.request(0x0B000001)
        f.request(0x0C000001)
        assertEquals(false, f.tcpFirewalled)
        assertTrue(f.isUdpOpen)
        assertFalse(f.due())
        f.networkChanged()
        assertEquals(null, f.tcpFirewalled)
        assertFalse(f.isUdpOpen)
        // checked again at once
        assertTrue(f.due())
        // a node we wrote to before still proves nothing
        f.wrote(0x0D000001)
        f.networkChanged()
        f.request(0x0D000001)
        f.request(0x0E000001)
        assertFalse(f.isUdpOpen)
    }

    @Test fun onlyTheInternetProvesKadOpen() {
        fun ip(s: String) = java.net.InetAddress.getByName(s)
        listOf("192.168.1.30", "10.0.0.4", "172.20.1.1", "100.64.3.4", "100.127.255.1", "127.0.0.1", "169.254.1.1")
            .forEach { assertFalse(it, org.dkf.jed2k.kad.FirewallCheck.fromInternet(ip(it))) }
        listOf("82.64.1.2", "100.128.0.1", "100.63.255.1").forEach { assertTrue(it, org.dkf.jed2k.kad.FirewallCheck.fromInternet(ip(it))) }
    }

    @Test fun firewallCheckRetriesSoonWhenNoNodeCouldBeAsked() {
        assertEquals(org.dkf.jed2k.kad.FirewallCheck.RECHECK_EMPTY_MS, org.dkf.jed2k.kad.FirewallCheck.waitAfter(0))
        assertEquals(org.dkf.jed2k.kad.FirewallCheck.RECHECK_SMALL_MS, org.dkf.jed2k.kad.FirewallCheck.waitAfter(2))
        assertEquals(org.dkf.jed2k.kad.FirewallCheck.RECHECK_MS, org.dkf.jed2k.kad.FirewallCheck.waitAfter(3))
    }

    @Test fun repairsDoubleEncodedText() {
        assertEquals("Très bonne copie", KadNote.fixUtf8("TrÃ¨s bonne copie"))
        assertEquals("Très bonne copie", KadNote.fixUtf8("Très bonne copie"))
        assertEquals("plain", KadNote.fixUtf8("plain"))
        assertEquals("日本語", KadNote.fixUtf8("日本語"))
    }

    @Test fun kadQueryAsksForTheLongestWord() {
        val p = Ed2kEngine.kadQuery(SearchQuery("le grand voyage NOT extraordinaire"))!!
        assertEquals("voyage", p.keyword)
        assertNotNull(p.expression)
        assertEquals(null, Ed2kEngine.kadQuery(SearchQuery("a b")))
    }

    @Test fun ownFilter() {
        val q = SearchQuery("grand voyage", category = Category.VIDEO, minSize = 1000)
        assertTrue(Ed2kEngine.kadMatches(q, "Le.Grand.Voyage.2024.mkv", 5000))
        assertFalse(Ed2kEngine.kadMatches(q, "Le.Grand.Voyage.2024.mkv", 500))
        assertFalse(Ed2kEngine.kadMatches(q, "Le.Grand.Voyage.2024.mp3", 5000))
        assertFalse(Ed2kEngine.kadMatches(q, "Le.Petit.Voyage.mkv", 5000))
        assertTrue(Ed2kEngine.kadMatches(SearchQuery("voyage", category = Category.ARCHIVE), "voyage.iso", 1))
        assertTrue(Ed2kEngine.kadMatches(SearchQuery("ete"), "Été indien.mp3", 1))
    }

    @Test fun searchExpressionFromJed2kIsUnderstood() {
        val r = SearchRequest.makeRequest(1000, 10_000, 0, 0, "Video", "mkv", "", 0, 0, "grand voyage NOT petit")
        val expr = KadSearchExpr.parse(bytes(r))!!
        assertTrue(expr.matches(entry("le grand voyage.mkv", 5000, "Video")))
        assertFalse(expr.matches(entry("le grand voyage.avi", 5000, "Video")))
        assertFalse(expr.matches(entry("le grand voyage.mkv", 50_000, "Video")))
        assertFalse(expr.matches(entry("le grand petit voyage.mkv", 5000, "Video")))
        assertFalse(expr.matches(entry("le grand voyage.mkv", 5000, "Audio")))
        assertEquals(null, KadSearchExpr.parse(byteArrayOf(0x00, 0x00, 0x01)))
    }

    private fun ip(a: Int, b: Int, c: Int, d: Int) = a or (b shl 8) or (c shl 16) or (d shl 24)

    @Test fun guardContacts() {
        val g = KadGuard()
        assertTrue(g.acceptContact(Endpoint(ip(81, 2, 3, 4), 4672)))
        assertFalse(g.acceptContact(Endpoint(ip(10, 0, 0, 1), 4672)))
        assertFalse(g.acceptContact(Endpoint(ip(127, 0, 0, 1), 4672)))
        assertFalse(g.acceptContact(Endpoint(ip(100, 64, 0, 1), 4672)))
        assertFalse(g.acceptContact(Endpoint(ip(239, 0, 0, 1), 4672)))
        g.isAllowLan = true
        assertTrue(g.acceptContact(Endpoint(ip(10, 0, 0, 1), 4672)))
        g.setBlocked { it.hostAddress == "81.2.3.4" }
        assertFalse(g.acceptContact(Endpoint(ip(81, 2, 3, 4), 4672)))
        assertFalse(g.acceptFrom(InetSocketAddress("81.2.3.4", 4672)))
    }

    @Test fun guardRequestLimitsAndBans() {
        val g = KadGuard()
        val from = InetSocketAddress("81.2.3.5", 4672)
        val limit = KadGuard.Kind.HELLO.perMinute
        repeat(limit) { assertTrue(g.allowRequest(from, KadGuard.Kind.HELLO)) }
        assertFalse(g.allowRequest(from, KadGuard.Kind.HELLO))
        assertTrue("other kinds are counted apart", g.allowRequest(from, KadGuard.Kind.SEARCH))
        repeat(limit * 5) { g.allowRequest(from, KadGuard.Kind.HELLO) }
        assertFalse("banned after a flood", g.acceptFrom(from))
        assertEquals(1, g.banned)
    }

    @Test fun routingTableSubnetLimit() {
        val t = org.dkf.jed2k.kad.RoutingTable(KadId(Hash.random(false)), 10)
        t.setGuard(KadGuard())
        for (i in 1..40) {
            val e = org.dkf.jed2k.kad.NodeEntry(KadId(Hash.random(false)), Endpoint(ip(81, 2, 3, i), 4672), true, 4662, 8.toByte())
            t.addNode(e)
        }
        val added = t.forEach({ true }, { true }).size
        assertTrue("au plus ${KadGuard.MAX_PER_SUBNET} contacts du même /24 : $added", added <= KadGuard.MAX_PER_SUBNET)
    }

    @Test fun indexKeepsOneSourcePerIp() {
        val idx = IndexedImpl()
        val file = KadId(Hash.random(false))
        fun src(ipTag: Long) = entry("x", 1).apply { info.addFirst(Tag.tag(Tag.TAG_SOURCEIP, null, ipTag.toInt())) }
        idx.addSource(file, src(1234), 1)
        idx.addSource(file, src(1234), 2)
        idx.addSource(file, src(5678), 3)
        assertEquals(2, idx.getSourceByHash(file).size)
        assertEquals(2, idx.totalSources)
        val note = entry("x", 1).apply { info.add(Tag.varInt(Tag.TAG_FILERATING, 4)) }
        idx.addNote(file, note, 1)
        idx.addNote(file, note, 2)
        assertEquals(1, idx.getNotesByHash(file).size)
    }

    @Test fun obfuscatedClientUdpRoundTrip() {
        val hash = ByteArray(16) { it.toByte() }
        val ip = byteArrayOf(10, 77, 0, 1)
        val plain = byteArrayOf(0xC5.toByte(), 0x91.toByte(), 0, 0, 3, 0)
        val enc = org.dkf.jed2k.crypt.UdpObfuscation.encryptClient(plain, hash, ip, java.util.Random(1))!!
        assertTrue(org.dkf.jed2k.crypt.UdpObfuscation.maybeEncrypted(enc[0]))
        assertEquals(plain.toList(), org.dkf.jed2k.crypt.UdpObfuscation.decryptClient(enc, enc.size, hash, ip)!!.toList())
        assertEquals(null, org.dkf.jed2k.crypt.UdpObfuscation.decryptClient(enc, enc.size, ByteArray(16), ip))
    }
    @Test
    fun kadPacketKeyedWithOurKadIdIsDecoded() {
        // vector built outside jed2k (Python, MD5 + RC4) from eMule's EncryptedDatagramSocket case 0:
        // marker 0x40, random part 12 34, padding byte 0x32 (low nibble: 2 bytes), verify keys, KADEMLIA2_PING
        val kadId = ByteArray(16) { it.toByte() }
        val enc = intArrayOf(
            0x40, 0x12, 0x34, 0x23, 0xE7, 0xDB, 0x85, 0x22, 0x92, 0x0F, 0x7B, 0xF8, 0xFC, 0x89, 0x0E,
            0x93, 0x8C, 0xBE, 0x95, 0x7D, 0x01, 0x73,
        ).map { it.toByte() }.toByteArray()
        val plain = org.dkf.jed2k.crypt.UdpObfuscation.decryptKad(enc, enc.size, kadId)!!
        assertEquals(listOf(0xE4, 0x21, 0x09, 0x08).map { it.toByte() }, plain.toList())
        assertEquals(null, org.dkf.jed2k.crypt.UdpObfuscation.decryptKad(enc, enc.size, ByteArray(16)))
        val again = org.dkf.jed2k.crypt.UdpObfuscation.encryptKad(plain, kadId, java.util.Random(3))!!
        assertTrue(org.dkf.jed2k.crypt.UdpObfuscation.maybeEncrypted(again[0]))
        assertEquals(0, again[0].toInt() and 3)
        assertEquals(plain.toList(), org.dkf.jed2k.crypt.UdpObfuscation.decryptKad(again, again.size, kadId)!!.toList())
    }
}
