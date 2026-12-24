package fr.lillite.partage.bittorrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.swig.settings_pack.int_types

/**
 * RS-22: the DHT keeps more announces on Wi-Fi, libtorrent's values on mobile data, and a bounded
 * store always. The settings-pack tests need the native libtorrent (CI); the others are plain Kotlin.
 */
class DhtStorageTest {
    private fun int(s: BtSettings, k: int_types) = s.toSettingsPack().getInteger(k.swigValue())

    @Test fun defaultsAndRangesStayWithinTheMemoryFigures() {
        val d = BtSettings()
        assertEquals(Triple(10_000, 200, 2_000), Triple(d.dhtMaxTorrents, d.dhtMaxPeers, d.dhtMaxDhtItems))
        assertEquals(100..20_000, BtSettings.DHT_MAX_TORRENTS_RANGE)
        assertEquals(50..500, BtSettings.DHT_MAX_PEERS_RANGE)
        assertEquals(100..10_000, BtSettings.DHT_MAX_ITEMS_RANGE)
        assertTrue(d.dhtMaxTorrents in BtSettings.DHT_MAX_TORRENTS_RANGE && d.dhtMaxPeers in BtSettings.DHT_MAX_PEERS_RANGE && d.dhtMaxDhtItems in BtSettings.DHT_MAX_ITEMS_RANGE)
        // the screen offers the same ranges as the pack enforces
        val cat = BtSettingsCatalog.items.associateBy { it.key }
        for ((k, r) in listOf("dhtMaxTorrents" to BtSettings.DHT_MAX_TORRENTS_RANGE, "dhtMaxPeers" to BtSettings.DHT_MAX_PEERS_RANGE, "dhtMaxDhtItems" to BtSettings.DHT_MAX_ITEMS_RANGE)) {
            val e = cat.getValue(k) as SettingItem.Number
            assertEquals(k, r, e.min..e.max)
        }
        // two full BEP 44 tables at the default: about 5 MB (1.2 to 1.3 kB an item)
        assertTrue(2L * d.dhtMaxDhtItems * 1_300 in 4_000_000L..6_000_000L)
    }

    @Test fun theLargerStoreReachesTheSettingsPack() {
        val d = BtSettings()
        assertEquals(10_000, int(d, int_types.dht_max_torrents))
        assertEquals(200, int(d, int_types.dht_max_peers))
        assertEquals(2_000, int(d, int_types.dht_max_dht_items))
        val c = d.copy(dhtMaxTorrents = 15_000, dhtMaxPeers = 400, dhtMaxDhtItems = 800)
        assertEquals(15_000, int(c, int_types.dht_max_torrents))
        assertEquals(400, int(c, int_types.dht_max_peers))
        assertEquals(800, int(c, int_types.dht_max_dht_items))
    }

    @Test fun mobileDataKeepsLibtorrentsDefaults() {
        val m = BtSettings(dhtMaxPeers = 500).withMobileDhtStorage()
        assertEquals(2_000, m.dhtMaxTorrents)
        assertEquals(500, m.dhtMaxPeers)
        assertEquals(700, m.dhtMaxDhtItems)
        // the default 200 peers is already under libtorrent's 500
        assertEquals(200, BtSettings().withMobileDhtStorage().dhtMaxPeers)
        // a lower value chosen by the user stays
        val low = BtSettings(dhtMaxTorrents = 300, dhtMaxPeers = 100, dhtMaxDhtItems = 200).withMobileDhtStorage()
        assertEquals(Triple(300, 100, 200), Triple(low.dhtMaxTorrents, low.dhtMaxPeers, low.dhtMaxDhtItems))
        // the mobile-data profile keeps the Wi-Fi values in the saved settings: only the cap lowers them
        assertEquals(10_000, BtSettings().withProfile(BtProfile.MOBILE_DATA).dhtMaxTorrents)
        assertEquals(2_000, BtSettings().withProfile(BtProfile.MOBILE_DATA).withMobileDhtStorage().dhtMaxTorrents)
    }

    @Test fun theStoreStaysBoundedWhateverTheSavedValue() {
        val huge = BtSettings(dhtMaxTorrents = Int.MAX_VALUE, dhtMaxPeers = Int.MAX_VALUE, dhtMaxDhtItems = Int.MAX_VALUE)
        assertEquals(BtSettings.DHT_MAX_TORRENTS_RANGE.last, int(huge, int_types.dht_max_torrents))
        assertEquals(BtSettings.DHT_MAX_PEERS_RANGE.last, int(huge, int_types.dht_max_peers))
        assertEquals(BtSettings.DHT_MAX_ITEMS_RANGE.last, int(huge, int_types.dht_max_dht_items))
        val zero = BtSettings(dhtMaxTorrents = 0, dhtMaxPeers = -1, dhtMaxDhtItems = 0)
        assertEquals(BtSettings.DHT_MAX_TORRENTS_RANGE.first, int(zero, int_types.dht_max_torrents))
        assertEquals(BtSettings.DHT_MAX_PEERS_RANGE.first, int(zero, int_types.dht_max_peers))
        assertEquals(BtSettings.DHT_MAX_ITEMS_RANGE.first, int(zero, int_types.dht_max_dht_items))
    }
}
