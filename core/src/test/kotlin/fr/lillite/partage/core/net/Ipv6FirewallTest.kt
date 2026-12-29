package fr.lillite.partage.core.net

import java.net.Inet6Address
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Ipv6FirewallTest {
    private val a1 = InetAddress.getByName("2a01:e0a::1") as Inet6Address
    private val a2 = InetAddress.getByName("2a01:e0a::2") as Inet6Address

    @Test fun opensRenewsAndClosesHoles() {
        val opened = mutableListOf<String>(); val closed = mutableListOf<String>()
        var addrs = listOf(a1, a2)
        var refuse = false
        val fw = Ipv6Firewall(
            open = { p, a, port, life, _, old ->
                opened += "${a.hostAddress}/$port/$p/" + (if (old != null) "renouvelé" else "neuf")
                if (refuse) PinholeResult.Failed(listOf("UPnP : la box interdit"))
                else PinholeResult.Opened(Pinhole(p, a, port, MapMethod.UPNP, life, "id", obtainedAtMillis = 0))
            },
            close = { h, _ -> closed += "${h.address.hostAddress}/${h.port}" },
            addresses = { addrs }, lifetimeSeconds = 3600,
        )
        val ports = setOf(MapProtocol.TCP to 6881, MapProtocol.UDP to 6881)
        fw.sync(ports, now = 0)
        assertEquals(4, opened.size) // 2 addresses × 2 protocols
        assertEquals(4, fw.openCount)
        assertTrue(fw.status, fw.status.startsWith("ouvert (UPnP)"))
        fw.sync(ports, now = 60_000) // nothing due
        assertEquals(4, opened.size)
        fw.sync(ports, now = 1_800_000) // half the lease: renewed
        assertEquals(8, opened.size)
        assertTrue(opened.drop(4).all { it.endsWith("renouvelé") })
        // An address goes away: its holes close.
        addrs = listOf(a1)
        fw.sync(ports, now = 1_800_001)
        assertEquals(2, closed.size)
        assertEquals(2, fw.openCount)
        // Refused: reported, and not asked again for 30 minutes.
        fw.closeAll(); refuse = true; opened.clear()
        fw.sync(ports, now = 2_000_000)
        assertTrue(fw.status, fw.status.contains("la box interdit"))
        assertEquals(2, opened.size)
        fw.sync(ports, now = 2_000_000 + 60_000)
        assertEquals(2, opened.size)
        fw.sync(ports, now = 2_000_000 + 31 * 60_000)
        assertEquals(4, opened.size)
        // No IPv6 address at all.
        addrs = emptyList()
        fw.sync(ports, now = 9_000_000)
        assertEquals("pas d'adresse IPv6 publique sur ce réseau", fw.status)
    }

    @Test fun onlyGlobalAddresses() {
        assertTrue(Ipv6Firewall.isGlobal(a1))
        listOf("fe80::1", "fd00::1", "::1", "ff02::1", "::").forEach {
            assertTrue(it, !Ipv6Firewall.isGlobal(InetAddress.getByName(it) as Inet6Address))
        }
    }

    /** DG-36 : une adresse IPv6 sans route vers l'Internet IPv6 : rien n'est demandé à la box, puis tout s'ouvre dès que la route existe. */
    @Test fun noRouteAsksNothing() {
        var routed = false
        var asked = 0
        val said = mutableListOf<String>()
        val fw = Ipv6Firewall(
            open = { p, a, port, life, _, _ -> asked++; PinholeResult.Opened(Pinhole(p, a, port, MapMethod.PCP, life, null, obtainedAtMillis = 0)) },
            close = { _, _ -> }, addresses = { listOf(a1, a2) }, log = { said += it }, routed = { routed },
        )
        val ports = setOf(MapProtocol.TCP to 6881, MapProtocol.UDP to 6881)
        fw.sync(ports, now = 0)
        fw.sync(ports, now = 60_000)
        assertEquals(0, asked)
        assertTrue(fw.status, fw.status.contains("Internet IPv6"))
        assertEquals("dit une seule fois", 1, said.size)
        routed = true
        fw.sync(ports, now = 120_000)
        assertEquals(4, fw.openCount)
        // the route lost for a moment closes nothing
        routed = false
        fw.sync(ports, now = 180_000)
        assertEquals(4, fw.openCount)
    }
}
