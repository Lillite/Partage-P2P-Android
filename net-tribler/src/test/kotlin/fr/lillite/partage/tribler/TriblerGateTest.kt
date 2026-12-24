package fr.lillite.partage.tribler

import fr.lillite.partage.core.SearchQuery
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress

/** LH-7, LH-9: the kill switch's gate lets nothing out; the search source answers from the store at once. */
class TriblerGateTest {
    @Test(timeout = 20_000)
    fun closedGateSendsNothing() {
        DatagramSocket(0).use { listener ->
            listener.soTimeout = 1_500
            var open = false
            val gate = object : Ipv8Gate {
                override fun canSend() = open
            }
            val target = InetSocketAddress("127.0.0.1", listener.localPort)
            TriblerNode(Ipv8PrivateKey.generate(), gate = gate, bootstrap = { listOf(target) }).use { node ->
                node.start()
                Thread.sleep(1_200) // two walks at least
                assertEquals(0L, node.node.sent.get())
                val nothing = runCatching { listener.receive(DatagramPacket(ByteArray(2048), 2048)) }
                assertTrue("un paquet est sorti malgré la coupure", nothing.isFailure)
                // the VPN is back: the walk starts again by itself
                open = true
                val p = DatagramPacket(ByteArray(2048), 2048)
                listener.soTimeout = 5_000
                listener.receive(p)
                assertEquals(Discovery.INTRO_REQUEST, Packets.msgId(p.data.copyOf(p.length)))
            }
        }
    }

    @Test(timeout = 30_000)
    fun searchSourceAnswersFromTheStore() {
        val node = TriblerNode(Ipv8PrivateKey.generate(), gate = object : Ipv8Gate { override fun canSend() = false }, bootstrap = { emptyList() })
        node.store.add(TorrentMetadata.unsignedOf(ByteArray(20) { 5 }, 700, "Big Buck Bunny 1080p", "", 1_600_000_000).copy(seeders = 4, leechers = 1))
        node.store.add(TorrentMetadata.unsignedOf(ByteArray(20) { 6 }, 800, "Sintel", "", 0))
        val source = TriblerSearchSource { node }
        // runBlocking on the test's own thread: the flow waits for peers (none) then for answers
        val hits = runBlocking { source.search(SearchQuery("bunny 1080P")).toList() }
        assertEquals(listOf("Big Buck Bunny 1080p"), hits.map { it.title })
        val h = hits.single()
        assertEquals(5, h.sources)
        assertEquals(4, h.completeSources)
        assertEquals(1_600_000_000_000L, h.published)
        assertTrue(h.link.startsWith("magnet:?xt=urn:btih:" + "05".repeat(20)))
        assertEquals("Tribler", h.origin)
        // stopped node: no hit, no wait; runBlocking again on the test's own thread
        val none = runBlocking { TriblerSearchSource { null }.search(SearchQuery("bunny")).toList() }
        assertTrue(none.isEmpty())
    }
}
