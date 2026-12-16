package fr.lillite.partage.bittorrent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** RS-87: which heard peers are given to a torrent (no native engine needed). */
class HeardPeersTest {
    @Test fun rs87OnlyPublicTorrentsAndPublicAddresses() {
        val p = HeardPeers()
        assertTrue(p.take("a", "93.184.216.34", 6881, isPrivate = false))
        assertTrue("100.128 est public", p.take("a", "100.128.0.1", 6881, isPrivate = false))
        assertTrue(p.take("a", "2606:2800:220:1:248:1893:25c8:1946", 6881, isPrivate = false))
        assertFalse("torrent privé : jamais", p.take("b", "93.184.216.34", 6881, isPrivate = true))
        for (local in listOf("10.0.0.2", "192.168.1.5", "172.16.0.1", "127.0.0.1", "169.254.1.1", "0.0.0.0", "::1", "fe80::1", "fd00::1", "224.0.0.1", "100.64.0.1", "100.127.255.254", "0.1.2.3", "240.0.0.1", "255.255.255.255")) {
            assertFalse("adresse non publique : $local", p.take("c", local, 6881, isPrivate = false))
        }
        assertFalse("un nom n'est jamais résolu", p.take("c", "example.com", 6881, isPrivate = false))
        assertFalse("port invalide", p.take("c", "93.184.216.34", 0, isPrivate = false))
    }

    @Test fun rs87AtMostFiftyPerTorrentEveryTenMinutes() {
        var t = 0L
        val p = HeardPeers(now = { t })
        repeat(50) { assertTrue(p.take("a", "93.184.216.${it + 1}", 6881, isPrivate = false)) }
        assertFalse("51e pair dans la même fenêtre", p.take("a", "93.184.217.1", 6881, isPrivate = false))
        assertTrue("un autre torrent a sa propre fenêtre", p.take("b", "93.184.217.1", 6881, isPrivate = false))
        t += 10 * 60_000L
        assertTrue("fenêtre suivante", p.take("a", "93.184.217.1", 6881, isPrivate = false))
    }
}
