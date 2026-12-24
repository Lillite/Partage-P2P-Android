package fr.lillite.partage.bittorrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RS-38: mute bootstrap nodes are skipped at start but stay in the list, and the catalogue's live
 * nodes are added beside a list of public nodes.
 */
class DhtBootstrapTest {
    private val mute = setOf("mute.example:6881")
    private val alive = listOf("alive.example:6881", "other.example:25401")

    @Test fun muteNodesOfTheCatalogueAreSkippedButStayInTheList() {
        val list = listOf("alive.example:6881", "MUTE.example:6881", "fine.example:6881")
        val p = DhtBootstrap.plan(list, emptySet(), mute, alive)
        assertEquals(listOf("MUTE.example:6881"), p.skipped)
        assertTrue(p.start.none { it.equals("mute.example:6881", ignoreCase = true) })
        assertTrue(p.start.containsAll(listOf("alive.example:6881", "fine.example:6881")))
        // the plan never touches the list it was given
        assertEquals(3, list.size)
    }

    @Test fun hostsThatDidNotResolveAtThePreviousStartAreSkipped() {
        val list = listOf("alive.example:6881", "gone.example:6881", "gone.example:42069", "192.0.2.7:6881")
        val p = DhtBootstrap.plan(list, setOf("gone.example"), mute, alive)
        assertEquals(listOf("gone.example:6881", "gone.example:42069"), p.skipped)
        // a bare address has no name to resolve: never skipped by the record
        assertTrue("192.0.2.7:6881" in p.start)
    }

    @Test fun liveCatalogueNodesAreAddedToAListOfPublicNodes() {
        val p = DhtBootstrap.plan(listOf("alive.example:6881", "mine.example:6881"), emptySet(), mute, alive)
        assertEquals(listOf("other.example:25401"), p.added)
        assertEquals(listOf("alive.example:6881", "mine.example:6881", "other.example:25401"), p.start)
        // a catalogue node already in the list is not added twice, whatever its case
        assertEquals(emptyList<String>(), DhtBootstrap.plan(listOf("ALIVE.example:6881", "other.example:25401"), emptySet(), mute, alive).added)
        // a live node that did not resolve here last time is not added either
        assertEquals(emptyList<String>(), DhtBootstrap.plan(listOf("alive.example:6881"), setOf("other.example"), mute, alive).added)
    }

    @Test fun aPrivateListIsLeftAsItIs() {
        val list = listOf("127.0.0.1:40001", "node.lan:6881")
        val p = DhtBootstrap.plan(list, emptySet(), mute, alive)
        assertEquals(list, p.start)
        assertTrue(p.skipped.isEmpty() && p.added.isEmpty())
    }

    @Test fun everyNodeMuteFallsBackToTheWholeList() {
        val list = listOf("mute.example:6881", "gone.example:6881")
        val p = DhtBootstrap.plan(list, setOf("gone.example"), mute, emptyList())
        assertEquals(list, p.start)
        assertTrue(p.skipped.isEmpty())
        assertEquals(emptyList<String>(), DhtBootstrap.plan(emptyList(), emptySet(), mute, alive).start)
    }

    @Test fun theRecordKeepsDeadHostsAndNothingWhenNothingResolved() {
        val text = DhtBootstrap.recordOf(DhtRoutersCheck.Result(alive = listOf("a.example"), dead = listOf("b.example", "c.example")))
        assertEquals(setOf("b.example", "c.example"), DhtBootstrap.parseRecord(text!!))
        assertEquals(emptySet<String>(), DhtBootstrap.parseRecord(DhtBootstrap.recordOf(DhtRoutersCheck.Result(listOf("a.example"), emptyList()))!!))
        // no network or DNS down: the phone learnt nothing, the previous record stays
        assertNull(DhtBootstrap.recordOf(DhtRoutersCheck.Result(emptyList(), listOf("a.example", "b.example"))))
    }

    @Test fun theShippedCatalogueSkipsNothingOutsideTheShippedList() {
        // nothing is removed: every known mute node is still in the shipped list
        assertTrue(BtSettings.DHT_ROUTERS.containsAll(DhtBootstrap.CATALOGUE_MUTE.keys))
        assertTrue(DhtBootstrap.CATALOGUE_ALIVE.none { it in DhtBootstrap.CATALOGUE_MUTE })
        val p = DhtBootstrap.plan(BtSettings.DHT_ROUTERS, emptySet())
        assertEquals(DhtBootstrap.CATALOGUE_MUTE.keys.toList(), p.skipped)
        assertTrue(p.start.containsAll(DhtBootstrap.CATALOGUE_ALIVE))
        assertEquals(BtSettings.DHT_ROUTERS.size, p.start.size + p.skipped.size)
    }

    @Test fun theRecordIsIgnoredWhereTheCheckAtStartCannotRefreshIt() {
        val list = listOf("dht.libtorrent.org:25401", "gone.example:6881")
        val record = setOf("gone.example")
        val open = BtSettings(dhtBootstrapNodes = list)
        assertTrue(DhtRoutersCheck.allowed(open))
        assertEquals(listOf("gone.example:6881"), DhtBootstrap.planFor(open, record).skipped)
        // proxy, built-in I2P, anonymous mode: the record is left aside, only the catalogue counts
        for (s in listOf(open.copy(proxyType = ProxyType.SOCKS5), open.copy(i2pBuiltIn = true), open.copy(anonymousMode = true))) {
            assertFalse(DhtRoutersCheck.allowed(s))
            val p = DhtBootstrap.planFor(s, record)
            assertTrue(p.skipped.isEmpty())
            assertTrue("gone.example:6881" in p.start)
        }
    }
}
