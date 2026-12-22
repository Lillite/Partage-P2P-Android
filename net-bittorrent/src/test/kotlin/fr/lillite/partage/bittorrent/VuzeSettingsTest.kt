package fr.lillite.partage.bittorrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** LD-40: the Vuze DHT runs by default and stops by itself where its UDP would leave beside BitTorrent's settings. */
class VuzeSettingsTest {
    @Test
    fun onByDefault() {
        assertNull(BtSettings().vuzeDhtStop())
        assertEquals(2, BtSettings().vuzeDhtBinds().size)
    }

    @Test
    fun stopsBesideAProxyTheAnonymousModeOrATurnedOffDht() {
        assertNotNull(BtSettings(vuzeDht = false).vuzeDhtStop())
        assertNotNull(BtSettings(dht = false).vuzeDhtStop())
        assertNotNull(BtSettings(proxyType = ProxyType.SOCKS5, proxyHost = "127.0.0.1", proxyPort = 1080).vuzeDhtStop())
        assertNotNull(BtSettings(proxyType = ProxyType.I2P).vuzeDhtStop())
        assertNotNull(BtSettings(anonymousMode = true).vuzeDhtStop())
    }

    @Test
    fun followsTheIpVersionAndTheInterface() {
        assertEquals(1, BtSettings(ipVersion = IpVersion.IPV4).vuzeDhtBinds().size)
        assertEquals(1, BtSettings(vuzeDhtIpv6 = false).vuzeDhtBinds().size)
        assertEquals(listOf(java.net.InetAddress.getByName("127.0.0.1")), BtSettings(networkInterface = "127.0.0.1").vuzeDhtBinds())
        assertEquals(emptyList<java.net.InetAddress>(), BtSettings(networkInterface = "tun-absent-9").vuzeDhtBinds())
    }
}
