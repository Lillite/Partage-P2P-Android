package fr.lillite.partage.bittorrent.vuze.chat

import fr.lillite.partage.bittorrent.vuze.VuzeDht
import fr.lillite.partage.bittorrent.vuze.VuzeNode
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap

/** LF-18 and LF-20: rooms of two of our nodes on this machine, the way the app runs them. */
class VuzeChatTest {
    private val nodes = ArrayList<VuzeNode>()
    private val chats = ArrayList<VuzeChat>()

    private class Kept : VuzeChat.Identities {
        val map = ConcurrentHashMap<String, ByteArray>()

        override fun load(room: String) = map[room]

        override fun save(room: String, identity: ByteArray) {
            map[room] = identity
        }
    }

    private fun node(): VuzeNode = VuzeNode(DatagramSocket(InetSocketAddress(InetAddress.getByName("127.${nodes.size + 40}.0.1"), 0))).also { nodes += it }

    @After
    fun stop() {
        chats.forEach { it.close() }
        nodes.forEach { it.close() }
    }

    @Test
    fun aRoomOpensEvenWhenItsIdentityCannotBeWritten() {
        val full = object : VuzeChat.Identities {
            override fun load(room: String): ByteArray? = null

            override fun save(room: String, identity: ByteArray): Unit = throw java.io.IOException("No space left on device")
        }
        val c = VuzeChat(VuzeDht(node()), full).also { chats += it }
        assertTrue(c.open("salon"))
        assertTrue(c.isOpen("salon"))
    }

    @Test
    fun aMessageReachesTheOtherNodeOfTheRoom() {
        val seeds = List(3) { node() }
        val a = node()
        val b = node()
        (seeds + a + b).forEach { n -> VuzeDht(n).join(listOf(seeds[0].external)) }
        val ca = VuzeChat(VuzeDht(a), Kept()).also { chats += it }
        val cb = VuzeChat(VuzeDht(b), Kept()).also { chats += it }
        val room = VuzeChat.downloadRoom("Debian 13", ByteArray(20) { it.toByte() })
        assertEquals("Download: Debian 13 {000102030405060708090A0B0C0D0E0F10111213}", room)
        assertTrue(cb.open(room))
        assertEquals(MsgSyncRoom.Sent.SENT, ca.post(room, "alice", "Bonjour, la graine est revenue"))
        val end = System.currentTimeMillis() + WAIT_MS
        while (System.currentTimeMillis() < end && cb.lines(room).isEmpty()) Thread.sleep(200)
        val got = cb.lines(room).singleOrNull()
        assertNotNull("le message est arrivé dans le salon de l'autre nœud", got)
        assertEquals("alice", got!!.nick)
        assertEquals("Bonjour, la graine est revenue", got.text)
        assertFalse(got.mine)
        assertEquals("même auteur des deux côtés", ca.lines(room).single().author, got.author)
        // another room hears nothing of it
        assertTrue(cb.open("BiglyBT: General: Help"))
        assertTrue(cb.lines("BiglyBT: General: Help").isEmpty())
    }

    @Test
    fun eachRoomKeepsItsOwnIdentityAcrossRuns() {
        val kept = Kept()
        val c1 = VuzeChat(VuzeDht(node()), kept).also { chats += it }
        c1.open("salon 1")
        c1.open("salon 2")
        assertEquals(2, kept.map.size)
        val first = VuzeChat.decodeIdentity(kept.map.getValue("salon 1"))!!
        val second = VuzeChat.decodeIdentity(kept.map.getValue("salon 2"))!!
        assertFalse("rien ne relie deux salons", first.uid.contentEquals(second.uid) || first.keys.publicKey.contentEquals(second.keys.publicKey))
        c1.close()
        val c2 = VuzeChat(VuzeDht(node()), kept).also { chats += it }
        c2.post("salon 1", "moi", "encore là")
        assertArrayEquals(first.keys.publicKey, VuzeChat.decodeIdentity(kept.map.getValue("salon 1"))!!.keys.publicKey)
        assertEquals(VuzeChat.authorOf(first.keys.publicKey), c2.lines("salon 1").single().author)
    }

    @Test
    fun badNamesAndIdentitiesAreRefused() {
        val c = VuzeChat(VuzeDht(node()), Kept()).also { chats += it }
        assertFalse(c.open(" "))
        assertFalse(c.open("x".repeat(VuzeChat.MAX_NAME + 1)))
        assertEquals(null, VuzeChat.decodeIdentity("garbage".toByteArray()))
        assertEquals(MsgSyncRoom.Sent.TOO_LONG, c.post("salon", "moi", "x".repeat(MsgSyncRoom.MAX_MESSAGE)))
    }

    @Test
    fun roomsAreNamedAsBiglyBtNamesThem() {
        assertEquals("BiglyBT: Language: fr_FR", VuzeChat.languageRoom(java.util.Locale.FRANCE))
        assertEquals("BiglyBT: Language: de", VuzeChat.languageRoom(java.util.Locale.GERMAN))
        assertEquals("Download: Été {0A0B}", VuzeChat.downloadRoom("Été", byteArrayOf(0x0a, 0x0b)))
    }

    private companion object {
        const val WAIT_MS = 60_000L
    }
}
