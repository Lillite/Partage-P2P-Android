package fr.lillite.partage.bittorrent.i2p

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

/** I2P DHT (i2psnark format) between our own nodes on a simulated I2P network. */
class I2pDhtTest {
    private val rnd = SecureRandom()

    /** Delivers datagrams in memory, checking the ports like the router does. */
    private inner class Net {
        val byHash = HashMap<String, Pair<String, I2pDht>>()
        val dropped = ArrayList<String>()

        fun resolve(dest: String): Pair<String, I2pDht>? =
            if (dest.endsWith(".b32.i2p")) byHash.values.firstOrNull { I2pAddr.b32(it.second.myHash) == dest }
            else byHash[I2pAddr.hashOf(dest)!!.hex()]

        fun add(): I2pDht {
            val dest = I2pAddr.encode64(ByteArray(391).also(rnd::nextBytes))
            val port = 7000 + rnd.nextInt(50000)
            lateinit var me: I2pDht
            val link = object : DatagramLink {
                override fun sendRepliable(dest: String, toPort: Int, payload: ByteArray) {
                    val t = resolve(dest) ?: return
                    if (toPort != t.second.queryPort) { dropped += "q:$toPort"; return }
                    t.second.onRepliable(byHash[me.myHash.hex()]!!.first, me.queryPort, payload)
                }
                override fun sendRaw(dest: String, toPort: Int, payload: ByteArray) {
                    val t = resolve(dest) ?: return
                    if (toPort != t.second.queryPort + 1) { dropped += "r:$toPort"; return }
                    t.second.onRaw(payload)
                }
            }
            me = I2pDht(link, dest, port)
            byHash[me.myHash.hex()] = dest to me
            return me
        }
    }

    @Test fun bencodeRoundTrip() {
        val m = mapOf("y" to "q", "t" to byteArrayOf(1, 2), "a" to mapOf("id" to ByteArray(20) { it.toByte() }, "seed" to 1))
        val b = Bencode.encode(m)
        assertEquals("d1:ad2:id20:", String(b, 0, 12, Charsets.ISO_8859_1))
        @Suppress("UNCHECKED_CAST") val back = Bencode.decode(b) as Map<String, Any>
        assertEquals("q", back.str("y"))
        assertEquals(1L, back.dict("a")!!.long("seed"))
        assertArrayEquals(ByteArray(20) { it.toByte() }, back.dict("a")!!.bytes("id"))
    }

    @Test fun nodeIdsAreBoundToHashAndPort() {
        val net = Net()
        val a = net.add()
        assertTrue(I2pDht.Node.valid(a.myNid, a.myHash, a.queryPort))
        assertEquals(a.queryPort, I2pDht.Node.portOf(a.myNid, a.myHash))
        assertFalse(I2pDht.Node.valid(a.myNid, a.myHash, a.queryPort + 1))
        val other = a.myHash.copyOf().also { it[0] = (it[0] + 1).toByte() }
        assertEquals(-1, I2pDht.Node.portOf(a.myNid, other))
    }

    @Test fun b32NamesAreLowercaseBase32() {
        val h = ByteArray(32)
        assertEquals("a".repeat(52) + ".b32.i2p", I2pAddr.b32(h))
    }

    @Test fun peersAnnouncedByOneNodeAreFoundByAnother() = runBlocking {
        val net = Net()
        val all = (0 until 40).map { net.add() }
        // nodes learned from BitTorrent peers: everyone knows the first one
        all.drop(1).forEach { it.addNodeHint(all[0].myHash, all[0].queryPort) }
        // as the service does: towards our own ID, then towards random points
        all.forEach { it.explore(maxWaitMs = 5_000) }
        all.forEach { it.explore(ByteArray(20).also(rnd::nextBytes), maxWaitMs = 5_000) }
        assertTrue("table trop petite : ${all.last().stats()}", all.last().stats().nodes >= I2pDht.K)

        val ih = ByteArray(20).also(rnd::nextBytes)
        val r = all[7].getPeers(ih, announce = true, seed = true)
        assertTrue("annonce acceptée par personne : $r", r.announcedTo > 0)
        all[12].getPeers(ih, announce = true, seed = false)

        val found = all[31].getPeers(ih).peers.map { it.hex() }
        assertTrue("pair 7 introuvable", all[7].myHash.hex() in found)
        assertTrue("pair 12 introuvable", all[12].myHash.hex() in found)
        // noseed leaves the seed out
        val leechers = all[25].getPeers(ih, noSeed = true).peers.map { it.hex() }
        assertTrue(all[12].myHash.hex() in leechers)
        assertFalse(all[7].myHash.hex() in leechers)
        assertTrue("mauvais port utilisé : ${net.dropped}", net.dropped.isEmpty())
    }

    /** IP-3: every info-hash asked of us or announced to us reaches the I2P catalogue. */
    @Test fun hashesAskedOrAnnouncedAreHeard() = runBlocking {
        val net = Net()
        // three nodes: a lookup asks both others, an announce then tells both again
        val all = (0 until 3).map { net.add() }
        all.drop(1).forEach { it.addNodeHint(all[0].myHash, all[0].queryPort) }
        all.forEach { it.explore(maxWaitMs = 5_000) }
        val heard = java.util.Collections.synchronizedList(ArrayList<String>())
        all.forEach { d -> d.onHeard = { ih -> heard += ih.hex() } }
        val asked = ByteArray(20).also(rnd::nextBytes)
        all[1].getPeers(asked)
        val lookups = heard.count { it == asked.hex() }
        assertTrue("empreinte demandée jamais entendue", lookups > 0)
        val announced = ByteArray(20).also(rnd::nextBytes)
        all[1].getPeers(announced, announce = true, seed = true)
        // the announce itself is heard, beyond the lookup before it
        assertTrue("annonce jamais entendue : $heard", heard.count { it == announced.hex() } > lookups)
        // a broken hook never stops the DHT
        all.forEach { d -> d.onHeard = { error("crochet cassé") } }
        assertTrue(all[1].myHash.hex() in all[2].getPeers(announced).peers.map { it.hex() })
    }

    @Test fun forgedAnnouncesAreIgnored() = runBlocking {
        val net = Net()
        val a = net.add(); val b = net.add()
        b.addNodeHint(a.myHash, a.queryPort)
        val ih = ByteArray(20).also(rnd::nextBytes)
        // an announce with a token never given out
        val forged = Bencode.encode(mapOf("y" to "q", "t" to byteArrayOf(9), "q" to "announce_peer",
            "a" to mapOf("id" to b.myNid, "info_hash" to ih, "port" to 6881, "token" to ByteArray(8), "seed" to 1)))
        a.onRaw(forged)
        assertEquals(0, a.stats().storedPeers)
        // a querier whose ID does not match its destination is dropped
        val c = net.add()
        val badId = ByteArray(20).also(rnd::nextBytes)
        val q = Bencode.encode(mapOf("y" to "q", "t" to byteArrayOf(1), "q" to "ping", "a" to mapOf("id" to badId)))
        val before = a.stats().nodes
        a.onRepliable(net.byHash[c.myHash.hex()]!!.first, c.queryPort, q)
        assertEquals(before, a.stats().nodes)
    }

    @Test fun tableSurvivesARestart() {
        val net = Net()
        val all = (0 until 12).map { net.add() }
        all.drop(1).forEach { it.addNodeHint(all[0].myHash, all[0].queryPort) }
        val saved = all[0].export()
        assertEquals(11 * I2pDht.Node.LENGTH, saved.size)
        val fresh = net.add()
        fresh.import(saved)
        assertEquals(11, fresh.stats().nodes)
    }

    /** Nodes that stopped answering leave the table; when nothing at all comes in, our own tunnels are down and all stay. */
    @Test fun aNodeThatStoppedAnsweringLeavesTheTable() {
        var now = 1_000_000L
        val minute = 60_000L
        var reachable = true
        val dests = List(2) { I2pAddr.encode64(ByteArray(391).also(rnd::nextBytes)) }
        lateinit var me: I2pDht
        lateinit var alive: I2pDht
        val toAlive = object : DatagramLink {
            override fun sendRepliable(dest: String, toPort: Int, payload: ByteArray) {
                if (reachable && toPort == alive.queryPort) alive.onRepliable(dests[0], me.queryPort, payload)
            }
            override fun sendRaw(dest: String, toPort: Int, payload: ByteArray) = Unit
        }
        val toMe = object : DatagramLink {
            override fun sendRepliable(dest: String, toPort: Int, payload: ByteArray) = Unit
            override fun sendRaw(dest: String, toPort: Int, payload: ByteArray) = me.onRaw(payload)
        }
        me = I2pDht(toAlive, dests[0], 7001, { now })
        alive = I2pDht(toMe, dests[1], 7002, { now })
        fun known(d: I2pDht) = I2pDht.Node(d.myNid, d.myHash, d.queryPort).compact()
        val dead = I2pDht(toMe, I2pAddr.encode64(ByteArray(391).also(rnd::nextBytes)), 7003, { now })
        me.import(known(alive) + known(dead))
        reachable = false
        repeat(60) { now += minute; me.maintenance() }
        assertEquals("tunnels coupés : rien n'est oublié", 2, me.stats().nodes)
        reachable = true
        repeat(180) { now += minute; me.maintenance() }
        assertEquals("le nœud mort est parti, l'autre reste", 1, me.stats().nodes)
    }
}
