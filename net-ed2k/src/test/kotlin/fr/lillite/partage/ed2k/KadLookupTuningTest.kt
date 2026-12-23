package fr.lillite.partage.ed2k

import org.dkf.jed2k.kad.DhtTracker
import org.dkf.jed2k.kad.KadTuning
import org.dkf.jed2k.kad.Listener
import org.dkf.jed2k.kad.NodeEntry
import org.dkf.jed2k.kad.NodeImpl
import org.dkf.jed2k.kad.RpcManager
import org.dkf.jed2k.protocol.Endpoint
import org.dkf.jed2k.protocol.Serializable
import org.dkf.jed2k.protocol.kad.Kad2Req
import org.dkf.jed2k.protocol.kad.Kad2Res
import org.dkf.jed2k.protocol.kad.Kad2SearchKeysReq
import org.dkf.jed2k.protocol.kad.Kad2SearchRes
import org.dkf.jed2k.protocol.kad.KadId
import org.dkf.jed2k.protocol.kad.KadSearchEntry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress

/** RS-3, RS-4, RS-34: what a Kad keyword lookup sends, on a node whose packets are recorded. */
class KadLookupTuningTest {
    private val target = KadId.fromString("10000000000000000000000000000000")
    private val sent = ArrayList<Pair<Serializable, InetSocketAddress>>()
    private val tracker = object : DhtTracker(4672, KadId.fromString("f0000000000000000000000000000000"), null) {
        override fun write(packet: Serializable, ep: InetSocketAddress): Boolean {
            sent += packet to ep
            return true
        }
    }
    private val node: NodeImpl =
        DhtTracker::class.java.getDeclaredField("node").apply { isAccessible = true }.get(tracker) as NodeImpl
    private val rpc: RpcManager =
        NodeImpl::class.java.getDeclaredField("rpc").apply { isAccessible = true }.get(node) as RpcManager
    private val saved = Triple(KadTuning.findValueMore, KadTuning.directTolerance, KadTuning.retryMute)

    @Before fun on() {
        KadTuning.findValueMore = true
        KadTuning.directTolerance = true
        KadTuning.retryMute = true
    }

    @After fun restore() {
        KadTuning.findValueMore = saved.first
        KadTuning.directTolerance = saved.second
        KadTuning.retryMute = saved.third
    }

    /** Node k: within the tolerance when [near] (top 32 bits of the distance under 2^24), else far. */
    private fun add(k: Int, near: Boolean): InetSocketAddress {
        val id = KadId.fromString((if (near) "100000%02x" else "3%x000000").format(k) + "0".repeat(24))
        val ep = InetSocketAddress(if (near) "45.${10 + k}.1.2" else "46.${10 + k}.1.2", 4672)
        val before = node.table.getSize().left
        node.table.addNode(NodeEntry(id, Endpoint.fromInet(ep), true, 4662, 8.toByte()))
        assertEquals("nœud $k dans la table", before + 1, node.table.getSize().left)
        return ep
    }

    private fun lookups(): List<Pair<Kad2Req, InetSocketAddress>> =
        sent.mapNotNull { (p, ep) -> (p as? Kad2Req)?.let { it to ep } }

    private fun answer(ep: InetSocketAddress) = node.response(Kad2Res().apply { setTarget(this@KadLookupTuningTest.target) }, ep)

    private fun dead(ep: InetSocketAddress) = rpc.unreachable(Endpoint.fromInet(ep))

    private val sink = object : Listener {
        var got: List<KadSearchEntry>? = null
        override fun process(data: List<KadSearchEntry>?) { got = data }
    }

    /** A storing node's answer to the keyword request, then the end of its answers. */
    private fun answerSearch(ep: InetSocketAddress) {
        node.response(Kad2SearchRes(KadId(), target).apply { results.add(KadSearchEntry(KadId.fromString("abcdef00000000000000000000000000"))) }, ep)
        rpc.unreachable(Endpoint.fromInet(ep))
    }

    /**
     * Answers every request in the order sent, until the search ends: the lookup ones (the
     * [deadOnes] fail), then the keyword ones (the [mute] ones get no answer, left to the test).
     */
    private fun runLookup(deadOnes: Set<InetSocketAddress>, mute: Set<InetSocketAddress> = emptySet()) {
        var i = 0
        while (i < sent.size) {
            val (p, ep) = sent[i++]
            when {
                p is Kad2Req -> if (ep in deadOnes) dead(ep) else answer(ep)

                p is Kad2SearchKeysReq && ep !in mute -> answerSearch(ep)
            }
        }
    }

    /** RS-4: the direct step goes to the nodes within eMule's tolerance only, not to the far ones. */
    @Test fun theDirectStepSkipsNodesOutsideTheTolerance() {
        val near = (1..5).map { add(it, near = true) }
        val far = (1..3).map { add(it, near = false) }
        node.searchKeywords(target, sink)
        runLookup(emptySet())
        val asked = sent.filter { it.first is Kad2SearchKeysReq }.map { it.second }.toSet()
        assertEquals(near.toSet(), asked)
        assertTrue(far.none { it in asked })
    }

    /** RS-4 off (the search of before): the far nodes are asked too. */
    @Test fun withoutToleranceEveryNodeIsAsked() {
        KadTuning.directTolerance = false
        val all = (1..5).map { add(it, near = true) } + (1..3).map { add(it, near = false) }
        node.searchKeywords(target, sink)
        runLookup(emptySet())
        assertEquals(all.toSet(), sent.filter { it.first is Kad2SearchKeysReq }.map { it.second }.toSet())
    }

    /** RS-3: the 2 closest nodes dead after 6 tried: the closest live one is asked once for 11 contacts. */
    @Test fun twoClosestDeadAskTheClosestLiveOneForMoreContacts() {
        val eps = (1..8).map { add(it, near = true) }
        node.searchKeywords(target, sink)
        runLookup(setOf(eps[0], eps[1]))
        val more = lookups().filter { it.first.searchType == org.dkf.jed2k.kad.traversal.algorithm.FindData.KADEMLIA_FIND_VALUE_MORE }
        assertEquals(listOf(eps[2]), more.map { it.second })
    }

    /** RS-3: closest nodes alive (or RS-3 off): never asked for more. */
    @Test fun noMoreContactsWhenTheClosestAnswer() {
        val eps = (1..8).map { add(it, near = true) }
        node.searchKeywords(target, sink)
        runLookup(setOf(eps[5]))
        assertTrue(lookups().none { it.first.searchType == org.dkf.jed2k.kad.traversal.algorithm.FindData.KADEMLIA_FIND_VALUE_MORE })
    }

    /** RS-3 off (the search of before): the 2 closest dead, still no request for more contacts. */
    @Test fun withoutFindValueMoreNothingMoreIsAsked() {
        KadTuning.findValueMore = false
        val eps = (1..8).map { add(it, near = true) }
        node.searchKeywords(target, sink)
        runLookup(setOf(eps[0], eps[1]))
        assertTrue(lookups().none { it.first.searchType == org.dkf.jed2k.kad.traversal.algorithm.FindData.KADEMLIA_FIND_VALUE_MORE })
    }

    /** RS-34: a close storing node mute to the keyword request is asked once more, never a third time. */
    @Test fun aCloseMuteNodeIsAskedOnceMore() {
        val eps = (1..4).map { add(it, near = true) }
        node.searchKeywords(target, sink)
        runLookup(emptySet(), mute = setOf(eps[0]))
        fun asks(ep: InetSocketAddress) = sent.count { it.first is Kad2SearchKeysReq && it.second == ep }
        assertEquals(1, asks(eps[0]))
        dead(eps[0])
        assertEquals(2, asks(eps[0]))
        dead(eps[0])
        assertEquals(2, asks(eps[0]))
    }

    /** RS-34 off (the search of before): a mute node is not asked again. */
    @Test fun withoutRetryAMuteNodeIsLeft() {
        KadTuning.retryMute = false
        val eps = (1..4).map { add(it, near = true) }
        node.searchKeywords(target, sink)
        runLookup(emptySet(), mute = setOf(eps[0]))
        dead(eps[0])
        assertEquals(1, sent.count { it.first is Kad2SearchKeysReq && it.second == eps[0] })
    }
}
