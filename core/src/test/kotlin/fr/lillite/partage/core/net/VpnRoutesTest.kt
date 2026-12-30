package fr.lillite.partage.core.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.net.InetAddress

/** VP-7: which VPN carries the Internet, from its routes. */
class VpnRoutesTest {
    private fun carries(vararg routes: String, own: List<String> = listOf("10.8.0.2", "fd00::2")) =
        VpnRoutes.carriesInternet(own.map(InetAddress::getByName)) { a -> routes.any { covers(it, a) } }

    private fun covers(route: String, a: InetAddress): Boolean {
        val net = InetAddress.getByName(route.substringBefore('/')).address
        val shift = net.size * 8 - route.substringAfter('/').toInt()
        return net.size == a.address.size && BigInteger(1, net).shiftRight(shift) == BigInteger(1, a.address).shiftRight(shift)
    }

    @Test fun vp7AFullVpnCarriesTheInternet() {
        assertTrue(carries("0.0.0.0/0"))
        assertTrue(carries("0.0.0.0/1", "128.0.0.0/1"))
        assertTrue(carries("::/0"))
        // the home network left out: many smaller routes, no default one
        assertTrue(carries("0.0.0.0/5", "8.0.0.0/7", "11.0.0.0/8", "12.0.0.0/6", "16.0.0.0/4", "32.0.0.0/3", "64.0.0.0/2", "128.0.0.0/2", "192.0.0.0/9", "193.0.0.0/8", "194.0.0.0/7", "196.0.0.0/6", "200.0.0.0/5", "208.0.0.0/4"))
    }

    @Test fun vp7APrivateNetworkOrAFilterDoesNot() {
        assertFalse(carries("100.64.0.0/10", "fd7a:115c:a1e0::/48"))
        assertFalse(carries("10.0.0.0/8", "192.168.0.0/16"))
        assertFalse(carries("10.111.222.3/32", "1.1.1.1/32"))
        // the family the VPN does not have, blocked by Android with a route of its own
        assertFalse(carries("10.111.222.3/32", "::/0", own = listOf("10.111.222.1", "fe80::1")))
        assertFalse(carries())
    }
}
