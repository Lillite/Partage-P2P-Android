package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.swig.settings_pack
import java.io.File
import java.net.InetAddress
import java.nio.file.Files

/** Lot 1 of the RS specification (DHT index and DHT pace), one test per line. */
class DhtHarvestTest {
    private fun engine(s: BtSettings): Pair<TorrentEngine, File> {
        val root = Files.createTempDirectory("rs").toFile()
        return TorrentEngine(File(root, "data"), File(root, "dl"), s.copy(listenPort = TestPorts.free(), upnp = false, natpmp = false, lsd = false)) to root
    }

    private fun h(i: Int) = "%040x".format(i)

    /** RS-8: a hash heard from another node is queued once, never twice, never when the index or the option is off. */
    @Test fun rs8PassiveHashesFeedTheIndexQueueOnce() {
        val (on, r1) = engine(BtSettings(dhtIndexer = true, dhtPassiveHarvest = true))
        try {
            assertTrue(on.onPassiveHash(h(1).uppercase()))
            assertFalse("le même torrent n'est pas demandé deux fois", on.onPassiveHash(h(1)))
            assertFalse("empreinte invalide refusée", on.onPassiveHash("abc"))
            on.dhtIndex.add(DhtEntry(h(2), "Debian 12", 1, 1))
            assertFalse("déjà dans l'index", on.onPassiveHash(h(2)))
        } finally { on.close()
            r1.deleteTree() }

        val (noHarvest, r2) = engine(BtSettings(dhtIndexer = true, dhtPassiveHarvest = false))
        try { assertFalse(noHarvest.onPassiveHash(h(3))) } finally { noHarvest.close()
            r2.deleteTree() }
        val (noIndex, r3) = engine(BtSettings(dhtIndexer = false, dhtPassiveHarvest = true))
        try { assertFalse("index coupé (données mobiles, réglage) : rien", noIndex.onPassiveHash(h(4))) } finally { noIndex.close()
            r3.deleteTree() }
    }

    /** RS-8: the engine listens to the two DHT alerts that carry other nodes' hashes. */
    @Test fun rs8PassiveAlertsAreListened() {
        val src = File("src/main/kotlin/fr/lillite/partage/bittorrent/TorrentEngine.kt").readText()
        assertTrue(src.contains("AlertType.DHT_GET_PEERS.swig()"))
        assertTrue(src.contains("AlertType.DHT_ANNOUNCE.swig()"))
        // the crawler starts from our routing table (bench: 0 samples from the routers alone)
        assertTrue(src.contains("AlertType.DHT_STATS.swig()") && src.contains("AlertType.DHT_LIVE_NODES.swig()"))
    }

    /** RS-9 and RS-13: the faster pace needs both the option and the charger (on Wi-Fi, decided by the app). */
    @Test fun rs9rs13BoostOnlyWithOptionAndCharger() {
        val (e, root) = engine(BtSettings(dhtIndexer = true, dhtCrawlBoost = true))
        try {
            assertFalse(e.crawlBoosted())
            e.onCharger = { true }
            assertTrue(e.crawlBoosted())
            e.onCharger = { error("capteur indisponible") }
            assertFalse("une erreur du capteur garde le rythme normal", e.crawlBoosted())
        } finally { e.close()
            root.deleteTree() }
        val (off, r2) = engine(BtSettings(dhtIndexer = true, dhtCrawlBoost = false))
        try { off.onCharger = { true }
            assertFalse(off.crawlBoosted()) } finally { off.close()
            r2.deleteTree() }
        assertTrue(CRAWL_RATE_BOOSTED > CRAWL_RATE && META_WORKERS_BOOSTED > META_WORKERS)
        assertEquals(4, CRAWL_RATE); assertEquals(2, META_WORKERS) // the normal pace is unchanged
    }

    /** RS-12: the DHT ceiling reaches libtorrent; mobile data keeps 8 Kio/s. */
    @Test fun rs12DhtCeilingAndMobileCap() {
        fun applied(s: BtSettings) = s.toSettingsPack().getInteger(settings_pack.int_types.dht_upload_rate_limit.swigValue())
        assertEquals(64 * 1024, applied(BtSettings()))
        assertEquals(8 * 1024, applied(BtSettings().withMobileDhtCap()))
        assertEquals(4 * 1024, applied(BtSettings(dhtUploadRateLimitKiB = 4).withMobileDhtCap()))
        assertEquals(1024 * 1024, applied(BtSettings(dhtUploadRateLimitKiB = 99_999)))
    }

    /** RS-14: IPv6 addresses of the bootstrap hosts are kept only when the phone has IPv6. */
    @Test fun rs14BootstrapTargetsByFamily() {
        val v4 = InetAddress.getByName("192.0.2.1"); val v6 = InetAddress.getByName("2001:db8::1")
        val resolve = { _: String -> listOf(v4, v6) }
        val hosts = listOf("router.example:6881", "[2001:db8::1]:6881", "sans-port", "mauvais:99999")
        assertEquals(listOf("192.0.2.1" to 6881), bootstrapTargets(hosts, v6 = false, resolve))
        assertEquals(listOf("192.0.2.1" to 6881, "2001:db8:0:0:0:0:0:1" to 6881), bootstrapTargets(hosts, v6 = true, resolve))
    }

    /** Found by the RS bench: a timed-out DHT ping (empty answer) no longer crashes the process. */
    @Test fun timedOutDhtAnswerIsNotRead() {
        assertFalse(isAnswer(org.libtorrent4j.swig.bdecode_node()))
        val ok = org.libtorrent4j.BDecodeNode.bdecode("d1:rd2:id20:aaaaaaaaaaaaaaaaaaaaee1:t2:aa1:y1:re".toByteArray())
        assertTrue(isAnswer(ok.swig()))
    }
}
