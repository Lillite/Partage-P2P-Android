package fr.lillite.partage.bittorrent.vuze

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.random.Random

/** LF-18: calls over DATA packets between two of our nodes on the loopback (DHTTransferHandler's protocol). */
class VuzeTransferTest {
    private val nodes = ArrayList<VuzeNode>()
    private val transfers = ArrayList<VuzeTransfer>()

    private fun node(n: Int): Pair<VuzeNode, VuzeTransfer> {
        val node = VuzeNode(DatagramSocket(InetSocketAddress(InetAddress.getByName("127.$n.0.1"), 0))).also { nodes += it }
        return node to VuzeTransfer(node, resendMs = 2_000).also { transfers += it }
    }

    @After
    fun stop() {
        transfers.forEach { it.close() }
        nodes.forEach { it.close() }
    }

    private val key = ByteArray(20) { 7 }

    @Test
    fun aSmallCallAndALargeOneBothWays() {
        val (_, ta) = node(11)
        val (b, tb) = node(12)
        tb.register(key, { _, _, data -> data.reversedArray() + data })
        val to = VuzeContact(b.external, VuzeWire.VERSION)

        // one packet each way, no acknowledgement
        assertArrayEquals("cba".toByteArray() + "abc".toByteArray(), ta.call(to, key, "abc".toByteArray(), 10_000))

        // 5 000 bytes out (4 pieces, acknowledged), 10 000 back (8 pieces)
        val big = Random(1).nextBytes(5_000)
        val back = ta.call(to, key, big, 20_000)
        assertArrayEquals(big.reversedArray() + big, back)
        assertEquals("plus rien en cours de réception", 0, tb.receiving())
    }

    @Test
    fun noHandlerNoAnswerAndNothingTooBig() {
        val (_, ta) = node(13)
        val (b, _) = node(14)
        val to = VuzeContact(b.external, VuzeWire.VERSION)
        assertNull("clé inconnue de l'autre nœud", ta.call(to, key, "x".toByteArray(), 3_000))
        assertNull("au-delà de 256 Kio, rien ne part", ta.call(to, key, ByteArray(VuzeTransfer.MAX_TRANSFER + 1), 1_000))
    }

    @Test
    fun aReadIsAnsweredInPieces() {
        val (a, ta) = node(15)
        val (b, tb) = node(16)
        val data = Random(2).nextBytes(3_000)
        tb.register(key, { _, _, _ -> null }, { _, _ -> data })
        // what BiglyBT's readTransfer sends: a read request; the pieces come back on the same connection
        val got = java.util.concurrent.ConcurrentHashMap<Int, ByteArray>()
        val connection = a.newConnection()
        a.onData = { d, _, c -> if (c == connection && d.type == VuzeWire.DATA_READ_REPLY) got[d.start] = d.data }
        a.sendData(VuzeContact(b.external, VuzeWire.VERSION), connection, VuzeAsk.Data(VuzeWire.DATA_READ_REQUEST, key, ByteArray(20), 0, 0, 0, ByteArray(0)))
        val end = System.currentTimeMillis() + 5_000
        while (got.values.sumOf { it.size } < data.size && System.currentTimeMillis() < end) Thread.sleep(20)
        assertArrayEquals(data, got.toSortedMap().values.reduce { x, y -> x + y })
        ta.close()
    }

    /** A write under way stops with the transfers: it used to send its pieces again, without a pause, until its time ran out. */
    @Test(timeout = 20_000)
    fun theClosingEndsAWriteUnderWay() {
        val (a, ta) = node(17)
        val silent = VuzeContact(InetSocketAddress(InetAddress.getByName("127.18.0.1"), 9), VuzeWire.VERSION)
        val done = java.util.concurrent.CompletableFuture<ByteArray?>()
        Thread { done.complete(ta.call(silent, key, ByteArray(5_000), 60_000)) }.start()
        Thread.sleep(300)
        ta.close()
        assertNull(done.get(5, java.util.concurrent.TimeUnit.SECONDS))
        val sent = a.sent.get()
        Thread.sleep(300)
        assertEquals("plus rien ne part", sent, a.sent.get())
    }
}
