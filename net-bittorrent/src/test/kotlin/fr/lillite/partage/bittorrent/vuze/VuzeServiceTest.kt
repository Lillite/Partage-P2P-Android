package fr.lillite.partage.bittorrent.vuze

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * LD-40: the service that runs the Vuze DHT next to libtorrent: a torrent seeded by one phone is
 * announced, another phone downloading it gets that peer for libtorrent; nothing else is announced.
 */
class VuzeServiceTest {
    private val services = ArrayList<VuzeService>()
    private val fast = VuzeService.Timing(tickMs = 100, joinRetryMs = 300, refreshMs = 60_000, getMinMs = 300, getMaxMs = 2_000, republishMs = 60_000)

    private fun freePort(host: InetAddress) = DatagramSocket(InetSocketAddress(host, 0)).use { it.localPort }

    private class Phone(val address: InetSocketAddress, val torrents: CopyOnWriteArrayList<VuzeTorrent>, val found: ConcurrentHashMap<String, List<VuzePeer>>)

    private fun phone(n: Int, seeds: () -> List<InetSocketAddress>, tcpPort: Int): Phone {
        val host = InetAddress.getByName("127.0.0.$n")
        val port = freePort(host)
        val torrents = CopyOnWriteArrayList<VuzeTorrent>()
        val found = ConcurrentHashMap<String, List<VuzePeer>>()
        val s = VuzeService(
            port, listOf(host), { torrents.toList() }, { VuzePeers.encode(tcpPort, port, port, true) },
            { id, peers -> found.merge(id, peers) { a, b -> (a + b).distinctBy { it.address } } },
            seeds, fast,
        )
        services += s
        s.start()
        return Phone(InetSocketAddress(host, port), torrents, found)
    }

    @After
    fun close() = services.forEach { it.close() }

    private fun waitFor(what: String, ms: Long = 20_000, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!ok()) {
            check(System.currentTimeMillis() < end) { "délai dépassé : $what" }
            Thread.sleep(50)
        }
    }

    @Test
    fun aSeededTorrentReachesAnotherPhone() {
        val first = CopyOnWriteArrayList<InetSocketAddress>()
        val phones = List(6) { i -> phone(i + 20, { first.toList() }, 40_000 + i) }
        first += phones[0].address
        waitFor("tables remplies") { services.all { it.status().contacts >= 3 } }
        val infohash = ByteArray(20) { (it + 40).toByte() }
        phones[1].torrents += VuzeTorrent("t", infohash, seeding = true)
        waitFor("torrent annoncé") { services[1].status().announced == 1 }
        phones[4].torrents += VuzeTorrent("t", infohash, seeding = false)
        waitFor("pair trouvé") { phones[4].found["t"].orEmpty().isNotEmpty() }
        val peer = phones[4].found["t"]!!.single()
        assertEquals(InetSocketAddress(phones[1].address.address, 40_001), peer.address)
        assertTrue(peer.seed && peer.cryptoOnly)
        assertEquals(1, services[4].swarm("t")?.seeds)
        assertEquals(0, services[4].swarm("t")?.downloaders)
        assertEquals("aucun autre torrent annoncé", 0, services[2].status().announced)
        // the seeding phone looks its torrent up too (every 2 s here): its own value never comes back as a peer
        val before = services[1].swarm("t")?.at ?: 0L
        waitFor("le semeur a cherché son torrent") { (services[1].swarm("t")?.at ?: 0L) > before }
        assertTrue("on ne se trouve pas soi-même : ${phones[1].found}", phones[1].found["t"].orEmpty().none { it.address.port == 40_001 })
        assertEquals(0, services[1].swarm("t")?.seeds)
    }

    @Test
    fun aRemovedTorrentIsNoLongerFollowed() {
        val first = CopyOnWriteArrayList<InetSocketAddress>()
        val phones = List(3) { i -> phone(i + 40, { first.toList() }, 41_000 + i) }
        first += phones[0].address
        waitFor("tables remplies") { services.all { it.status().contacts >= 1 } }
        phones[1].torrents += VuzeTorrent("t", ByteArray(20) { 9 }, seeding = true)
        waitFor("torrent annoncé") { services[1].status().announced == 1 }
        phones[1].torrents.clear()
        waitFor("torrent oublié") { services[1].status().announced == 0 }
    }

    @Test
    fun stopsAndStartsAgain() {
        val s = phone(60, { emptyList() }, 42_000)
        assertTrue(services[0].running)
        services[0].close()
        assertTrue(!services[0].running)
        assertEquals(VuzeStatus(false, 0, 0, null, 0, 0, 0, 0), services[0].status())
        services[0].start()
        assertTrue(services[0].running)
        assertTrue("le port est rouvert", runCatching { DatagramSocket(s.address) }.isFailure)
    }
}

/** LD-40: the Vuze DHT listens where BitTorrent does, never beside the chosen interface. */
class VuzeBindsTest {
    @Test
    fun wildcardsByDefault() {
        assertEquals(listOf("0.0.0.0", "::"), vuzeBinds("", v4 = true, v6 = true).map { it.hostAddress.substringBefore('%').replace("0:0:0:0:0:0:0:0", "::") })
        assertEquals(listOf("0.0.0.0"), vuzeBinds("", v4 = true, v6 = false).map { it.hostAddress })
    }

    @Test
    fun anAddressOrAnInterfaceIsKept() {
        assertEquals(listOf(InetAddress.getByName("127.0.0.1")), vuzeBinds("127.0.0.1", v4 = true, v6 = true))
        val all = java.net.NetworkInterface.getNetworkInterfaces().toList()
        val described = all.joinToString { i -> "${i.name} (actif ${i.isUp}, boucle ${i.isLoopback}, ${i.inetAddresses.toList()})" }
        // the loopback interface that carries 127.0.0.1 (a machine can have others, without IPv4)
        val lo = all.firstOrNull { i -> i.isUp && i.isLoopback && i.inetAddresses.toList().any { it !is java.net.Inet6Address } }
        org.junit.Assume.assumeTrue("aucune interface de boucle IPv4 active : $described", lo != null)
        val got = vuzeBinds(lo!!.name, v4 = true, v6 = false)
        // the CI's loopback also carries 10.77.0.x (interop tests): any IPv4 address of that interface is right
        val ipv4 = lo.inetAddresses.toList().filter { it !is java.net.Inet6Address }
        assertTrue("interface ${lo.name} → $got ; interfaces : $described", got.single() in ipv4)
    }

    @Test
    fun anAbsentInterfaceGivesNothing() {
        assertTrue(vuzeBinds("tun-absent-9", v4 = true, v6 = true).isEmpty())
    }
}
