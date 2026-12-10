package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Journal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException

/** DG-11 : les nœuds d'amorçage DHT qui ne se résolvent plus sont nommés dans le journal. */
class DhtRoutersCheckTest {
    private val ok = InetAddress.getByAddress("router.ok.example", byteArrayOf(192.toByte(), 0, 2, 1))

    private fun resolver(alive: Set<String>): (String) -> List<InetAddress> = { h -> if (h in alive) listOf(ok) else throw UnknownHostException(h) }

    @Test fun hostsAreReadFromNodes() {
        assertEquals("router.example.org", DhtRoutersCheck.host("router.example.org:6881"))
        assertEquals("dht.example.net", DhtRoutersCheck.host(" DHT.example.net:42069 "))
        assertNull(DhtRoutersCheck.host("192.0.2.7:6881"))
        assertNull(DhtRoutersCheck.host("[2001:db8::1]:6881"))
        assertNull(DhtRoutersCheck.host(""))
        assertNull(DhtRoutersCheck.host("2001:db8::1:6881"))
    }

    @Test fun deadHostsAreNamed() {
        val r = DhtRoutersCheck.run(listOf("a.example:6881", "b.example:6881", "a.example:25401", "192.0.2.9:6881"), resolver(setOf("a.example")))
        assertEquals(listOf("a.example"), r.alive)
        assertEquals(listOf("b.example"), r.dead)
        val line = Journal.ring().last { it.tag == "BitTorrent DHT" }
        assertTrue(line.message, line.message.contains("b.example"))
    }

    @Test fun noneResolvesIsAnAnomaly() {
        val r = DhtRoutersCheck.run(listOf("x.example:1", "y.example:2"), resolver(emptySet()))
        assertTrue(r.alive.isEmpty())
        assertTrue(Journal.anomalies.value.any { it.kind == "DHT sans amorçage" })
    }

    /** No DNS request beside a proxy, I2P or the anonymous mode (it would reveal BitTorrent to the resolver). */
    @Test fun neverBesideAProxy() {
        assertTrue(DhtRoutersCheck.allowed(BtSettings()))
        assertFalse(DhtRoutersCheck.allowed(BtSettings(proxyType = ProxyType.SOCKS5)))
        assertFalse(DhtRoutersCheck.allowed(BtSettings(i2pBuiltIn = true)))
        assertFalse(DhtRoutersCheck.allowed(BtSettings(anonymousMode = true)))
        assertFalse(DhtRoutersCheck.allowed(BtSettings(dht = false)))
    }

    @Test fun shippedListIsWellFormed() {
        assertTrue(BtSettings.DHT_ROUTERS.size >= 3)
        BtSettings.DHT_ROUTERS.forEach { n ->
            assertTrue(n, Regex("^[a-z0-9.-]+:\\d{1,5}$").matches(n))
            assertTrue(n, DhtRoutersCheck.host(n) != null)
        }
    }
}
