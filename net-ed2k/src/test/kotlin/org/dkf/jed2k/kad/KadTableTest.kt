package org.dkf.jed2k.kad

import org.dkf.jed2k.DhtInitialData
import org.dkf.jed2k.Time
import org.dkf.jed2k.protocol.Endpoint
import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.Serializable
import org.dkf.jed2k.protocol.kad.Kad2BootstrapReq
import org.dkf.jed2k.protocol.kad.Kad2BootstrapRes
import org.dkf.jed2k.protocol.kad.Kad2HelloReq
import org.dkf.jed2k.protocol.kad.Kad2Req
import org.dkf.jed2k.protocol.kad.KadEndpoint
import org.dkf.jed2k.protocol.kad.KadEntry
import org.dkf.jed2k.protocol.kad.KadId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** ED-84 to ED-89: the Kad table shaped like eMule's, filled, checked and saved. */
class KadTableTest {
    private val rnd = java.util.Random(7)
    private val self = id()

    private fun id() = KadId(Hash.fromBytes(ByteArray(16).also { rnd.nextBytes(it) }))

    /** Another /24 for each contact. */
    private fun ep(i: Int) = Endpoint(((i % 250) + 1 shl 16) or ((i / 250) + 1 shl 8) or 0x05, 4672)

    private fun full(nodes: Int, table: RoutingTable = RoutingTable(self, 10)): Pair<RoutingTable, List<KadId>> {
        val ids = List(nodes) { id() }
        ids.forEachIndexed { i, k -> table.nodeSeen(k, ep(i), 4662, 9) }
        return table to ids
    }

    private fun live(t: RoutingTable) = t.forEach({ true }, null)

    @After fun clock() { Time.updateCachedTime() }

    private fun forward(ms: Long) { Time.currentCachedTime.addAndGet(ms) }

    // ED-84
    @Test fun zonesAreEmules() {
        val (t, _) = full(20_000)
        val byLevel = (0 until t.bucketsCount).map { t.getBucket(it) }.groupBy { it.level }
        assertEquals("nothing above level 4 once full", 4, byLevel.keys.min())
        assertEquals("the 11 zones of level 4 that eMule never splits", (5L..15L).toSet(), byLevel.getValue(4).map { it.zone }.toSet())
        for (l in 5..8) assertEquals("level $l", (5L..9L).toSet(), byLevel.getValue(l).map { it.zone }.toSet())
        // 110 at level 4, 50 a level after: 20 000 nodes leave about ten full levels
        assertTrue("${live(t).size} live contacts", live(t).size in 450..700)
        assertTrue(t.numGlobalNodes() in 5_000..80_000)
    }

    @Test fun zonesCoverEverythingOnce() {
        val (t, _) = full(5_000)
        for (i in 0 until t.bucketsCount) {
            val b = t.getBucket(i)
            assertTrue("a zone never holds more than its size", b.liveNodes.size <= 10 && b.replacements.size <= 10)
            (b.liveNodes + b.replacements).forEach { assertEquals(i, t.findBucket(it.id)) }
            repeat(20) { assertEquals("a lookup stays in its zone", i, t.findBucket(t.randomIn(b))) }
        }
        assertEquals("our own zone is the last one", t.bucketsCount - 1, t.findBucket(self))
        assertEquals("one entry per address", live(t).size, live(t).map { it.endpoint.ip }.toSet().size)
    }

    @Test fun onlyProvenContactsSplitAZone() {
        val t = RoutingTable(self, 10)
        repeat(200) { t.heardAbout(id(), ep(it), 4662, 9) }
        assertEquals(1, t.bucketsCount)
        assertEquals(10, live(t).size)
        // one of the reserve answers: the full zone may now split for it
        repeat(10) { i -> live(t)[i].let { t.nodeSeen(it.id, it.endpoint, 4662, 9) } }
        val waiting = t.getBucket(0).replacements.first()
        t.nodeSeen(waiting.id, waiting.endpoint, 4662, 9)
        assertTrue(t.bucketsCount > 1)
        assertTrue(waiting.id in live(t).map { it.id })
    }

    // ED-85
    @Test fun closestContactsOfTheWholeTable() {
        val (t, _) = full(3_000)
        repeat(50) {
            val target = id()
            val expected = live(t).sortedWith { a, b -> KadId.compareRef(a.id, b.id, target) }.take(11).map { it.id }
            assertEquals(expected, t.findNode(target, false, 11).map { it.id })
        }
        val silent = live(t).first().also { it.timedOut() }
        assertFalse("a silent contact is not handed on", silent in t.findNode(silent.id, false, 5))
        assertTrue(silent in t.findNode(silent.id, true, 5))
    }

    // ED-86
    @Test fun versionAndPortAreKept() {
        val t = RoutingTable(self, 10)
        val a = id()
        t.heardAbout(a, ep(1), 4000, 8)
        t.nodeSeen(a, ep(1), 0, 0)
        live(t).single().let {
            assertTrue(it.isConfirmed)
            assertEquals(4000, it.portTcp)
            assertEquals(8, it.version.toInt())
        }
    }

    private fun saved(count: Int): DhtInitialData = DhtInitialData().apply {
        target = self
        udpKeySecret = 42
        repeat(count) { entries.add(NodeEntry(id(), ep(it), true, 60_000 + it, 9)) }
    }

    @Test fun theSavedFileKeepsThemAndTheOldOneIsRead() {
        val d = saved(300)
        val b = ByteBuffer.allocate(d.bytesCount()).order(ByteOrder.LITTLE_ENDIAN)
        d.put(b)
        assertFalse("the announced size is the real one", b.hasRemaining())
        b.flip()
        val back = DhtInitialData().apply { get(b.duplicate().order(ByteOrder.LITTLE_ENDIAN)) }
        assertEquals(d.entries.map { Triple(it.id, it.portTcp, it.version) }, back.entries.map { Triple(it.id, it.portTcp, it.version) })
        // the file as written before ED-86: contacts and secret only
        val before = b.duplicate().order(ByteOrder.LITTLE_ENDIAN).apply { limit(limit() - 4 - 3 * 300) }
        val old = DhtInitialData().apply { get(before) }
        assertEquals(300, old.entries.size)
        assertEquals(42, old.udpKeySecret)
        assertEquals(0, old.entries.first().portTcp)
        // cut in the middle of the added part
        val cut = b.duplicate().order(ByteOrder.LITTLE_ENDIAN).apply { limit(limit() - 5) }
        assertEquals(300, DhtInitialData().apply { get(cut) }.entries.size)
    }

    // ED-87
    @Test fun eachZoneIsExploredOnceThenEveryHour() {
        val (t, _) = full(3_000)
        forward(1_000_000)
        assertEquals("our own zone first, every 15 minutes", self, t.needRefresh())
        val seen = HashSet<Int>()
        repeat(t.bucketsCount) {
            forward(10_000)
            val target = t.needRefresh()
            assertNotNull("zone $it", target)
            assertTrue("each zone once", seen.add(t.findBucket(target)))
            forward(5_000)
            assertNull("10 s apart", t.needRefresh())
        }
        assertEquals(t.bucketsCount, seen.size)
        // from now on: at most one lookup every 45 s, each full zone once an hour
        var lookups = 0
        repeat(3600) {
            forward(1_000)
            if (t.needRefresh() != null) lookups++
        }
        val sparse = (0 until t.bucketsCount).count { t.getBucket(it).liveNodes.size < 5 }
        assertTrue("$lookups lookups an hour", lookups in 4..(t.bucketsCount + 4 + 4 * sparse) && lookups <= 84)
    }

    /** A tracker that never opens a socket: it notes what the node sends. */
    private inner class Sent : DhtTracker(4665, self, null) {
        val packets = ArrayList<Pair<Serializable, InetSocketAddress>>()
        override fun write(packet: Serializable, ep: InetSocketAddress): Boolean {
            packets += packet to ep
            return true
        }
        fun hellos() = packets.count { it.first is Kad2HelloReq }
    }

    // ED-88
    @Test fun tenContactsAreCheckedAMinute() {
        val sent = Sent()
        val n = NodeImpl(sent, self, 4665, null)
        full(1_000, n.table)
        live(n.table).take(3).forEach { it.setTimeoutCount(0xffff) }
        n.initialBootstrapRequired = false
        n.tick()
        assertEquals("only the three that never answered", 3, sent.hellos())
        forward(RoutingTable.CHECK_AFTER)
        sent.packets.clear()
        n.tick()
        assertEquals(NodeImpl.CHECKS_PER_ROUND, sent.hellos())
        repeat(30) {
            forward(1_000)
            n.tick()
        }
        assertEquals("the next ones a minute later", NodeImpl.CHECKS_PER_ROUND, sent.hellos())
        val asked = sent.packets.filter { it.first is Kad2HelloReq }.map { it.second }
        assertEquals("never the same one twice in ten minutes", asked.size, asked.toSet().size)
    }

    @Test fun bootstrapContactsAreGreetedBeforeBeingHandedOn() {
        val sent = Sent()
        val n = NodeImpl(sent, self, 4665, null)
        n.initialBootstrapRequired = false
        val from = ep(1)
        n.bootstrap(listOf(from))
        val res = Kad2BootstrapRes().apply {
            kid = id()
            repeat(20) { contacts.add(KadEntry(id(), KadEndpoint(ep(it + 2).ip, 4672, 4662), 9)) }
        }
        n.response(res, from.toInetSocketAddress())
        assertEquals("only the one that answered", 1, n.table.findNode(self, false, 50).size)
        n.tick()
        val greeted = sent.packets.filter { it.first is Kad2HelloReq }.map { it.second }
        assertTrue("all twenty: ${greeted.size}", greeted.size >= 20)
    }

    @Test fun aBootstrapAnswerHoldsProvenContactsOnly() {
        val sent = Sent()
        val n = NodeImpl(sent, self, 4665, null)
        repeat(8) { n.table.heardAbout(id(), ep(it), 4662, 9) }
        n.process(Kad2BootstrapReq(), ep(100).toInetSocketAddress())
        assertTrue(sent.packets.none { it.first is Kad2BootstrapRes })
        val proven = List(3) { id().also { i -> n.table.nodeSeen(i, ep(20 + it), 4662, 9) } }
        n.process(Kad2BootstrapReq(), ep(100).toInetSocketAddress())
        val answer = sent.packets.map { it.first }.filterIsInstance<Kad2BootstrapRes>().single()
        assertEquals(proven.toSet(), answer.contacts.map { it.kid }.toSet())
    }

    @Test fun contactsNotGreetedYetAreSavedToo() {
        val n = NodeImpl(Sent(), self, 4665, null)
        val waiting = saved(200).entries.toList()
        waiting.forEach(n::greet)
        n.table.nodeSeen(waiting[0].id, waiting[0].endpoint, 4662, 9)
        val all = ArrayList(live(n.table))
        n.addWaiting(all)
        assertEquals("none lost, none twice", waiting.map { it.id }.toSet(), all.map { it.id }.toSet())
        assertEquals(200, all.size)
    }

    @Test fun contactsAreCheckedRightAfterThePhoneStarts() {
        Time.currentCachedTime.set(60_000) // the clock counts from the phone's start
        val t = RoutingTable(self, 10)
        repeat(5) { t.heardAbout(id(), ep(it), 4662, 9) }
        assertEquals(5, t.toCheck(10).size)
        assertTrue("then not again at once", t.toCheck(10).isEmpty())
    }

    @Test fun anotherTcpPortIsJudgedAfresh() {
        val f = FirewallCheck()
        f.force(false)
        f.force(null)
        assertEquals(false, f.tcpFirewalled)
        f.tcpPortChanged()
        assertNull(f.tcpFirewalled)
        assertTrue(f.due())
    }

    @Test fun oneSilenceDoesNotGiveThePlaceToAnUnprovenContact() {
        val t = RoutingTable(self, 10)
        repeat(10) { t.nodeSeen(id(), ep(it), 4662, 9) }
        t.heardAbout(id(), ep(50), 4662, 9)
        val lost = live(t).first()
        t.nodeFailed(lost.id, lost.endpoint)
        assertTrue(lost in live(t))
        assertFalse(lost.isConfirmed)
    }

    @Test fun oneContactPerAddress() {
        val t = RoutingTable(self, 10)
        val first = NodeEntry(id(), ep(1), true, 4662, 9)
        val moved = Endpoint(ep(1).ip, 5000)
        t.addNode(first)
        t.nodeSeen(id(), moved, 4662, 9)
        assertEquals("the one that answers keeps its place", listOf(first.id), live(t).map { it.id })
        first.timedOut()
        t.heardAbout(first.id, first.endpoint, 4662, 9)
        assertFalse("hearsay does not bring it back", first.isConfirmed)
        val next = id()
        t.heardAbout(next, moved, 4662, 9)
        assertEquals(1, live(t).size)
        t.nodeSeen(next, moved, 4662, 9)
        assertEquals("silent, it gives way to the one that answered", listOf(next), live(t).map { it.id })
    }

    // ED-89
    @Test fun savedContactsAreGreetedFiftyASecond() {
        val sent = Sent()
        val n = NodeImpl(sent, self, 4665, null)
        n.initialBootstrapRequired = false
        repeat(120) { n.greet(NodeEntry(id(), ep(it), false, 4662, 9)) }
        n.greet(NodeEntry(id(), ep(3), false, 4662, 9))
        val each = List(4) {
            sent.packets.clear()
            n.tick()
            forward(1_000)
            sent.hellos()
        }
        assertEquals(listOf(50, 50, 20, 0), each)
        assertTrue(sent.packets.none { it.first is Kad2Req })
    }
}
