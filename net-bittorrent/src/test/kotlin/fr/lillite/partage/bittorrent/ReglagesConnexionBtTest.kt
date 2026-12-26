package fr.lillite.partage.bittorrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CX-42: the libtorrent settings that were fixed in the code are now on the screen. By default
 * the session gets exactly what it got before (nothing lowered, no delay shorter than
 * libtorrent's), and each one, changed on the screen, reaches the session (EverySettingActsTest
 * goes through the catalog).
 */
class ReglagesConnexionBtTest {
    private val keys = listOf(
        "maxFailcount", "minReconnectSeconds", "handshakeTimeout", "inactivityTimeout", "closeRedundantConnections", "smoothConnects",
        "utpConnectTimeoutMs", "utpSynResends", "pausedPeerlistSize", "maxRetryPortBind", "listenSystemPortFallback",
    )

    private fun dump(s: BtSettings) = s.toSettingsPack().let { p -> RawSettings.all.associate { it.name to RawSettings.valueOf(p, it) } }

    @Test fun defaultsAreTheValuesAppliedBefore() {
        val s = BtSettings()
        val d = dump(s)
        assertEquals("3", d["max_failcount"])
        assertEquals("30", d["min_reconnect_time"])
        assertEquals("10", d["handshake_timeout"])
        assertEquals("600", d["inactivity_timeout"])
        assertEquals("1500", d["utp_connect_timeout"]) // OPT-13: 3000 before
        assertEquals("2", d["utp_syn_resends"])
        assertEquals("10", d["max_retry_port_bind"])
        assertEquals((s.maxPeerlistSize / 4).toString(), d["max_paused_peerlist_size"])
        for (b in listOf("close_redundant_connections", "smooth_connects", "listen_system_port_fallback")) assertEquals(b, "true", d[b])
    }

    @Test fun everyOneIsOnTheScreenAndActs() {
        for (k in keys) {
            val item = BtSettingsCatalog.items.firstOrNull { it.key == k }
            assertTrue("$k à l'écran", item != null)
            assertEquals(k, SettingItem.Section.CONNECTION, item!!.section)
        }
        val chosen = BtSettings(pausedPeerlistSize = 1_234, handshakeTimeout = 20, utpConnectTimeoutMs = 5_000, listenSystemPortFallback = false)
        val d = dump(chosen)
        assertEquals("1234", d["max_paused_peerlist_size"])
        assertEquals("20", d["handshake_timeout"])
        assertEquals("5000", d["utp_connect_timeout"])
        assertEquals("false", d["listen_system_port_fallback"])
    }

    /** A paused list longer than the active one would keep more peers paused than active: capped. */
    @Test fun pausedListNeverLongerThanTheActiveOne() {
        val s = BtSettings(pausedPeerlistSize = 1_000_000)
        assertEquals(s.maxPeerlistSize.toString(), dump(s)["max_paused_peerlist_size"])
    }
}
