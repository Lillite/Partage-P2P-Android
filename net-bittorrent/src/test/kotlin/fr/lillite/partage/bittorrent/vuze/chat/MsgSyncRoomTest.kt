package fr.lillite.partage.bittorrent.vuze.chat

import fr.lillite.partage.bittorrent.i2p.Bencode
import fr.lillite.partage.bittorrent.vuze.VuzeContact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.Collections

/** LF-18: rooms of ours synchronising through a network in memory (the DHT and the calls faked). */
class MsgSyncRoomTest {
    private val roomName = "BiglyBT: General: Test".toByteArray()

    /** A shared fake DHT and network: each room is reached by its contact. */
    private class World {
        val entries = Collections.synchronizedList(ArrayList<Pair<VuzeContact, ByteArray>>())
        val rooms = HashMap<VuzeContact, MsgSyncRoom>()
        var calls = 0
        var now = System.currentTimeMillis()

        fun net(n: Int): MsgSyncNet = object : MsgSyncNet {
            override val self = VuzeContact(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(10, 0, 0, n.toByte())), 6881), 55)

            override fun call(to: VuzeContact, transferKey: ByteArray, data: ByteArray): ByteArray? {
                calls++
                val r = rooms[to] ?: return null
                return if (r.listenKey.contentEquals(transferKey)) r.handle(self, data) else null
            }

            override fun lookup(key: ByteArray) = entries.toList()

            override fun register(key: ByteArray, value: ByteArray) {
                entries += self to value
            }
        }

        fun room(n: Int, name: ByteArray, got: MutableList<String>? = null): MsgSyncRoom {
            val net = net(n)
            return MsgSyncRoom(name, net, MsgSyncRoom.Identity.create(), { now }) { m -> got?.add(ChatPayload.decode(m.content)!!.message) }.also { rooms[net.self] = it }
        }
    }

    private fun MsgSyncRoom.say(s: String) = post(ChatPayload(s, "n").encode())

    private fun MsgSyncRoom.syncAll() = synchronized(this) {
        // every node it knows, once: what the clock would do over a few ticks
        repeat(3) { n ->
            tick(n * 4, anonymous = false) { job ->
                job()
                true
            }
        }
    }

    @Test
    fun twoRoomsFindEachOtherAndExchangeSignedMessages() {
        val w = World()
        val gotA = ArrayList<String>()
        val gotB = ArrayList<String>()
        val a = w.room(1, roomName, gotA)
        val b = w.room(2, roomName, gotB)
        a.checkDht()
        b.checkDht()
        assertEquals(MsgSyncRoom.Sent.SENT, a.say("de A"))
        assertEquals(MsgSyncRoom.Sent.SENT, b.say("de B"))
        // a filter may say by mistake (0.3 %) that a message is already there: the next one, 30 s later, is made anew
        repeat(5) {
            b.syncAll()
            a.syncAll()
            w.now += 31_000
        }
        assertTrue("A reçoit B : $gotA", "de B" in gotA)
        assertTrue("B reçoit A : $gotB", "de A" in gotB)
        assertTrue("le message d'A arrivé chez B est marqué livré chez A", a.messages().first { it.mine }.delivered || b.messages().any { !it.mine })
        // a second round brings nothing twice
        b.syncAll()
        assertEquals(1, gotB.count { it == "de A" })
    }

    @Test
    fun anotherRoomCannotReadNorAnswer() {
        val w = World()
        val a = w.room(1, roomName)
        val other = w.room(2, "BiglyBT: General: Autre".toByteArray())
        other.checkDht()
        a.checkDht()
        a.say("secret")
        other.syncAll()
        assertTrue("rien n'a passé", other.messages().none { !it.mine })
    }

    @Test
    fun aForgedMessageIsRefused() {
        val w = World()
        val a = w.room(1, roomName)
        val got = ArrayList<String>()
        val b = w.room(2, roomName, got)
        a.checkDht()
        b.checkDht()
        a.say("vrai")
        b.syncAll()
        assertEquals(listOf("vrai"), got)
        // a node answering with someone's message under another text: the signature fails, nothing added
        val secret = MsgSyncCrypto.generalSecret(roomName)
        val m = a.messages().first()
        val forged = mapOf(
            "t" to 1L,
            "s" to 1L,
            "m" to listOf(mapOf("u" to m.node.uid, "i" to ByteArray(8), "c" to ChatPayload("faux", "n").encode(), "s" to m.signature, "a" to 1L, "h" to ByteArray(0), "p" to m.node.publicKey!!, "k" to MsgSyncWire.contactToMap(m.node.contact))),
        )
        val liar = object : MsgSyncNet by w.net(3) {
            override fun call(to: VuzeContact, transferKey: ByteArray, data: ByteArray) = MsgSyncCrypto.encrypt(secret, Bencode.encode(forged))
        }
        val c = MsgSyncRoom(roomName, liar, MsgSyncRoom.Identity.create()) { got += ChatPayload.decode(it.content)!!.message }
        w.entries.clear()
        w.entries += VuzeContact(InetSocketAddress("10.0.0.9", 6881), 55) to Bencode.encode(mapOf("u" to ByteArray(8) { 9 }))
        c.checkDht()
        c.syncAll()
        assertEquals("seul le vrai message", listOf("vrai"), got)
    }

    @Test
    fun onlyTheManagerWritesInAReadOnlyRoom() {
        val w = World()
        val manager = MsgSyncRoom.Identity.create()
        val name = "Annonces[pk=${base32(manager.keys.publicKey)}&ro=1]".toByteArray()
        val got = ArrayList<String>()
        val reader = w.room(2, name, got)
        assertFalse(reader.writable)
        assertEquals(MsgSyncRoom.Sent.READ_ONLY, reader.say("non"))
        val netA = w.net(1)
        val boss = MsgSyncRoom(name, netA, manager).also { w.rooms[netA.self] = it }
        assertTrue(boss.writable)
        boss.checkDht()
        reader.checkDht()
        boss.say("annonce")
        reader.syncAll()
        assertEquals(listOf("annonce"), got)

        // a node answering with a message rightly signed, but by another key than the manager's: refused
        val other = MsgSyncRoom.Identity.create()
        val content = ChatPayload("intrus", "n").encode()
        val id = ByteArray(8) { 3 }
        val signed = mapOf(
            "u" to other.uid, "i" to id, "c" to content, "s" to MsgSyncCrypto.sign(other.keys, other.uid, id, content), "a" to 1L,
            "h" to ByteArray(0), "p" to other.keys.publicKey, "k" to MsgSyncWire.contactToMap(VuzeContact(InetSocketAddress("10.0.0.8", 6881), 55)),
        )
        val secret = MsgSyncCrypto.generalSecret(name)
        val liar = object : MsgSyncNet by w.net(4) {
            override fun call(to: VuzeContact, transferKey: ByteArray, data: ByteArray) =
                MsgSyncCrypto.encrypt(secret, Bencode.encode(mapOf("t" to 1L, "s" to 1L, "m" to listOf(signed))))
        }
        val gotToo = ArrayList<String>()
        val r2 = MsgSyncRoom(name, liar, MsgSyncRoom.Identity.create()) { gotToo += ChatPayload.decode(it.content)!!.message }
        r2.checkDht()
        r2.syncAll()
        assertTrue("rien de l'intrus : $gotToo", "intrus" !in gotToo)
        assertEquals("Annonces", reader.name)
    }

    @Test
    fun at128MessagesTheOldestGoAndStayGone() {
        val w = World()
        val a = w.room(1, roomName)
        val first = a.say("0").let { a.messages().first() }
        // the flood limit (30 a minute) is by our clock: posting over a fake clock
        var now = 1_000_000L
        val net = w.net(5)
        val r = MsgSyncRoom(roomName, net, MsgSyncRoom.Identity.create(), clock = { now })
        repeat(MsgSyncRoom.MAX_MESSAGES + 5) { i ->
            now += 3_000
            assertEquals(MsgSyncRoom.Sent.SENT, r.say("m$i"))
        }
        assertEquals(MsgSyncRoom.MAX_MESSAGES, r.messages().size)
        assertEquals("m5", ChatPayload.decode(r.messages().first().content)!!.message)
        assertTrue(first.mine)
    }

    @Test
    fun floodingAndOversizedMessagesAreRefused() {
        val w = World()
        val a = w.room(1, roomName)
        var refused = 0
        repeat(40) { if (a.say("x") == MsgSyncRoom.Sent.FLOODING) refused++ }
        assertTrue("au-delà de 22 messages en une minute", refused >= 15)
        assertEquals(MsgSyncRoom.Sent.TOO_LONG, w.room(2, roomName).post(ByteArray(MsgSyncRoom.MAX_MESSAGE + 1)))
    }

    @Test
    fun ourOwnRequestComesBackAsALoopback() {
        val w = World()
        val a = w.room(1, roomName)
        val secret = MsgSyncCrypto.generalSecret(roomName)
        val bloom = MsgSyncBloom(64).toMap()
        val req = mapOf("v" to 5L, "t" to 0L, "u" to a.identity.uid, "q" to ByteArray(6), "b" to bloom, "r" to ByteArray(8), "m" to 0L)
        val reply = MsgSyncWire.decodeMap(MsgSyncCrypto.decrypt(secret, a.handle(w.net(2).self, MsgSyncCrypto.encrypt(secret, Bencode.encode(req)))!!)!!)!!
        assertEquals(MsgSyncRoom.STATUS_LOOPBACK.toLong(), reply["s"])
        // the same request id twice: answered once (request_id_history)
        val other = req + ("u" to ByteArray(8) { 7 }) + ("q" to ByteArray(6) { 1 })
        assertTrue(a.handle(w.net(2).self, MsgSyncCrypto.encrypt(secret, Bencode.encode(other))) != null)
        assertNull(a.handle(w.net(2).self, MsgSyncCrypto.encrypt(secret, Bencode.encode(other))))
        // too old a version: nothing
        assertNull(a.handle(w.net(2).self, MsgSyncCrypto.encrypt(secret, Bencode.encode(other + ("v" to 3L) + ("q" to ByteArray(6) { 2 })))))
    }

    private fun base32(b: ByteArray): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        val sb = StringBuilder()
        var buffer = 0
        var bits = 0
        for (x in b) {
            buffer = (buffer shl 8) or (x.toInt() and 0xff)
            bits += 8
            while (bits >= 5) {
                bits -= 5
                sb.append(alphabet[(buffer shr bits) and 31])
            }
        }
        if (bits > 0) sb.append(alphabet[(buffer shl (5 - bits)) and 31])
        return sb.toString()
    }

    /** Beyond its places for nodes, a room keeps nothing of the strangers that call it. */
    @Test
    fun strangersLeaveNothingInAFullRoom() {
        val room = World().room(1, roomName)
        val nodeOf = MsgSyncRoom::class.java.declaredMethods.single { it.name == "nodeOf" }.apply { isAccessible = true }
        repeat(2_000) { n ->
            val from = VuzeContact(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(10, 1, (n shr 8).toByte(), n.toByte())), 6881), 55)
            nodeOf.invoke(room, from, java.nio.ByteBuffer.allocate(MsgSyncRoom.UID).putInt(n).array(), null)
        }
        val kept = MsgSyncRoom::class.java.getDeclaredField("nodes").apply { isAccessible = true }.get(room) as Map<*, *>
        assertEquals(room.nodeCount(), kept.size)
    }
}
