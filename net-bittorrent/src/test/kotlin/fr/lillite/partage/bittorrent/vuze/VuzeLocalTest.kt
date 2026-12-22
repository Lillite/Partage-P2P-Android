package fr.lillite.partage.bittorrent.vuze

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress

/** LD-40: a small DHT of our own nodes on this machine: join, write a torrent's peer, read it from another node. */
class VuzeLocalTest {
    private val nodes = ArrayList<VuzeNode>()

    /**
     * Each node on its own loopback address, 127.N.0.1: the DHT folds the last byte of an IPv4
     * address and the port into 50 values (Sybil limit), so 127.0.0.2 and 127.0.0.10 may share an id;
     * the second byte is kept whole.
     */
    private fun node(): VuzeNode = VuzeNode(DatagramSocket(InetSocketAddress(InetAddress.getByName("127.${nodes.size + 2}.0.1"), 0))).also { nodes += it }

    @After
    fun close() = nodes.forEach { it.close() }

    @Test
    fun joinAnnounceAndFind() {
        val seed = node()
        val others = List(8) { node() }
        others.forEach { n -> VuzeDht(n).join(listOf(seed.external)) }
        val known = seed.table.all().map { it.address }.toSet()
        assertTrue("le premier nœud connaît les autres ; absents : ${others.map { it.external }.filter { it !in known }}", known.containsAll(others.map { it.external }))
        val infohash = ByteArray(20) { (it * 7).toByte() }
        val writer = VuzeDht(others[0])
        val stored = writer.announce(infohash, VuzePeers.encode(51413, 51413, others[0].external.port, true), VuzePeers.SEEDING)
        assertTrue("valeur écrite chez plusieurs nœuds : $stored", stored >= 3)
        val peers = VuzeDht(others[7]).peers(infohash)
        assertEquals(listOf(InetSocketAddress(others[0].external.address, 51413)), peers.map { it.address })
        assertTrue(peers[0].seed && peers[0].cryptoOnly)
        assertEquals(51413, peers[0].udpPort)
    }

    @Test
    fun aStoreWithoutTheTokenIsRefused() {
        val a = node()
        val b = node()
        val key = VuzeIds.key(ByteArray(20))
        val v = VuzeValue(1, a.now(), "6881".toByteArray(), VuzeContact(a.external, VuzeWire.VERSION), 1)
        val r = a.ask(b.external, VuzeAsk.Store(12345, listOf(key), listOf(listOf(v)))).get()
        assertTrue(r?.answer is VuzeAnswer.Store)
        assertEquals("aucune valeur gardée sans le jeton", 0, b.store.size())
        val token = (a.ask(b.external, VuzeAsk.FindNode(key)).get()!!.answer as VuzeAnswer.FindNode).randomId
        a.ask(b.external, VuzeAsk.Store(token, listOf(key), listOf(listOf(v)))).get()
        assertEquals(1, b.store.size())
    }

    @Test
    fun aWrongAddressIsCorrected() {
        val a = node()
        val b = node()
        val real = a.external
        // a believes it is elsewhere: b answers « wrong address » with the one it sees, a learns it and asks again
        a.learnExternal(InetSocketAddress(InetAddress.getByName("198.51.100.1"), 9))
        val r = a.ask(b.external, VuzeAsk.Ping).get()
        assertEquals(VuzeAnswer.Ping, r?.answer)
        assertEquals(real, a.external)
    }
}
