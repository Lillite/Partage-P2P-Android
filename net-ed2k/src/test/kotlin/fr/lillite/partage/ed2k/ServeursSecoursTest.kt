package fr.lillite.partage.ed2k

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files

/** AE-9 (plan 1.13): the rescue when no server is left, and the servers named by clients. */
class ServeursSecoursTest {
    private val dir: File = Files.createTempDirectory("serveurs-secours").toFile()
    private val app = listOf(ServerEntry("A", "203.0.113.10", 4661), ServerEntry("B", "203.0.113.11", 4242))
    private var clock = 1_000_000_000L
    private val list = ServerList(File(dir, "server.met"), { app }, now = { clock / 1000 })

    @After fun clean() {
        // only the file this test wrote, then its own empty folder
        File(dir, "server.met").delete()
        dir.listFiles()?.forEach { if (!Files.isSymbolicLink(it.toPath()) && it.isFile) it.delete() }
        dir.delete()
    }

    private fun addr(ip: String, port: Int) = InetSocketAddress(InetAddress.getByName(ip), port)

    @Test fun `les serveurs de l'appli reviennent apres avoir ete retires`() {
        list.ensureLoaded()
        list.remove("203.0.113.10:4661")
        assertEquals(null, list.get("203.0.113.10:4661"))
        assertEquals(1, list.restoreBundled())
        val back = list.get("203.0.113.10:4661")
        assertNotNull(back)
        assertEquals(0, back!!.fails)
        assertEquals(ServerOrigin.BUNDLED, back.origin)
    }

    @Test fun `le secours relit les annuaires au plus toutes les 30 minutes`() {
        var favourites = false
        val srv = Ed2kServers(list, { ServerPolicy(favoritesOnly = favourites) }, now = { clock })
        var rereads = 0
        list.rereadDirectories = { rereads++; true }
        list.ensureLoaded()
        list.remove("203.0.113.11:4242")
        assertTrue(srv.rescue())
        assertEquals(1, rereads)
        assertNotNull(list.get("203.0.113.11:4242"))
        clock += Ed2kServers.RESCUE_EVERY - 1
        assertFalse(srv.rescue())
        assertEquals(1, rereads)
        clock += 1
        assertTrue(srv.rescue())
        assertEquals(2, rereads)
        // favourites only: the list is the user's, nothing is added for them
        favourites = true
        clock += Ed2kServers.RESCUE_EVERY
        assertFalse(srv.rescue())
        assertEquals(2, rereads)
    }

    @Test fun `le serveur d'un client rejoint la liste, mis a l'ecart`() {
        list.rules = ServerListRules(addFromClients = true)
        val c = ClientServers(list, now = { clock })
        assertTrue(c.seen(addr("198.51.100.7", 4661)))
        val e = list.get("198.51.100.7:4661")
        assertNotNull(e)
        assertEquals(ServerOrigin.CLIENT, e!!.origin)
        assertTrue(ServerOrigin.CLIENT in ServerTrust.QUARANTINED)
        // the same address again, and a known one, add nothing
        assertFalse(c.seen(addr("198.51.100.7", 4661)))
        assertFalse(c.seen(addr("203.0.113.10", 4661)))
    }

    @Test fun `reglage eteint, aucun serveur de client`() {
        list.rules = ServerListRules(addFromClients = false)
        assertFalse(ClientServers(list, now = { clock }).seen(addr("198.51.100.8", 4661)))
        assertEquals(null, list.get("198.51.100.8:4661"))
    }

    @Test fun `adresses privees, reservees ou ports faux refusees`() {
        list.rules = ServerListRules(addFromClients = true)
        val c = ClientServers(list, now = { clock })
        for (ip in listOf("10.0.0.1", "192.168.1.2", "172.16.0.3", "127.0.0.1", "169.254.1.1", "100.64.0.1", "0.1.2.3", "224.0.0.1", "240.0.0.1", "255.255.255.255", "198.18.0.1", "192.0.0.5")) {
            assertFalse(ip, c.seen(addr(ip, 4661)))
        }
        assertFalse(c.seen(addr("2001:db8::1", 4661)))
        assertFalse(c.seen(InetSocketAddress(InetAddress.getByName("198.51.100.9"), 0)))
    }

    @Test fun `au plus 20 nouveaux serveurs de clients par heure`() {
        list.rules = ServerListRules(addFromClients = true)
        val c = ClientServers(list, now = { clock })
        repeat(ClientServers.MAX_PER_HOUR) { assertTrue(c.seen(addr("198.51.100.${10 + it}", 4661))) }
        assertFalse(c.seen(addr("198.51.100.99", 4661)))
        clock += 3_600_000L
        // the address refused over the limit is taken in the next hour
        assertTrue(c.seen(addr("198.51.100.99", 4661)))
    }
}
