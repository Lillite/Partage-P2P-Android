package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.AlertListener
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.swig.settings_pack.bool_types
import org.libtorrent4j.swig.settings_pack.int_types
import org.libtorrent4j.swig.settings_pack.string_types
import java.nio.file.Files

/** LH-14: the settings of an anonymous session leave nothing beside the tunnels, and the list of anonymous torrents survives a restart. */
class AnonymousSessionsTest {
    @Test fun nothingLeavesBesideTheProxy() {
        // the user's settings with everything that could leak turned on
        val user = BtSettings(
            listenPort = 6881, networkInterface = "wlan0", upnp = true, natpmp = true, lsd = true, tcpIncoming = true, tcpOutgoing = true,
            proxyType = ProxyType.HTTP, proxyHost = "proxy.example", proxyPort = 8080, i2pBuiltIn = true,
        )
        val p = AnonymousSessions.pack(user, 41_234).swig()
        assertEquals(2, p.get_int(int_types.proxy_type.swigValue()))
        assertEquals("127.0.0.1", p.get_str(string_types.proxy_hostname.swigValue()))
        assertEquals(41_234, p.get_int(int_types.proxy_port.swigValue()))
        assertEquals("no WebRTC offer beside the circuit", 0, p.get_int(int_types.max_webtorrent_offers.swigValue()))
        assertTrue(p.get_bool(bool_types.proxy_peer_connections.swigValue()))
        assertTrue(p.get_bool(bool_types.proxy_tracker_connections.swigValue()))
        assertTrue(p.get_bool(bool_types.proxy_hostnames.swigValue()))
        assertTrue(p.get_bool(bool_types.anonymous_mode.swigValue()))
        assertFalse(p.get_bool(bool_types.enable_outgoing_tcp.swigValue()))
        assertFalse(p.get_bool(bool_types.enable_incoming_tcp.swigValue()))
        assertTrue(p.get_bool(bool_types.enable_outgoing_utp.swigValue()))
        assertFalse(p.get_bool(bool_types.enable_lsd.swigValue()))
        assertFalse(p.get_bool(bool_types.enable_upnp.swigValue()))
        assertFalse(p.get_bool(bool_types.enable_natpmp.swigValue()))
        assertFalse(p.get_bool(bool_types.allow_i2p_mixed.swigValue()))
        assertEquals("127.0.0.1:0", p.get_str(string_types.listen_interfaces.swigValue()))
        assertEquals("", p.get_str(string_types.outgoing_interfaces.swigValue()))
        assertEquals("", p.get_str(string_types.announce_ip.swigValue()))
    }

    @Test fun theListSurvivesARestartAndRejectsJunk() {
        val dir = Files.createTempDirectory("anon").toFile()
        try {
            val none = object : AlertListener {
                override fun types(): IntArray? = null
                override fun alert(alert: Alert<*>) = Unit
            }
            val id = "ab".repeat(20)
            AnonymousSessions(dir, none).apply {
                mark(id, 2)
                assertTrue(isAnonymous(id))
            }
            // a hand-edited line or a hops count out of range is ignored
            dir.resolve(AnonymousSessions.FILE).appendText("pas-une-empreinte 1\n${"cd".repeat(20)} 9\n")
            val again = AnonymousSessions(dir, none)
            assertEquals(setOf(id), again.ids())
            assertEquals(2, again.hopsOf(id))
            // without tunnels nothing starts: it waits
            assertFalse(again.add(id, org.libtorrent4j.swig.add_torrent_params(), 2, BtSettings(), null))
            assertEquals(setOf(id), again.waiting())
            again.forget(id)
            assertFalse(AnonymousSessions(dir, none).isAnonymous(id))
        } finally {
            dir.deleteTree()
        }
    }
}
