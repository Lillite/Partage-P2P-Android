package fr.lillite.partage.core.cast

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** LG-13: CastMessage frames as the receiver writes them (protobuf, fields 1 to 6). */
class CastWireTest {
    @Test
    fun aKnownFrameIsReadAndWrittenTheSame() {
        // protocol_version 0, "sender-0", "receiver-0", the heartbeat namespace, STRING, {"type":"PING"}
        val ns = CastChannel.HEARTBEAT
        val ping = """{"type":"PING"}"""
        val expected = byteArrayOf(0x08, 0x00, 0x12, 8) + "sender-0".toByteArray() + byteArrayOf(0x1A, 10) + "receiver-0".toByteArray() +
            byteArrayOf(0x22, ns.length.toByte()) + ns.toByteArray() + byteArrayOf(0x28, 0x00, 0x32, ping.length.toByte()) + ping.toByteArray()
        val m = CastMessage(CastChannel.SENDER, CastChannel.RECEIVER, ns, ping)
        assertArrayEquals(expected, m.encode())
        assertEquals(m, CastMessage.decode(expected))
    }

    @Test
    fun framesGoThroughAStreamWithTheirLength() {
        val long = "x".repeat(300) + "é"
        val b = java.io.ByteArrayOutputStream()
        CastMessage.write(b, CastMessage("a", "b", "urn:x", long))
        val bytes = b.toByteArray()
        assertEquals(bytes.size - 4, java.nio.ByteBuffer.wrap(bytes, 0, 4).int)
        assertEquals(long, CastMessage.read(java.io.DataInputStream(bytes.inputStream())).payload)
    }

    @Test
    fun anOversizedFrameIsRefusedBeforeReading() {
        val b = java.nio.ByteBuffer.allocate(4).putInt(CastMessage.MAX_BYTES + 1).array()
        val e = runCatching { CastMessage.read(java.io.DataInputStream(b.inputStream())) }.exceptionOrNull()
        assertTrue(e is java.io.IOException)
    }
}
