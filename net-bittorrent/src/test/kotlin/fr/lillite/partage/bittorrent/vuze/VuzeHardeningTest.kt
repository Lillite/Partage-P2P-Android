package fr.lillite.partage.bittorrent.vuze

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress

/** LD-40: what a hostile or broken node cannot do to ours (found by the independent review). */
class VuzeHardeningTest {
    private val closing = ArrayList<AutoCloseable>()

    @After
    fun close() = closing.forEach { it.close() }

    private fun node(last: Int): VuzeNode = VuzeNode(DatagramSocket(InetSocketAddress(InetAddress.getByName("127.0.0.$last"), 0))).also { closing += it }

    private fun value(from: InetSocketAddress, bytes: Int, seed: Int = 0) =
        VuzeValue(1, seed.toLong(), ByteArray(bytes) { (it + seed).toByte() }, VuzeContact(from, VuzeWire.VERSION), 1)

    @Test
    fun aReplyNeverExceedsOnePacket() {
        val many = List(64) { value(InetSocketAddress(InetAddress.getByName("198.51.100.${it + 1}"), 6881), VuzeWire.MAX_VALUE, it) }
        val fit = fittingReply(many)
        assertTrue("quelques valeurs seulement : ${fit.size}", fit.size in 1..3)
        val o = VuzeCodec.encode(VuzeReply(VuzeWire.replyOf(VuzeWire.FIND_VALUE), 1, 2, VuzeReplyHeader(VuzeWire.VERSION, VuzeWire.VENDOR_NONE, 0, 3), VuzeAnswer.FindValue(fit, emptyList())))
        assertTrue("${o.size} octets", o.size <= VuzeWire.MAX_PACKET)
        assertTrue("un paquet trop gros est refusé", runCatching {
            VuzeCodec.encode(VuzeReply(VuzeWire.replyOf(VuzeWire.FIND_VALUE), 1, 2, VuzeReplyHeader(VuzeWire.VERSION, VuzeWire.VENDOR_NONE, 0, 3), VuzeAnswer.FindValue(many, emptyList())))
        }.isFailure)
    }

    @Test
    fun theStoreStaysSmallWhateverOneSenderWrites() {
        val store = VuzeStore()
        val sender = InetAddress.getByName("198.51.100.7")
        repeat(10_000) { i ->
            val key = VuzeIds.key(byteArrayOf((i shr 8).toByte(), i.toByte()))
            store.put(key, value(InetSocketAddress(InetAddress.getByName("203.0.113.${i % 250 + 1}"), 1000 + i), VuzeWire.MAX_VALUE, i), 0, sender)
        }
        assertEquals("un seul expéditeur garde 64 valeurs au plus", VuzeStore.MAX_PER_SENDER, store.size())
        val many = VuzeStore()
        repeat(20_000) { i ->
            val key = VuzeIds.key(byteArrayOf((i shr 8).toByte(), i.toByte()))
            many.put(key, value(InetSocketAddress(InetAddress.getByName("203.0.113.1"), 1000 + i % 60_000), VuzeWire.MAX_VALUE, i), 0, InetAddress.getByAddress(byteArrayOf(10, (i shr 16).toByte(), (i shr 8).toByte(), i.toByte())))
        }
        assertTrue("2 Mio au plus : ${many.bytes()}", many.bytes() <= VuzeStore.MAX_BYTES)
    }

    @Test
    fun ourAddressIsNotRewrittenAtWill() {
        val a = node(70)
        val real = a.external
        val teller = InetSocketAddress(InetAddress.getByName("127.0.0.71"), 9)
        assertFalse("l'adresse du nœud qui parle", a.reported(InetSocketAddress(teller.address, 7000), teller))
        assertFalse("une autre famille", a.reported(InetSocketAddress(InetAddress.getByName("::1"), 7000), teller))
        assertFalse("le port 0", a.reported(InetSocketAddress(InetAddress.getByName("127.0.0.80"), 0), teller))
        assertEquals(real, a.external)
        val first = InetSocketAddress(InetAddress.getByName("127.0.0.80"), 7000)
        assertTrue("la première est prise", a.reported(first, teller))
        val second = InetSocketAddress(InetAddress.getByName("127.0.0.81"), 7000)
        assertFalse("un changement demande deux nœuds et 5 min", a.reported(second, teller))
        assertFalse(a.reported(second, InetSocketAddress(InetAddress.getByName("127.0.0.72"), 9)))
        assertEquals(first, a.external)
    }

    @Test
    fun localAddressesAreNeverAskedOnTheInternet() {
        val n = VuzeNode(DatagramSocket(InetSocketAddress(InetAddress.getByName("0.0.0.0"), 0))).also { closing += it }
        assertFalse(n.reachable(InetSocketAddress(InetAddress.getByName("192.168.1.1"), 6881)))
        assertFalse(n.reachable(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 6881)))
        assertFalse(n.reachable(InetSocketAddress(InetAddress.getByName("10.0.0.1"), 6881)))
        assertFalse(n.reachable(InetSocketAddress(InetAddress.getByName("2001:db8::1"), 6881)))
        assertTrue(n.reachable(InetSocketAddress(InetAddress.getByName("198.51.100.1"), 6881)))
    }

    @Test
    fun aPeerValueNeverMakesUsAskTheDns() {
        val o = VuzeContact(InetSocketAddress(InetAddress.getByName("198.51.100.1"), 6881), VuzeWire.VERSION)
        assertNull(VuzePeers.parse(VuzeValue(1, 0, "piste.invalid:6881".toByteArray(), o, 1)))
        assertNull(VuzePeers.parse(VuzeValue(1, 0, "1.2.3.999:6881".toByteArray(), o, 1)))
        assertEquals(InetSocketAddress(InetAddress.getByName("203.0.113.5"), 6881), VuzePeers.parse(VuzeValue(1, 0, "203.0.113.5:6881".toByteArray(), o, 1))?.address)
    }

    @Test
    fun aReplyInSeveralPacketsIsGathered() {
        val ours = node(90)
        val fake = DatagramSocket(InetSocketAddress(InetAddress.getByName("127.0.0.91"), 0)).also { closing += it }
        val writer = InetSocketAddress(InetAddress.getByName("127.0.0.92"), 7000)
        val t = Thread {
            val buf = ByteArray(VuzeWire.MAX_PACKET * 2)
            val p = DatagramPacket(buf, buf.size)
            fake.receive(p)
            val r = VuzeCodec.decodeRequest(buf, p.length)!!
            val header = VuzeReplyHeader(VuzeWire.VERSION, VuzeWire.VENDOR_NONE, 0, 1)
            for (part in 0 until 3) {
                val vs = List(2) { value(InetSocketAddress(writer.address, 7000 + part * 2 + it), 8, part * 2 + it) }
                val bytes = VuzeCodec.encode(VuzeReply(VuzeWire.replyOf(VuzeWire.FIND_VALUE), r.transactionId, r.connectionId, header, VuzeAnswer.FindValue(vs, emptyList(), more = part < 2)))
                fake.send(DatagramPacket(bytes, bytes.size, p.socketAddress))
            }
        }.apply { start() }
        val reply = ours.ask(fake.localSocketAddress as InetSocketAddress, VuzeAsk.FindValue(VuzeIds.key(ByteArray(20)))).get()
        t.join()
        assertEquals("les trois paquets réunis", 6, (reply?.answer as VuzeAnswer.FindValue).values?.size)
    }

    /** Android Lint: CompletableFuture.orTimeout needs API 31. The node's own timer ends an unanswered ask, and a closed node answers at once. */
    @Test
    fun anUnansweredAskEndsByItsOwnTimer() {
        val ours = node(93)
        val silent = DatagramSocket(InetSocketAddress(InetAddress.getByName("127.0.0.94"), 0)).also { closing += it }
        val to = silent.localSocketAddress as InetSocketAddress
        val start = System.nanoTime()
        val reply = ours.ask(to, VuzeAsk.Ping, timeoutMs = 300).get(10, java.util.concurrent.TimeUnit.SECONDS)
        val ms = (System.nanoTime() - start) / 1_000_000
        assertNull("pas de réponse d'un nœud muet", reply)
        assertTrue("fin par le délai, pas avant ni bien après : $ms ms", ms in 250..5_000)
        ours.close()
        val after = System.nanoTime()
        assertNull(ours.ask(to, VuzeAsk.Ping, timeoutMs = 60_000).get(2, java.util.concurrent.TimeUnit.SECONDS))
        assertTrue("nœud fermé : réponse immédiate", (System.nanoTime() - after) / 1_000_000 < 2_000)
    }
}
