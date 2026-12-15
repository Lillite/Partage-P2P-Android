package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.TransferState
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure parts of the BitTorrent tab, lot 1a (no native library needed). */
class BtOverviewTest {
    private fun peer(addr: String, torrent: String = "t1", up: Int = 0, down: Int = 0, client: String = "qBittorrent", flags: String = "", conn: String = "TCP", progress: Float = 0.5f) =
        GlobalPeer(torrent, "Torrent $torrent", false, addr, client, flags, "DHT", conn, "RC4", progress, down, up, down * 10L, up * 10L)

    @Test
    fun la5PeersFilteredSortedAndCounted() {
        val list = listOf(
            peer("1.1.1.1", up = 100), peer("2.2.2.2", down = 500, client = "Transmission"),
            peer("abc.b32.i2p", conn = "I2P"), peer("3.3.3.3", conn = "WebTorrent", torrent = "t2", flags = "U"),
        )
        assertEquals(listOf("1.1.1.1", "3.3.3.3"), PeerView.apply(list, PeerView.Filter.UPLOADS, PeerView.Sort.UP).map { it.address })
        assertEquals(listOf("2.2.2.2"), PeerView.apply(list, PeerView.Filter.DOWNLOADS, PeerView.Sort.DOWN).map { it.address })
        assertEquals(listOf("abc.b32.i2p"), PeerView.apply(list, PeerView.Filter.I2P, PeerView.Sort.UP).map { it.address })
        assertEquals(listOf("3.3.3.3"), PeerView.apply(list, PeerView.Filter.WEBTORRENT, PeerView.Sort.UP).map { it.address })
        assertEquals(listOf("2.2.2.2"), PeerView.apply(list, PeerView.Filter.ALL, PeerView.Sort.UP, query = "transm").map { it.address })
        assertEquals("1.1.1.1", PeerView.apply(list, PeerView.Filter.ALL, PeerView.Sort.UP).first().address)
        val tot = PeerView.totals(list)
        assertEquals(4, tot.peers); assertEquals(2, tot.torrents); assertEquals(2, tot.uploading); assertEquals(1, tot.downloading)
        assertEquals(100L, tot.upRate); assertEquals(500L, tot.downRate)
        // sorted by country with the country function given by the app
        val byCountry = PeerView.apply(list.take(2), PeerView.Filter.ALL, PeerView.Sort.COUNTRY, country = { if (it == "2.2.2.2") "AA" else "ZZ" })
        assertEquals("2.2.2.2", byCountry.first().address)
    }

    private fun torrent(id: String, category: String = "", trackers: List<String> = emptyList(), size: Long = 100, up: Long = 0, down: Long = 0, private: Boolean = false) = BtTorrent(
        id, "n$id", TransferState.DOWNLOADING, 0.5f, size, size / 2, size, 0, 0, 1, 1, 10, 5, up, down, 10, 0, "/x",
        false, true, private, trackers, category, emptySet(), 0, 0, 0, 0, null,
    )

    @Test
    fun la9ByCategoryAndByTracker() {
        val list = listOf(
            torrent("a", "Films", listOf("t.example"), size = 300, up = 30, down = 10),
            torrent("b", "", listOf("t.example", "u.example"), size = 100),
            torrent("c", "Films", size = 50),
        )
        val cats = BtBreakdown.byCategory(list)
        assertEquals(listOf("Films", BtBreakdown.NO_CATEGORY), cats.map { it.name })
        assertEquals(2, cats[0].torrents); assertEquals(350L, cats[0].size); assertEquals(3f, cats[0].ratio)
        val tr = BtBreakdown.byTracker(list, mapOf("t.example" to TrackerTally("t.example", 2, 1, 1), "old.example" to TrackerTally("old.example")))
        assertEquals(listOf("t.example", "old.example", "u.example").sorted(), tr.map { it.first.name }.sorted())
        assertEquals("t.example", tr.first().first.name)
        assertEquals(1, tr.first().second.failing)
    }

    @Test
    fun la15PiecesSqueezedIntoCells() {
        assertArrayEquals(floatArrayOf(1f, 0f), PieceStrip.squeeze(4, 2) { it < 2 }, 0f)
        assertArrayEquals(floatArrayOf(0.5f), PieceStrip.squeeze(2, 1) { it == 0 }, 0f)
        assertEquals(3, PieceStrip.squeeze(3, 64) { true }.size) // never more cells than pieces
        assertEquals(0, PieceStrip.squeeze(0, 64) { true }.size)
    }

    @Test
    fun la17NetworkBadge() {
        assertEquals(NetBadge.PUBLIC, NetBadge.of(listOf("udp://t.example:80/announce"), i2pOn = false))
        assertEquals(NetBadge.PUBLIC, NetBadge.of(listOf("http://abc.i2p/a"), i2pOn = false)) // I2P off: nothing on I2P
        assertEquals(NetBadge.I2P, NetBadge.of(listOf("http://abc.i2p/a"), i2pOn = true, dhtOrPublicSources = false))
        assertEquals(NetBadge.MIXED, NetBadge.of(listOf("http://abc.i2p/a", "udp://t.example:80"), i2pOn = true, dhtOrPublicSources = false))
        assertEquals(NetBadge.MIXED, NetBadge.of(listOf("http://abc.i2p/a"), i2pOn = true, dhtOrPublicSources = true))
        assertEquals(NetBadge.MIXED, NetBadge.of(emptyList(), listOf("xyz.b32.i2p", "1.2.3.4"), i2pOn = true, dhtOrPublicSources = false))
        assertEquals("t.example", NetBadge.host("udp://T.example:1337/announce"))
        assertEquals(NetBadge.I2P, NetBadge.ofMagnet("magnet:?xt=urn:btih:aa&tr=http%3A%2F%2Fabc.i2p%2Fa", i2pOn = true))
        assertEquals(NetBadge.MIXED, NetBadge.ofMagnet("magnet:?xt=urn:btih:aa&tr=http%3A%2F%2Fabc.i2p%2Fa&tr=udp%3A%2F%2Ft.example%3A80", i2pOn = true))
        assertEquals(NetBadge.PUBLIC, NetBadge.ofMagnet("magnet:?xt=urn:btih:aa&tr=udp%3A%2F%2Ft.example%3A80", i2pOn = true))
    }

    @Test
    fun la7CountersGroupedAndUnknownLeftOut() {
        val r = BtCounters.read(mapOf("peer.num_peers_connected" to 12L, "dht.dht_nodes" to 300L, "pas.un.compteur" to 1L))
        assertEquals(listOf("Pairs", "DHT"), r.map { it.first.title })
        assertEquals(12L, r[0].second.single().second)
        assertEquals(BtCounters.names.size, BtCounters.names.distinct().size) // no counter listed twice
        assertTrue(BtCounters.groups.all { g -> g.counters.all { it.label.isNotBlank() } })
    }

    private fun ev(tag: String, level: Journal.Level = Journal.Level.INFO, msg: String = "m", seq: Long = 1) =
        Journal.Event("s", seq, 0, 0, 0, level, tag, "main", msg, emptyMap(), null)

    @Test
    fun la11BitTorrentLogFiltered() {
        val events = listOf(
            ev("BitTorrent", seq = 1), ev("Trackers", Journal.Level.WARN, "refus", seq = 2), ev("DHT", seq = 3),
            ev("eMule", seq = 4), ev("BitTorrent pairs", seq = 5), ev("I2P", seq = 6),
        )
        assertEquals(listOf(6L, 5L, 3L, 2L, 1L), BtLog.filter(events, BtLog.Part.ALL, false, "").map { it.seq }) // newest first, no eMule
        assertEquals(listOf(2L), BtLog.filter(events, BtLog.Part.TRACKERS, false, "").map { it.seq })
        assertEquals(listOf(2L), BtLog.filter(events, BtLog.Part.ALL, errorsOnly = true, query = "").map { it.seq })
        assertEquals(listOf(5L), BtLog.filter(events, BtLog.Part.PEERS, false, "").map { it.seq })
        assertEquals(listOf(1L), BtLog.filter(events, BtLog.Part.GENERAL, false, "").map { it.seq })
        assertEquals(listOf(2L), BtLog.filter(events, BtLog.Part.ALL, false, "REFUS").map { it.seq })
        assertEquals(2, BtLog.filter(events, BtLog.Part.ALL, false, "", max = 2).size)
    }

    private fun input(running: Boolean = true, port: Int = 6881, incoming: Boolean = false, test: Boolean? = null, mappings: List<BtInsights.Mapping> = emptyList(), minutes: Long = 0, vpn: Boolean = false, cgnat: Boolean = false, dht: Long = 100) =
        BtReach.Input(running, false, port, incoming, mappings, emptyList(), dht, test, vpn, cgnat, runningMinutes = minutes)

    @Test
    fun la2la3ReachabilityAndAdvice() {
        assertEquals(BtReach.Level.STOPPED, BtReach.level(input(running = false)))
        assertEquals(BtReach.Level.STARTING, BtReach.level(input(port = 0)))
        assertEquals(BtReach.Level.OPEN, BtReach.level(input(incoming = true)))
        assertEquals(BtReach.Level.OPEN, BtReach.level(input(test = true)))
        assertEquals(BtReach.Level.CLOSED, BtReach.level(input(test = false)))
        val refused = listOf(BtInsights.Mapping("UPnP", "TCP", 0, "refus"))
        assertEquals(BtReach.Level.UNKNOWN, BtReach.level(input(mappings = refused, minutes = 2))) // too early to say
        assertEquals(BtReach.Level.CLOSED, BtReach.level(input(mappings = refused, minutes = 15)))
        assertTrue(BtReach.advice(input(test = false, vpn = true)).first().contains("VPN"))
        assertTrue(BtReach.advice(input(test = false, cgnat = true)).first().contains("CGNAT"))
        assertTrue(BtReach.advice(input(test = false, mappings = refused)).any { it.contains("box a refusé") })
        assertTrue(BtReach.advice(input(incoming = true, dht = 0)).any { it.contains("DHT") })
        assertFalse(BtReach.advice(input(incoming = true)).any { it.contains("DHT") })
        assertEquals("UPnP TCP : port 6881 ouvert sur la box", BtReach.mappingLine(BtInsights.Mapping("UPnP", "TCP", 6881)))
    }

    @Test
    fun la4OnlyTorrentsFinishingDuringTheRunAreAnnounced() {
        fun t(id: String, completedAt: Long, progress: Float = 1f) = torrent(id).copy(completedAt = completedAt, progress = progress)
        val w = FinishWatch()
        // first sight: already complete (restart) or still downloading, nothing announced
        assertEquals(emptyList<String>(), w.newlyFinished(listOf(t("old", 5), t("new", 0, 0.4f))).map { it.id })
        // a recheck of the old one (progress drops then comes back) is not a new completion
        assertEquals(emptyList<String>(), w.newlyFinished(listOf(t("old", 5, 0.2f), t("new", 0, 0.9f))).map { it.id })
        assertEquals(listOf("new"), w.newlyFinished(listOf(t("old", 5), t("new", 99))).map { it.id })
        // announced once only
        assertEquals(emptyList<String>(), w.newlyFinished(listOf(t("old", 5), t("new", 99))).map { it.id })
        // a torrent added complete is never announced
        assertEquals(emptyList<String>(), w.newlyFinished(listOf(t("added", 7))).map { it.id })
    }
}
