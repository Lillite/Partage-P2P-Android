package fr.lillite.partage.tribler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress

/**
 * LH-4, LH-12: what a stranger can make us do. A peer that never answered our walk gets no answer
 * (a spoofed address would make us flood someone else); an answer we never asked for adds nobody;
 * a peer keeps its address; malformed queries are refused; the bootstrap servers are asked at most
 * once every 30 s.
 */
class TriblerSafetyTest {
    private val prefix = Packets.prefix(ContentDiscovery.COMMUNITY_ID)

    private class Probe : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getLoopbackAddress()).apply { soTimeout = 1_000 }
        val address = InetSocketAddress(InetAddress.getLoopbackAddress(), socket.localPort)
        fun receiveAll(): List<ByteArray> = buildList {
            while (true) {
                val p = DatagramPacket(ByteArray(2048), 2048)
                if (runCatching { socket.receive(p) }.isFailure) break
                add(p.data.copyOf(p.length))
            }
        }
        override fun close() = socket.close()
    }

    private fun node(store: TriblerStore = TriblerStore(100), bootstrap: () -> List<InetSocketAddress> = { emptyList() }) =
        Ipv8Node(Ipv8PrivateKey.generate(), 0).let { n ->
            n.start()
            n to ContentDiscovery(n, store, bootstrap = bootstrap)
        }

    private fun select(json: String) = WireWriter().u32(7).varlenH(json.toByteArray()).toByteArray()

    @Test(timeout = 20_000)
    fun strangersGetNoAnswer() {
        val store = TriblerStore(100).apply { add(TorrentMetadata.unsignedOf(ByteArray(20) { 1 }, 1, "Ubuntu", "", 0).copy(seeders = 3)) }
        val (n, cd) = node(store)
        n.use {
            Probe().use { victim ->
                val attacker = Ipv8PrivateKey.generate()
                for ((id, body) in listOf(
                    ContentDiscovery.REMOTE_SELECT to select("""{"txt_filter":"\"ubuntu\""}"""),
                    ContentDiscovery.REMOTE_SELECT to select("{}"),
                    ContentDiscovery.HEALTH_REQUEST to byteArrayOf(1),
                    ContentDiscovery.VERSION_REQUEST to ByteArray(0),
                    ContentDiscovery.HEALTH to ContentDiscovery.healthPayload(2, store.alive()),
                )) cd.onPacket(victim.address, Packets.signed(prefix, id, attacker, body))
                // an unsigned puncture-request naming the victim
                cd.onPacket(victim.address, Packets.unsigned(prefix, Discovery.PUNCTURE_REQUEST, Discovery.punctureRequest(1, Discovery.PunctureRequest(victim.address, victim.address, 1), false)))
                assertEquals(0, victim.receiveAll().size)
                assertEquals(0, cd.peerCount())
            }
        }
    }

    @Test(timeout = 20_000)
    fun unaskedAnswersAddNobodyAndPeersKeepTheirAddress() {
        val (n, cd) = node()
        n.use {
            Probe().use { other ->
                val stranger = Ipv8PrivateKey.generate()
                val resp = Discovery.IntroResponse(InetSocketAddress("192.0.2.9", 9), NO_ADDRESS, NO_ADDRESS, NO_ADDRESS, NO_ADDRESS, 1, true, false, false, false)
                cd.onPacket(other.address, Packets.signed(prefix, Discovery.INTRO_RESPONSE, stranger, Discovery.introResponse(1, resp)))
                assertEquals(0, cd.peerCount())
                // a request is kept (as py-ipv8), but not proven; a replay from another address does not move it
                val req = Discovery.IntroRequest(InetSocketAddress(InetAddress.getLoopbackAddress(), n.localPort), NO_ADDRESS, NO_ADDRESS, true, 5, true, false)
                val packet = Packets.signed(prefix, Discovery.INTRO_REQUEST, stranger, Discovery.introRequest(1, req))
                cd.onPacket(other.address, packet)
                assertEquals(1, cd.peerCount())
                assertTrue(cd.peers().none { it.proven })
                cd.onPacket(InetSocketAddress(InetAddress.getLoopbackAddress(), 40_000), packet)
                assertEquals(listOf(other.address), cd.peers().map { it.address })
            }
        }
    }

    /**
     * A peer that walked to us first is proven by our own walk within two steps (else it would get
     * no answer and Tribler would drop us); proven, it gets answers, malformed ranges included.
     */
    @Test(timeout = 20_000)
    fun aPeerThatCameFirstIsProvenThenAnswered() {
        val store = TriblerStore(100).apply { for (i in 1..3) add(TorrentMetadata.unsignedOf(ByteArray(20) { i.toByte() }, 1, "Ubuntu $i", "", 0)) }
        val (n, cd) = node(store)
        n.use {
            Probe().use { other ->
                val k = Ipv8PrivateKey.generate()
                val me = InetSocketAddress(InetAddress.getLoopbackAddress(), n.localPort)
                val req = Discovery.IntroRequest(me, NO_ADDRESS, NO_ADDRESS, true, 5, true, false)
                cd.onPacket(other.address, Packets.signed(prefix, Discovery.INTRO_REQUEST, k, Discovery.introRequest(1, req)))
                other.receiveAll() // our introduction-response
                cd.step()
                cd.step()
                // our walk reached it: answer that request with its identifier
                // it said it speaks the new style: our request is the new-style one
                val ours = other.receiveAll().filter { Packets.msgId(it) == Discovery.NEW_INTRO_REQUEST }.single()
                val asked = Discovery.readIntroRequest(Packets.openSigned(ours)!!.body, true)
                val resp = Discovery.IntroResponse(me, NO_ADDRESS, NO_ADDRESS, NO_ADDRESS, NO_ADDRESS, asked.identifier, true, false, false, true)
                cd.onPacket(other.address, Packets.signed(prefix, Discovery.NEW_INTRO_RESPONSE, k, Discovery.introResponse(1, resp)))
                assertTrue(cd.peers().single().proven)
                // malformed ranges: no overflow, no crash, each still answered once
                val queries = listOf("""{"first":2147483600}""", """{"first":-5,"last":-9}""", """{"last":2147483647,"txt_filter":"\"ubuntu\""}""", """{"txt_filter":"\"ubuntu\"","first":2,"last":2}""")
                for (json in queries) cd.onPacket(other.address, Packets.signed(prefix, ContentDiscovery.REMOTE_SELECT, k, select(json)))
                for (bad in listOf("[1]", "")) cd.onPacket(other.address, Packets.signed(prefix, ContentDiscovery.REMOTE_SELECT, k, select(bad)))
                cd.onPacket(other.address, Packets.signed(prefix, ContentDiscovery.HEALTH_REQUEST, k, ByteArray(0)))
                cd.onPacket(other.address, Packets.signed(prefix, ContentDiscovery.HEALTH, k, byteArrayOf(2, 9, 0)))
                val answers = other.receiveAll().filter { Packets.msgId(it) == ContentDiscovery.SELECT_RESPONSE }
                assertEquals(queries.size, answers.size)
            }
        }
    }

    @Test(timeout = 20_000)
    fun bootstrapAtMostEveryThirtySeconds() {
        Probe().use { server ->
            var asked = 0
            val (n, cd) = node(bootstrap = { asked++; listOf(server.address) })
            n.use {
                val t0 = 1_000_000L
                for (i in 0 until 120) cd.step(t0 + i * Community.STEP_MS) // one minute of walk
                assertEquals(2, asked)
            }
        }
    }
}
