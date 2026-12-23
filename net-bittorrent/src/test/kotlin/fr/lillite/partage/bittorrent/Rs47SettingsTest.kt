package fr.lillite.partage.bittorrent

import org.junit.Assert.assertEquals
import org.junit.Test
import org.libtorrent4j.swig.settings_pack

/** RS-47: libtorrent settings now set by the app, with libtorrent's own defaults kept. */
class Rs47SettingsTest {
    private fun int(s: BtSettings, k: settings_pack.int_types) = s.toSettingsPack().getInteger(k.swigValue())
    private fun bool(s: BtSettings, k: settings_pack.bool_types) = s.toSettingsPack().getBoolean(k.swigValue())

    @Test fun theDefaultsAreLibtorrentsAndTheChoicesReachTheSession() {
        val d = BtSettings()
        assertEquals(1800, int(d, settings_pack.int_types.auto_scrape_interval))
        assertEquals(300, int(d, settings_pack.int_types.auto_scrape_min_interval))
        assertEquals(300, int(d, settings_pack.int_types.local_service_announce_interval))
        assertEquals(true, bool(d, settings_pack.bool_types.dht_prefer_verified_node_ids))
        assertEquals(false, bool(d, settings_pack.bool_types.dht_enforce_node_id))
        assertEquals(true, bool(d, settings_pack.bool_types.dht_ignore_dark_internet))
        val c = d.copy(autoScrapeIntervalSeconds = 900, lsdIntervalSeconds = 10, dhtEnforceNodeId = true, dhtIgnoreDarkInternet = false)
        assertEquals(900, int(c, settings_pack.int_types.auto_scrape_interval))
        // BEP 14: never more than one local announce a minute
        assertEquals(60, int(c, settings_pack.int_types.local_service_announce_interval))
        assertEquals(true, bool(c, settings_pack.bool_types.dht_enforce_node_id))
        assertEquals(false, bool(c, settings_pack.bool_types.dht_ignore_dark_internet))
    }
}
