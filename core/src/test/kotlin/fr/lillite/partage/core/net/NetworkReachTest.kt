package fr.lillite.partage.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** BD-8, VT-R1: each network reachable or not, the likely cause and what to do. */
class NetworkReachTest {
    private fun port(
        p: MapProtocol, proofs: Set<Proof> = emptySet(), refusals: Set<Refusal> = emptySet(), v6: Set<Proof> = emptySet(),
        owner: String = "eMule", public: Int? = null, note: String? = null, ipv4: Boolean = true,
    ) = PortCheck(PortState(PortDecl(owner, p, 4662, "essai", ipv4 = ipv4), public, null, note = note), proofs, refusals, ipv6Proofs = v6)

    private fun ctx(vpn: Boolean = false, mobile: Boolean = false, box: String? = "198.51.100.7", tested: ReachCause? = null, v6: Boolean = true) =
        NetworkReaches.Context(vpn, mobile, box, ipv6Opened = v6, tested = tested)

    private fun one(c: NetworkReaches.Context, vararg live: PortCheck, last: List<PortCheck> = emptyList()) = NetworkReaches.of(live.toList(), last, c).single()

    private val low = setOf(Refusal.SERVER_LOW_ID)
    private val tcp = MapProtocol.TCP
    private val udp = MapProtocol.UDP

    @Test fun verdictsFollowRealTraffic() {
        assertEquals(ReachVerdict.REACHABLE, one(ctx(), port(tcp, setOf(Proof.INCOMING_TCP), low)).verdict)
        assertEquals("UDP only", ReachVerdict.PARTLY, one(ctx(), port(tcp, refusals = low), port(udp, setOf(Proof.KAD_UDP_OPEN))).verdict)
        assertEquals("IPv6 only", ReachVerdict.PARTLY, one(ctx(), port(tcp, refusals = low, v6 = setOf(Proof.INCOMING_TCP))).verdict)
        assertEquals(ReachVerdict.BLOCKED, one(ctx(), port(tcp, refusals = low), port(udp)).verdict)
        val unknown = one(ctx(), port(tcp), port(udp))
        assertEquals(ReachVerdict.UNKNOWN, unknown.verdict)
        assertNull(unknown.cause)
        assertTrue(unknown.lines.isEmpty())
        // a shared address lets nobody in, even before any check
        assertEquals(ReachVerdict.BLOCKED, one(ctx(box = "100.72.1.2"), port(tcp)).verdict)
    }

    @Test fun causesFromTheSurest() {
        val closed = port(tcp, refusals = low, public = 4662)
        fun cause(c: NetworkReaches.Context, p: PortCheck = closed) = one(c, p).cause
        assertEquals(ReachCause.VPN, cause(ctx(vpn = true, box = "100.72.1.2")))
        assertEquals(ReachCause.CGNAT, cause(ctx(box = "100.72.1.2")))
        assertEquals(ReachCause.DOUBLE_NAT, cause(ctx(box = "192.168.1.1")))
        assertEquals(ReachCause.DOUBLE_NAT, cause(ctx(tested = ReachCause.DOUBLE_NAT)))
        assertEquals(ReachCause.MOBILE, cause(ctx(mobile = true, box = null)))
        assertEquals(ReachCause.BOX_FILTERS, cause(ctx()))
        assertEquals(ReachCause.BOX_REFUSED, cause(ctx(), port(tcp, refusals = low, note = "UPnP : 718")))
        assertEquals(ReachCause.NOT_ASKED, cause(ctx(), port(tcp, refusals = low, ipv4 = false)))
        assertEquals(ReachCause.UNKNOWN, cause(ctx(), port(tcp, refusals = low)))
    }

    @Test fun nothingIsBlamedBeforeAPortIsKnownToBeClosed() {
        val r = one(ctx(), port(tcp, public = 4662), port(udp, setOf(Proof.INCOMING_UTP)))
        assertEquals(ReachVerdict.PARTLY, r.verdict)
        assertNull(r.cause)
        assertTrue(r.lines.isEmpty())
    }

    @Test fun eachNetworkHasItsOwnCause() {
        val closed = setOf(Refusal.TEST_SERVICE)
        val live = listOf(port(tcp, refusals = low), port(tcp, refusals = closed, owner = "BitTorrent"))
        fun causes(c: NetworkReaches.Context) = NetworkReaches.of(live, emptyList(), c).associate { it.owner to it.cause }
        assertEquals("seen on eMule's port only", mapOf("eMule" to ReachCause.BOX_FILTERS, "BitTorrent" to ReachCause.UNKNOWN), causes(ctx(tested = ReachCause.BOX_FILTERS)))
        assertEquals("the address is everybody's", setOf<ReachCause?>(ReachCause.CGNAT), causes(ctx(tested = ReachCause.CGNAT)).values.toSet())
        assertEquals(ReachCause.BOX_REFUSED, causes(ctx().copy(refused = { it == "eMule" }))["eMule"])
        assertEquals(ReachCause.NOT_ASKED, causes(ctx().copy(opens = { it != "eMule" }))["eMule"])
    }

    /** The outside test stays; what a network said then gives way to what it says now. */
    @Test fun theLastTestCompletesWhatIsKnownNow() {
        val tested = listOf(port(tcp, refusals = setOf(Refusal.TEST_SERVICE)))
        assertEquals(ReachVerdict.BLOCKED, one(ctx(), port(tcp), last = tested).verdict)
        val then = listOf(port(tcp, setOf(Proof.SERVER_HIGH_ID)))
        assertEquals("high ID then, low ID now", ReachVerdict.BLOCKED, one(ctx(), port(tcp, refusals = low), last = then).verdict)
        assertEquals(ReachVerdict.REACHABLE, one(ctx(), port(tcp), last = listOf(port(tcp, setOf(Proof.TEST_SERVICE)))).verdict)
    }

    @Test fun everyLineHasItsWords() {
        val all = listOf("eMule", "BitTorrent", "I2P").flatMap { o -> ReachVerdict.entries.map { o to it } }.flatMap { (o, v) ->
            ReachCause.entries.map { NetworkReach(o, v, it, ipv6Firewall = true, figures = null) }
        }
        all.forEach { r ->
            (r.lines + r.title).forEach { assertFalse(it.text(), it.text().startsWith("reach.") || it.text().isBlank()) }
        }
        val r = one(ctx(v6 = false), port(tcp, refusals = low, owner = "eMule"))
        assertTrue(r.ipv6Firewall)
        assertTrue(r.title.text().startsWith("eMule"))
    }
}
