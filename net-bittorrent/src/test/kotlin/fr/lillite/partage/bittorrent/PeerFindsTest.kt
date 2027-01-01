package fr.lillite.partage.bittorrent

import fr.lillite.partage.bittorrent.PeerOrigin.DHT
import fr.lillite.partage.bittorrent.PeerOrigin.INCOMING
import fr.lillite.partage.bittorrent.PeerOrigin.TRACKER
import fr.lillite.partage.bittorrent.PeerOrigin.TRIBLER
import fr.lillite.partage.bittorrent.PeerOrigin.VUZE
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.file.Files

/** BD-13: who found each peer. */
class PeerFindsTest {
    private fun PeerFinds.by(o: PeerOrigin, id: String = "t") = of(id).firstOrNull { it.origin == o }

    @Test fun everyOriginIsKept() {
        val f = PeerFinds()
        f.found("t", "1.2.3.4:1000", VUZE)
        f.found("t", "1.2.3.5:1000", VUZE)
        f.seen("t", "1.2.3.4:1000", PeerOrigin.of(1 or 2, 0), open = false)
        f.seen("t", "1.2.3.4:1000", emptySet(), open = true)
        assertEquals(OriginCount(VUZE, 2, 1, 1, 0), f.by(VUZE))
        assertEquals(OriginCount(TRACKER, 1, 1, 0, 0), f.by(TRACKER))
        assertEquals(OriginCount(DHT, 1, 1, 0, 0), f.by(DHT))
        assertEquals("un pair compte une fois", 2 to 1, f.peers("t"))
        f.forget("t")
        assertEquals(emptyList<OriginCount>(), f.of("t"))
    }

    @Test fun incomingPeerIsTheOneAlreadyKnown() {
        val f = PeerFinds()
        f.found("t", "1.2.3.4:1000", TRACKER)
        f.seen("t", "1.2.3.4:51234", setOf(INCOMING), open = true, calling = true)
        f.seen("t", "9.9.9.9:51234", setOf(INCOMING), open = true, calling = true)
        assertEquals(2 to 2, f.peers("t"))
        assertEquals(OriginCount(INCOMING, 2, 2, 1, 1), f.by(INCOMING))
    }

    @Test fun theOneThatCalledIsRecognisedAfterwards() {
        val f = PeerFinds()
        f.seen("t", "1.2.3.4:51234", setOf(INCOMING), open = true, calling = true)
        f.found("t", "1.2.3.4:6881", VUZE)
        f.seen("t", "1.2.3.4:51234", setOf(INCOMING), open = true, calling = true)
        assertEquals(1 to 1, f.peers("t"))
        assertEquals(OriginCount(VUZE, 1, 1, 0, 0), f.by(VUZE))
        // two known peers behind one address stay two
        f.found("t", "1.2.3.4:7000", VUZE)
        f.seen("t", "1.2.3.4:51234", setOf(INCOMING), open = true, calling = true)
        assertEquals("une seule connexion, un seul joint", 2 to 1, f.peers("t"))
    }

    @Test fun findsFollowTheTorrentToItsNewId() {
        val f = PeerFinds()
        f.seen("v1", "1.1.1.1:1", setOf(DHT), open = true)
        f.found("v1", "2.2.2.2:2", DHT)
        f.found("v2", "1.1.1.1:1", TRACKER)
        f.rename("v1", "v2")
        assertEquals(0 to 0, f.peers("v1"))
        assertEquals(2 to 1, f.peers("v2"))
        assertEquals(OriginCount(DHT, 2, 1, 1, 0), f.by(DHT, "v2"))
    }

    /** libtorrent leaves « tracker » on a peer it knew that calls us, from a new port each time. */
    @Test fun aKnownPeerCallingAgainAndAgainIsOnePeer() {
        val f = PeerFinds()
        f.seen("t", "1.2.3.4:6881", setOf(TRACKER), open = false)
        listOf(51_234, 51_235, 51_236).forEach { f.seen("t", "1.2.3.4:$it", setOf(TRACKER), open = true, calling = true) }
        assertEquals(1 to 1, f.peers("t"))
        assertEquals(OriginCount(TRACKER, 1, 1, 0, 0), f.by(TRACKER))
        // first seen when it called, found afterwards by another network
        f.seen("t", "5.5.5.5:40000", setOf(TRACKER), open = true, calling = true)
        f.found("t", "5.5.5.5:6881", VUZE)
        assertEquals(2 to 2, f.peers("t"))
        assertEquals(OriginCount(VUZE, 1, 1, 0, 0), f.by(VUZE))
    }

    /** Over uTP a peer calls from the very port it listens on. */
    @Test fun aCallerKnownByItsRealPortKeepsIt() {
        val f = PeerFinds()
        f.seen("t", "1.2.3.4:6881", setOf(INCOMING), open = true, calling = true)
        f.found("t", "1.2.3.4:6881", VUZE)
        f.found("t", "1.2.3.4:7000", TRIBLER)
        assertEquals(2 to 1, f.peers("t"))
        assertEquals(OriginCount(TRIBLER, 1, 0, 1, 0), f.by(TRIBLER))
    }

    @Test fun whatIsForgottenStaysInTheSums() {
        val f = PeerFinds(maxPerTorrent = 10, maxInAll = 15)
        f.seen("t", "1.1.1.1:1", setOf(DHT), open = true)
        repeat(50) { f.found("t", "2.2.2.$it:1", DHT) }
        assertEquals("la part de ceux qui répondent reste juste", OriginCount(DHT, 51, 1, 51, 1), f.by(DHT))
        repeat(50) { f.found("u", "3.3.3.$it:1", VUZE) }
        assertEquals(50 to 0, f.peers("u"))
        assertEquals(51 to 1, f.peers("t"))
        f.rename("u", "v")
        assertEquals(50 to 0, f.peers("v"))
        f.forget("t")
        assertEquals(listOf(OriginCount(VUZE, 50, 0, 50, 0)), f.total())
    }

    @Test fun removedTorrentsLeaveTheTotals() {
        val f = PeerFinds()
        f.found("t", "1.1.1.1:1", DHT)
        f.keepOnly(emptySet())
        assertEquals("peut-être tout juste ajouté", 1 to 0, f.peers("t"))
        f.keepOnly(setOf("t"))
        f.keepOnly(emptySet())
        assertEquals(1 to 0, f.peers("t"))
        f.keepOnly(emptySet())
        assertEquals(emptyList<OriginCount>(), f.total())
    }

    @Test fun webTorrentIsItsOwnNetwork() {
        assertEquals(setOf(PeerOrigin.WEBTORRENT), PeerOrigin.of(1, PeerFlags.RTC))
        assertEquals(setOf(PeerOrigin.PEX, PeerOrigin.LSD), PeerOrigin.of(4 or 8, 0))
    }

    @Test fun oneAddressIsWrittenOneWay() {
        assertEquals(PeerFinds.address("[2001:DB8::1]", 5), PeerFinds.address("2001:db8:0:0:0:0:0:1", 5))
        assertEquals("1.2.3.4:5", PeerFinds.address("1.2.3.4", 5))
    }

    /** Two real engines: one gives the origins itself, the other has libtorrent's, and both count the same connection. */
    @Test fun realEngineAgrees() {
        val root = Files.createTempDirectory("origines").toFile()
        fun engine(name: String) = TorrentEngine(root.resolve("$name/data"), root.resolve("$name/dl"), BtSettings(listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false))
        val a = engine("a")
        val b = engine("b")
        try {
            a.start()
            b.start()
            val id = "0123456789abcdef0123456789abcdef01234567"
            runBlocking { listOf(a, b).forEach { it.add(checkNotNull(Links.parse("magnet:?xt=urn:btih:$id"))) } }
            a.connectPeer(id, "127.0.0.1", TestPorts.listening(b), VUZE)
            a.connectPeer(id, "127.0.0.1", TestPorts.listening(b), TRIBLER)
            a.connectPeer(id, "127.0.0.2", TestPorts.free(), VUZE)
            val end = System.currentTimeMillis() + 30_000
            while (a.peerFinds.peers(id).second < 1 && System.currentTimeMillis() < end) {
                a.lookAtPeers(id)
                Thread.sleep(100)
            }
            assertEquals(2 to 1, a.peerFinds.peers(id))
            assertEquals("pairs réels, vus par l'autre moteur", 1, b.peerOrigins().total)
            assertEquals(OriginCount(VUZE, 2, 1, 1, 0), a.peerFinds.by(VUZE, id))
            assertEquals(OriginCount(TRIBLER, 1, 1, 0, 0), a.peerFinds.by(TRIBLER, id))
            b.lookAtPeers(id)
            assertEquals(OriginCount(INCOMING, 1, 1, 1, 1), b.peerFinds.by(INCOMING, id))
        } finally {
            a.close()
            b.close()
            root.deleteTree()
        }
    }
}
