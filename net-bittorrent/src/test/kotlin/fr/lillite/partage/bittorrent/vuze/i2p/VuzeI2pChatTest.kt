package fr.lillite.partage.bittorrent.vuze.i2p

import fr.lillite.partage.bittorrent.i2p.Bencode
import fr.lillite.partage.bittorrent.i2p.SamPrimarySession
import fr.lillite.partage.bittorrent.vuze.chat.MsgSyncRoom
import fr.lillite.partage.bittorrent.vuze.chat.VuzeChat
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap

/** LF-19: BiglyBT's anonymous rooms on a destination of our own, through a SAM bridge, the way the app runs them. */
class VuzeI2pChatTest {
    private val net = I2pNet()
    private val sam = FakeSam(net)
    private val chats = ArrayList<VuzeI2pChat>()

    private class Kept : VuzeChat.Identities {
        val map = ConcurrentHashMap<String, ByteArray>()

        override fun load(room: String) = map[room]

        override fun save(room: String, identity: ByteArray) {
            map[room] = identity
        }
    }

    /** As [VuzeI2pChat.opener], with the fake bridge's UDP port and one session name per chat of the test. */
    private fun opener(): (String?) -> SamPrimarySession {
        val id = VuzeI2pChat.SESSION_ID + chats.size
        return { key -> SamPrimarySession.open(InetAddress.getLoopbackAddress(), sam.port, sam.udpPort, id, VuzeI2pNode.CHAT_PORT, key) }
    }

    /** A chat whose saved table already holds [seeds] (as after a first run). */
    private fun chat(kept: Kept, seeds: List<I2pNet.Full>): VuzeI2pChat {
        if (kept.map[VuzeI2pChat.STATE_KEY] == null) kept.map[VuzeI2pChat.STATE_KEY] = Bencode.encode(mapOf("c" to seeds.map { VuzeAz.encodeContact(it.contact) }))
        return VuzeI2pChat(kept, log = { println(it) }, opener = opener()).also {
            chats += it
            it.start()
        }
    }

    private fun waitFor(what: String, ms: Long = WAIT_MS, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end && !ok()) Thread.sleep(100)
        assertTrue(what, ok())
    }

    @After
    fun stop() {
        chats.forEach { it.close() }
        sam.close()
        assertEquals("refusé par le pont SAM", emptyList<String>(), sam.errors)
    }

    @Test
    fun aMessageReachesTheOtherNodeOfAnAnonymousRoom() {
        val fulls = List(4) { net.Full().also(net::add) }
        fulls.forEach { a -> fulls.filter { it !== a }.forEach { b -> a.table.seen(b.contact, System.currentTimeMillis()) } }
        val ka = Kept()
        val kb = Kept()
        val a = chat(ka, fulls.take(1))
        val b = chat(kb, fulls.drop(2).take(1))
        waitFor("les deux sessions SAM tournent") { a.chat() != null && b.chat() != null }
        assertEquals(VuzeI2pChat.State.RUNNING, a.status().state)
        waitFor("le nœud connaît la DHT anonyme") { a.status().nodes >= 4 && b.status().nodes >= 4 }
        val room = "BiglyBT: General: Help"
        assertTrue(b.chat()!!.open(room))
        assertTrue(a.chat()!!.anonymous)
        assertEquals(MsgSyncRoom.Sent.SENT, a.chat()!!.post(room, "anonyme", "Bonjour par I2P"))
        waitFor("le message est arrivé par I2P") { b.chat()!!.lines(room).isNotEmpty() }
        val got = b.chat()!!.lines(room).single()
        assertEquals("anonyme", got.nick)
        assertEquals("Bonjour par I2P", got.text)
        assertFalse(got.mine)
        // the session is a destination of its own, with its datagram subsessions on the chat port
        assertTrue(sam.lines.any { it.startsWith("SESSION CREATE STYLE=MASTER ID=ppchat0m DESTINATION=TRANSIENT SIGNATURE_TYPE=7") })
        assertTrue(sam.lines.any { it.startsWith("SESSION ADD STYLE=DATAGRAM ID=ppchat0q FROM_PORT=10100 LISTEN_PORT=10100 HOST=127.0.0.1 ") })
        assertTrue(sam.lines.any { it.startsWith("SESSION ADD STYLE=RAW ID=ppchat0r FROM_PORT=10100 LISTEN_PORT=10101 PROTOCOL=18 LISTEN_PROTOCOL=18 ") })
        // the anonymous room's identity is not the public room's
        assertNotNull(ka.map[VuzeI2pChat.ROOM_PREFIX + room])
        assertNull(ka.map[room])
    }

    @Test
    fun theSameDestinationAndNidComeBackNextRun() {
        val fulls = List(2) { net.Full().also(net::add) }
        val kept = Kept()
        val first = chat(kept, fulls)
        waitFor("la session tourne") { first.chat() != null }
        val dest1 = sam.hashOf("ppchat0")!!
        first.close()
        @Suppress("UNCHECKED_CAST")
        val saved = Bencode.decode(kept.map.getValue(VuzeI2pChat.STATE_KEY)) as Map<String, Any>
        val nid = saved["n"] as ByteArray
        assertTrue("la table est gardée", (saved["c"] as List<*>).isNotEmpty())
        val second = chat(kept, fulls)
        waitFor("la session tourne encore") { second.chat() != null }
        assertArrayEquals("même destination", dest1, sam.hashOf("ppchat1"))
        assertTrue("la clé privée a été redonnée", sam.lines.count { it.startsWith("SESSION CREATE") && "DESTINATION=TRANSIENT" !in it } == 1)
        @Suppress("UNCHECKED_CAST")
        val again = Bencode.decode(kept.map.getValue(VuzeI2pChat.STATE_KEY)) as Map<String, Any>
        assertArrayEquals("même NID", nid, again["n"] as ByteArray)
    }

    @Test
    fun aSessionTheRouterClosesIsOpenedAgain() {
        val fulls = List(2) { net.Full().also(net::add) }
        val c = chat(Kept(), fulls)
        waitFor("la session tourne") { c.chat() != null }
        val dest = sam.hashOf("ppchat0")!!
        // the router restarts: the control socket closes, the session and its destination are gone
        sam.closeSession("ppchat0")
        waitFor("la fermeture est vue (après la jonction en cours)") { c.status().state == VuzeI2pChat.State.FAILED }
        waitFor("une nouvelle session tourne") { c.status().state == VuzeI2pChat.State.RUNNING && c.chat() != null }
        assertArrayEquals("même destination, par la clé gardée", dest, sam.hashOf("ppchat0"))
    }

    @Test
    fun anAnonymousRoomNamedLikeTheStateKeepsBoth() {
        val fulls = List(2) { net.Full().also(net::add) }
        val kept = Kept()
        val c = chat(kept, fulls)
        waitFor("la session tourne") { c.chat() != null }
        // « destination »: the anonymous room's key and the destination's never meet
        assertTrue(c.chat()!!.open("destination"))
        @Suppress("UNCHECKED_CAST")
        val state = Bencode.decode(kept.map.getValue(VuzeI2pChat.STATE_KEY)) as Map<String, Any>
        assertNotNull("la clé de la destination est gardée", state["k"])
        assertNotNull("l'identité du salon est à part", kept.map[VuzeI2pChat.ROOM_PREFIX + "destination"])
        assertFalse(VuzeI2pChat.isAnonymous(VuzeI2pChat.STATE_KEY))
    }

    @Test
    fun aRefusedSessionIsToldAndTriedAgain() {
        sam.close()
        val c = VuzeI2pChat(Kept(), opener = opener()).also {
            chats += it
            it.start()
        }
        waitFor("l'échec est dit", 10_000) { c.status().state == VuzeI2pChat.State.FAILED }
        assertNotNull(c.status().error)
        assertNull(c.chat())
        c.close()
        assertEquals(VuzeI2pChat.State.STOPPED, c.status().state)
    }

    companion object {
        private const val WAIT_MS = 90_000L
    }
}
