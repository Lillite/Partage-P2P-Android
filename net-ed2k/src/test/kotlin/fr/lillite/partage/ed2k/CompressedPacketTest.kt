package fr.lillite.partage.ed2k

import org.dkf.jed2k.protocol.PacketHeader
import org.dkf.jed2k.protocol.PacketKey
import org.dkf.jed2k.protocol.UnknownPacket
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Deflater

/**
 * A packet eMule compresses (protocol 0xD4) reaches the application as the eMule extended packet
 * it is (0xC5), as eMule's Packet::UnPackPacket does: eMule compresses its source exchange
 * answers above 354 bytes, and the source exchange only reads 0xC5 packets.
 */
class CompressedPacketTest {
    private fun packed(opcode: Byte, plain: ByteArray): Pair<PacketHeader, ByteBuffer> {
        val d = Deflater().apply { setInput(plain); finish() }
        val out = ByteArray(plain.size + 64)
        val n = d.deflate(out)
        d.end()
        val b = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN).put(out, 0, n).flip() as ByteBuffer
        val h = PacketHeader().apply { reset(PacketKey(PacketHeader.OP_PACKEDPROT, opcode), n + 1) } // the size counts the opcode
        return h to b
    }

    @Test fun aCompressedSourceAnswerIsAnEmulePacketOnceUnpacked() {
        // OP_ANSWERSOURCES2 (0x84): version, file hash, count, then 30 sources of 6 bytes (> 354 bytes, as eMule compresses)
        val plain = ByteBuffer.allocate(1 + 16 + 2 + 30 * 6).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(4); put(ByteArray(16) { it.toByte() }); putShort(30)
            repeat(30) { putInt(0x0A4D0001 + it); putShort(4662) }
        }.array()
        val (h, b) = packed(0x84.toByte(), plain)
        val p = org.dkf.jed2k.protocol.client.PacketCombiner().unpack(h, b) as UnknownPacket
        assertEquals(PacketHeader.OP_EMULEPROT, p.protocol)
        assertEquals(0x84.toByte(), p.opcode)
        assertArrayEquals(plain, p.payload)
    }

    @Test fun plainPacketsKeepTheirProtocol() {
        val payload = ByteArray(20) { 7 }
        val b = ByteBuffer.wrap(payload.clone()).order(ByteOrder.LITTLE_ENDIAN)
        val h = PacketHeader().apply { reset(PacketKey(PacketHeader.OP_EMULEPROT, 0x7F.toByte()), payload.size + 1) }
        val p = org.dkf.jed2k.protocol.client.PacketCombiner().unpack(h, b) as UnknownPacket
        assertEquals(PacketHeader.OP_EMULEPROT, p.protocol)
        assertArrayEquals(payload, p.payload)
    }

    @Test fun aCompressedKadDatagramIsAKadPacketWithAllItsBytes() {
        val plain = ByteArray(400) { (it * 7).toByte() }
        val d = Deflater().apply { setInput(plain); finish() }
        val out = ByteArray(plain.size + 64)
        val n = d.deflate(out)
        d.end()
        val b = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN).put(out, 0, n).flip() as ByteBuffer
        // as DhtTracker builds it: a Kad header's size is the payload size alone
        val h = org.dkf.jed2k.protocol.kad.KadPacketHeader().apply { reset(PacketKey(0xE5.toByte(), 0x7E), n) }
        val p = org.dkf.jed2k.protocol.kad.PacketCombiner().unpack(h, b) as UnknownPacket
        assertEquals(0xE4.toByte(), p.protocol)
        assertArrayEquals(plain, p.payload)
    }

    @Test fun aServerCompressedPacketIsAnEdonkeyOne() {
        val plain = ByteArray(50) { 3 }
        val (h, b) = packed(0x7D, plain)
        val p = org.dkf.jed2k.protocol.server.PacketCombiner().unpack(h, b) as UnknownPacket
        assertEquals(PacketHeader.OP_EDONKEYPROT, p.protocol)
        assertArrayEquals(plain, p.payload)
    }

    @Test fun aCompressedPacketIsReadWholeWhateverItsOpcode() {
        // 0x46 is OP_SENDINGPART under 0xE3, whose header has a fixed size: a compressed one is read whole
        val (h, _) = packed(0x46, ByteArray(300) { it.toByte() })
        assertEquals(h.sizePacket(), org.dkf.jed2k.protocol.client.PacketCombiner().serviceSize(h))
    }

    @Test fun aPacketThatInflatesBeyondTheLimitIsRefusedNotCut() {
        val (h, b) = packed(0x84.toByte(), ByteArray(100_000)) // zeros: far more than 10 times smaller
        val e = runCatching { org.dkf.jed2k.protocol.client.PacketCombiner().unpack(h, b) }.exceptionOrNull()
        assertTrue(e is org.dkf.jed2k.exception.JED2KException)
    }
}
