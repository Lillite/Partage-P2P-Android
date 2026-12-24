package fr.lillite.partage.bittorrent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** RS-26, RS-27: the UDP scrape of the search leaves straight from the phone, so never beside a chosen route. */
class SearchCountRouteTest {
    @Test fun neverBesideAProxyAChosenInterfaceOrInAnonymousMode() {
        assertTrue(countRouteAllowed(BtSettings()))
        assertFalse(countRouteAllowed(BtSettings(proxyType = ProxyType.SOCKS5)))
        assertFalse(countRouteAllowed(BtSettings(proxyType = ProxyType.I2P)))
        assertFalse(countRouteAllowed(BtSettings(networkInterface = "tun0")))
        assertFalse(countRouteAllowed(BtSettings(anonymousMode = true)))
    }
}
