package fr.lillite.partage.bittorrent.vuze.i2p

import fr.lillite.partage.bittorrent.i2p.Bencode
import fr.lillite.partage.bittorrent.i2p.I2pAddr
import fr.lillite.partage.bittorrent.i2p.I2pDht
import fr.lillite.partage.bittorrent.vuze.VuzeAnswer
import fr.lillite.partage.bittorrent.vuze.VuzeAsk
import fr.lillite.partage.bittorrent.vuze.VuzeContact
import fr.lillite.partage.bittorrent.vuze.VuzeDht
import fr.lillite.partage.bittorrent.vuze.VuzeTransfer
import fr.lillite.partage.bittorrent.vuze.chat.MsgSyncWire
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/** LF-19: our node of BiglyBT's anonymous Vuze DHT, over an I2P in memory. */
class VuzeI2pNodeTest {
    private val net = I2pNet()
    private val nodes = ArrayList<VuzeI2pNode>()

    private fun node() = net.node().also { nodes += it }

    private fun full() = net.Full().also { net.add(it) }

    @After
    fun stop() = nodes.forEach { it.close() }

    @Test
    fun aRequestTravelsAsAzRequestAndItsTokenComesBack() {
        val n = node()
        val f = full()
        val r = n.ask(f.contact, VuzeAsk.Ping).get(5, TimeUnit.SECONDS)
        assertTrue(r?.answer is VuzeAnswer.Ping)
        val q = net.sent.first()
        assertEquals("azrequest", (q["q"] as ByteArray).decodeToString())
        assertEquals(8, (q["t"] as ByteArray).size)
        @Suppress("UNCHECKED_CAST")
        val a = q["a"] as Map<String, Any>
        assertEquals("AZ4", (a["_v"] as ByteArray).decodeToString())
        assertArrayEquals(n.nid, a["id"] as ByteArray)
        @Suppress("UNCHECKED_CAST")
        val p = a["p"] as Map<String, Any>
        assertEquals(VuzeAz.PING.toLong(), p["_m"])
        assertEquals("nous dormons, comme le client de chat de BiglyBT", VuzeAz.FLAG_SLEEPING.toLong(), p["_f"])
        assertTrue("l'heure dite reste à ±2 min de la nôtre", kotlin.math.abs((p["_t"] as Long) - System.currentTimeMillis()) <= 2 * 60_000 + 5_000)
        assertFalse("une requête ordinaire ne réveille personne", q.containsKey("z"))
        // the node answered: it is in our table, and its token goes back with the next request
        assertEquals(1, n.table.size())
        n.ask(f.contact, VuzeAsk.Ping).get(5, TimeUnit.SECONDS)
        assertNull(f.tokensSeen[0])
        assertArrayEquals(f.token, f.tokensSeen[1])
        assertTrue("notre NID est sûr (destination et port)", I2pDht.Node.valid(n.nid, I2pAddr.hashOf(n.self.i2p!!.dest!!)!!, n.queryPort))
    }

    @Test
    fun anI2psnarkNodeIsNotAVuzeContact() {
        val n = node()
        val f = full().apply { vuze = false }
        assertNull("sans « AZ2 » ou plus, pas de DHT Vuze", n.ask(f.contact, VuzeAsk.Ping).get(5, TimeUnit.SECONDS))
        assertEquals(0, n.table.size())
    }

    @Test
    fun weAnswerNothingButMsgSyncData() {
        val n = node()
        val other = node()
        var got: Pair<VuzeAsk.Data, VuzeContact>? = null
        n.onData = { d, c, _ -> got = d to c }
        // a find_node from a node that thinks we are awake: no reply, nothing done
        val before = net.sent.size
        assertNull(other.ask(n.self, VuzeAsk.FindNode(ByteArray(20))).get(5, TimeUnit.SECONDS))
        assertEquals("une seule requête, aucune réponse", before + 1, net.sent.size)
        // a DATA request marked « z »: taken
        val d = VuzeAsk.Data(2, ByteArray(20) { 1 }, ByteArray(8) { 2 }, 0, 3, 3, byteArrayOf(9, 8, 7))
        assertTrue(other.sendData(n.self, other.newConnection(), d))
        assertTrue(net.sent.last().containsKey("z"))
        assertNotNull(got)
        assertArrayEquals(byteArrayOf(9, 8, 7), got!!.first.data)
        assertEquals(other.self.address, got!!.second.address)
        assertEquals(other.self.i2p, got!!.second.i2p)
    }

    @Test
    fun dataWithoutWakeFlagOrFromAnotherSenderIsIgnored() {
        val n = node()
        val other = node()
        val third = node()
        var got = 0
        n.onData = { _, _, _ -> got++ }
        val d = VuzeAsk.Data(2, ByteArray(20) { 1 }, ByteArray(8) { 2 }, 0, 3, 3, byteArrayOf(9, 8, 7))
        fun packet(nid: ByteArray, wake: Boolean): ByteArray {
            val p = VuzeAz.encode(d).also {
                it["c"] = 1L
                it["_m"] = VuzeAz.DATA.toLong()
            }
            val m = mutableMapOf<String, Any>("y" to "q", "t" to ByteArray(8), "q" to "azrequest", "a" to mapOf("id" to nid, "_v" to "AZ4", "p" to p))
            if (wake) m["z"] = 0L
            return Bencode.encode(m)
        }
        val from = other.self.i2p!!.dest!!
        n.onRepliable(from, VuzeI2pNode.CHAT_PORT, packet(other.nid, wake = false))
        assertEquals("sans « z », un nœud qui dort n'écoute pas", 0, got)
        n.onRepliable(from, VuzeI2pNode.CHAT_PORT, packet(third.nid, wake = true))
        assertEquals("un NID qui n'est pas celui de la destination signée", 0, got)
        n.onRepliable(from, VuzeI2pNode.CHAT_PORT + 7, packet(other.nid, wake = true))
        assertEquals("un port d'envoi qui n'est pas celui du NID", 0, got)
        n.onRepliable(from, VuzeI2pNode.CHAT_PORT, packet(other.nid, wake = true))
        assertEquals("le vrai expéditeur, avec « z »", 1, got)
    }

    @Test
    fun aDhtLookupAndStoreGoThroughAwakeNodes() {
        val n = node()
        val fulls = List(4) { full() }
        // the awake nodes know each other
        fulls.forEach { a -> fulls.filter { it !== a }.forEach { b -> a.table.seen(b.contact, System.currentTimeMillis()) } }
        val dht = VuzeDht(n)
        assertEquals(4, dht.joinContacts(listOf(fulls[0].contact)))
        assertEquals(VuzeAz.FIND_NODE, fulls[0].methods.last { it != VuzeAz.PING })
        val stored = dht.announce("salon".toByteArray(), "valeur".toByteArray(), 0)
        assertTrue("au moins un nœud a gardé la valeur", stored > 0)
        val other = node()
        val dht2 = VuzeDht(other)
        dht2.joinContacts(listOf(fulls[1].contact))
        val e = dht2.entries("salon".toByteArray()).single()
        assertArrayEquals("valeur".toByteArray(), e.bytes)
        assertEquals("l'auteur de la valeur est notre nœud I2P", n.self.i2p, e.originator.i2p)
        assertFalse("un nœud qui dort ne garde rien pour les autres", fulls.any { f -> f.table.all().any { it.i2p == n.self.i2p } })
    }

    @Test
    fun aMsgSyncCallGoesBothWaysBetweenSleepingNodes() {
        val a = node()
        val b = node()
        val ta = VuzeTransfer(a)
        val tb = VuzeTransfer(b)
        val key = ByteArray(20) { 5 }
        tb.register(key, { _, _, data -> data.reversedArray() })
        val big = ByteArray(5_000) { it.toByte() }
        assertArrayEquals(big.reversedArray(), ta.call(b.self, key, big, 10_000))
        ta.close()
        tb.close()
    }

    @Test
    fun theI2pDhtFindNodeFeedsVuzeContacts() {
        val n = node()
        val f = full()
        val others = List(3) { full() }
        others.forEach { f.table.seen(it.contact, System.currentTimeMillis()) }
        val found = n.findNodes(f.contact).get(5, TimeUnit.SECONDS)
        assertEquals(others.map { it.contact.address }.toSet(), found.map { it.address }.toSet())
        assertTrue(found.all { it.version == VuzeAz.VERSION && it.i2p != null })
    }

    @Test
    fun badContactsAreRefused() {
        val f = full()
        val good = VuzeAz.encodeContact(f.contact)
        assertNotNull(VuzeAz.contact(good))
        val wrongPort = good + ("p" to 1234L)
        assertNull("le port ne correspond pas au NID", VuzeAz.contact(wrongPort))
        assertNull("version 1 : avant les messages Vuze", VuzeAz.contact(good + ("v" to 1L)))
        assertNull(VuzeAz.contact(good + ("h" to ByteArray(31))))
    }

    @Test
    fun anI2pContactCrossesMsgSyncWithItsDestination() {
        val n = node()
        val m = MsgSyncWire.contactToMap(n.self)
        assertEquals(setOf("n", "p", "h", "v", "d"), m.keys)
        @Suppress("UNCHECKED_CAST")
        val back = MsgSyncWire.contactOf(Bencode.decode(Bencode.encode(m)) as Map<String, Any>)!!
        assertEquals(n.self, back)
        assertEquals(n.self.i2p!!.dest, back.i2p!!.dest)
        assertEquals("comme BiglyBT écrit une adresse non résolue", "${I2pAddr.b32(I2pAddr.hashOf(n.self.i2p!!.dest!!)!!)}:${n.queryPort}", MsgSyncWire.address(back))
        // a destination that is not the contact's is dropped, the contact kept
        val lying = MsgSyncWire.contactOf(m + ("d" to I2pAddr.decode64(I2pNet.destination())))!!
        assertNull(lying.i2p!!.dest)
    }

    @Test
    fun biglyBtsBootstrapNodeIsWellFormed() {
        val b = VuzeI2pNode.BOOTSTRAP
        assertEquals(52_896, b.address.port)
        assertEquals(20, b.id.size)
        assertTrue(b.address.hostString.endsWith(".b32.i2p"))
        assertTrue(I2pDht.Node.valid(b.id, b.i2p!!.hashBytes, 52_896))
    }
}
