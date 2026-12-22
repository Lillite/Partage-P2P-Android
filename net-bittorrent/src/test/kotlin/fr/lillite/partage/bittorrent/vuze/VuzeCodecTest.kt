package fr.lillite.partage.bittorrent.vuze

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress

/** LD-40: every packet we speak, written then read back, and the header layout byte for byte. */
class VuzeCodecTest {
    private val me = InetSocketAddress(InetAddress.getByName("198.51.100.7"), 7000)
    private val other = VuzeContact(InetSocketAddress(InetAddress.getByName("2001:db8::5"), 6881), 55)
    private val header = VuzeRequestHeader(54, VuzeWire.VENDOR_NONE, 0, 54, me, 0x01020304, 1_700_000_000_000L)

    private fun roundTrip(ask: VuzeAsk): VuzeRequest {
        val bytes = VuzeCodec.encode(VuzeRequest(Long.MIN_VALUE or 42, 7, header, ask))
        assertTrue(VuzeWire.isRequest(bytes, bytes.size))
        return VuzeCodec.decodeRequest(bytes, bytes.size)!!
    }

    @Test
    fun requestHeaderLayout() {
        val b = VuzeCodec.encode(VuzeRequest(Long.MIN_VALUE or 42, 7, header, VuzeAsk.Ping))
        // connection id (8), action (4), transaction (4), version, vendor, network (4), originator version,
        // address (1 + 4 + 2), instance (4), time (8), flags, flags2, then the ping: 0 alternative contacts
        assertEquals(8 + 4 + 4 + 1 + 1 + 4 + 1 + 7 + 4 + 8 + 1 + 1 + 1, b.size)
        assertEquals(0x80.toByte(), b[0])
        assertArrayEquals(byteArrayOf(0, 0, 4, 0), b.copyOfRange(8, 12))
        assertEquals(54.toByte(), b[16])
        assertEquals(0xff.toByte(), b[17])
        assertArrayEquals(byteArrayOf(4, 198.toByte(), 51, 100, 7, 0x1b, 0x58), b.copyOfRange(23, 30))
    }

    @Test
    fun requestsRoundTrip() {
        val r = roundTrip(VuzeAsk.FindNode(ByteArray(20) { 9 }, VuzeWire.NODE_ROUTABLE, 1234))
        assertEquals(VuzeWire.FIND_NODE, r.action)
        assertEquals(7, r.transactionId)
        assertEquals(me, r.header.originator)
        assertEquals(0x01020304, r.header.instanceId)
        assertEquals(1234, (r.ask as VuzeAsk.FindNode).size)
        val fv = roundTrip(VuzeAsk.FindValue(ByteArray(20) { 3 }, 0, 77)).ask as VuzeAsk.FindValue
        assertEquals(77, fv.max)
        val v = VuzeValue(5, 123L, "6881;C".toByteArray(), other, VuzePeers.SEEDING, 0, 0xff)
        val st = roundTrip(VuzeAsk.Store(-5, listOf(ByteArray(20) { 1 }), listOf(listOf(v)))).ask as VuzeAsk.Store
        assertEquals(-5, st.randomId)
        assertEquals("6881;C", String(st.values[0][0].bytes))
        assertEquals(other, st.values[0][0].originator)
        assertEquals(VuzePeers.SEEDING, st.values[0][0].flags)
    }

    @Test
    fun repliesRoundTrip() {
        val h = VuzeReplyHeader(54, VuzeWire.VENDOR_NONE, 0, 99, processingMs = 3)
        fun back(a: VuzeAnswer, action: Int): VuzeReply {
            val b = VuzeCodec.encode(VuzeReply(action, 7, Long.MIN_VALUE or 42, h, a))
            assertFalse(VuzeWire.isRequest(b, b.size))
            return VuzeCodec.decodeReply(b, b.size)
        }
        val fn = back(VuzeAnswer.FindNode(77, listOf(other), 1, 500), 1029).answer as VuzeAnswer.FindNode
        assertEquals(77, fn.randomId)
        assertEquals(listOf(other), fn.contacts)
        val withValues = back(VuzeAnswer.FindValue(listOf(VuzeValue(1, 2, byteArrayOf(1), other, 1)), emptyList(), VuzeWire.DIV_SIZE), 1031).answer as VuzeAnswer.FindValue
        assertEquals(VuzeWire.DIV_SIZE, withValues.diversification)
        assertEquals(1, withValues.values!!.size)
        assertNull((back(VuzeAnswer.FindValue(null, listOf(other)), 1031).answer as VuzeAnswer.FindValue).values)
        assertEquals(me, (back(VuzeAnswer.Error(VuzeWire.ERROR_ADDRESS_WRONG, me), VuzeWire.ERROR).answer as VuzeAnswer.Error).seen)
        assertEquals(VuzeAnswer.Ping, back(VuzeAnswer.Ping, 1025).answer)
        assertEquals(3, back(VuzeAnswer.Ping, 1025).header.processingMs)
    }

    @Test
    fun oldOrUnknownIsRefused() {
        val old = VuzeCodec.encode(VuzeRequest(Long.MIN_VALUE, 1, header.copy(version = 50), VuzeAsk.Ping))
        assertTrue(runCatching { VuzeCodec.decodeRequest(old, old.size) }.isFailure)
        // a key block request (1036) is not served: no reply
        val b = VuzeCodec.encode(VuzeRequest(Long.MIN_VALUE, 1, header, VuzeAsk.Ping))
        b[11] = 0x0c
        assertNull(VuzeCodec.decodeRequest(b, b.size))
    }

    @Test
    fun peerValues() {
        val origin = VuzeContact(InetSocketAddress(InetAddress.getByName("192.0.2.9"), 6890), 55)
        assertEquals("51413;C;51414", String(VuzePeers.encode(51413, 51414, 6890, true)))
        assertEquals("51413", String(VuzePeers.encode(51413, 6890, 6890, false)))
        val p = VuzePeers.parse(VuzeValue(1, 0, "51413;C;51414".toByteArray(), origin, VuzePeers.SEEDING))!!
        assertEquals(InetSocketAddress(InetAddress.getByName("192.0.2.9"), 51413), p.address)
        assertEquals(51414, p.udpPort)
        assertTrue(p.cryptoOnly && p.seed)
        val named = VuzePeers.parse(VuzeValue(1, 0, "203.0.113.4:7000".toByteArray(), origin, VuzePeers.DOWNLOADING))!!
        assertEquals(InetSocketAddress(InetAddress.getByName("203.0.113.4"), 7000), named.address)
        assertEquals(6890, named.udpPort)
        assertNull(VuzePeers.parse(VuzeValue(1, 0, "0".toByteArray(), origin, 1)))
        assertNull(VuzePeers.parse(VuzeValue(1, 0, "abc".toByteArray(), origin, 1)))
    }
}
