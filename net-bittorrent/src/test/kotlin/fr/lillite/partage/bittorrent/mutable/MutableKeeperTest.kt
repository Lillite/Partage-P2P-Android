package fr.lillite.partage.bittorrent.mutable

import fr.lillite.partage.bittorrent.DhtNode
import fr.lillite.partage.bittorrent.ScrapeLookup
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** LF-27: a followed link put again as its publisher signed it, to the closest nodes, only when it is needed. */
class MutableKeeperTest {
    private val link = MutableLink(ByteArray(32) { 7 }, "fr".toByteArray(), "Flux")
    private val target = Bep44.target(link.publicKey, link.salt)
    private val item = SignedItem(MutableValue.encode(ByteArray(20) { 1 }), 5, ByteArray(64) { 9 })

    /** A DHT of [count] nodes that all know each other; [kept] is what each one holds. */
    private inner class Net(count: Int) {
        val nodes = (0 until count).map { i -> DhtNode(ByteArray(20) { k -> if (k == 0) (i * 5).toByte() else i.toByte() }, "10.0.0.${i + 1}", 6881) }
        val kept = HashMap<String, Long>()
        val writes = ArrayList<DhtNode>()
        val silent = HashSet<String>()
        var refuses = false
        val closest = nodes.sortedBy { ScrapeLookup.distanceKey(it, target) }
        lateinit var keeper: MutableKeeper

        fun start(): MutableKeeper {
            keeper = MutableKeeper(
                get = { n, t, s ->
                    assertTrue(t.contentEquals(target))
                    if (n.key !in silent) keeper.onAnswer(s, KeepAnswer(nodes, "jeton${n.key}".toByteArray(), kept[n.key]))
                    true
                },
                put = { n, token, l, i, s ->
                    assertEquals("jeton${n.key}", String(token))
                    assertEquals(link, l)
                    writes += n
                    if (!refuses) kept[n.key] = i.seq
                    keeper.onAnswer(s, KeepAnswer(refused = refuses))
                    true
                },
                startNodes = { nodes.take(2) },
                questionTimeoutMs = 100,
            )
            return keeper
        }
    }

    @Test fun aLostItemIsPutToTheEightClosestNodes() = runBlocking {
        val net = Net(20)
        assertEquals(KeepResult(holders = 8, written = 8), net.start().keep(link, item))
        assertEquals(net.closest.take(8).map { it.key }.toSet(), net.writes.map { it.key }.toSet())
    }

    @Test fun nothingIsWrittenWhileEnoughNodesHoldIt() = runBlocking {
        val net = Net(20)
        net.closest.take(9).forEach { net.kept[it.key] = 5 }
        val r = net.start().keep(link, item)!!
        assertEquals(0, r.written)
        assertTrue(r.holders >= 9)
        // one of the eight closest lost it: written again
        net.kept.remove(net.closest[3].key)
        net.kept[net.closest[10].key] = 5
        assertEquals(8, net.keeper.keep(link, item)!!.written)
    }

    @Test fun anOlderVersionNeverGoesOverANewerOne() = runBlocking {
        val net = Net(12)
        net.kept[net.closest[0].key] = 6
        assertEquals(KeepResult(holders = 1, written = 0), net.start().keep(link, item))
        assertTrue(net.writes.isEmpty())
    }

    @Test fun silentAndRefusingNodesAreNotCounted() = runBlocking {
        val net = Net(12)
        net.silent += net.closest[0].key
        assertEquals(8, net.start().keep(link, item)!!.written)
        assertFalse(net.closest[0] in net.writes)
        net.kept.clear()
        net.refuses = true
        assertEquals(KeepResult(0, 0), net.keeper.keep(link, item))
        // nobody there: nothing is known, so nothing is claimed
        net.silent += net.nodes.map { it.key }
        assertNull(net.keeper.keep(link, item))
        assertFalse(net.keeper.owns(MutableKeeper.SEQ_BASE))
    }
}
