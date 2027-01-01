package fr.lillite.partage.ed2k

import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.PacketHeader
import org.dkf.jed2k.protocol.PacketKey
import org.dkf.jed2k.protocol.client.FileIdentifier
import org.dkf.jed2k.protocol.client.FileRequest
import org.dkf.jed2k.protocol.client.FileStatusAnswer
import org.dkf.jed2k.protocol.client.MultiPacketAnswerExt2
import org.dkf.jed2k.protocol.client.MultiPacketExt2
import org.dkf.jed2k.protocol.client.PacketCombiner
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Deflater

/**
 * RS-45: OP_MULTIPACKET_EXT2 (0xA9) and OP_MULTIPACKETANSWER_EXT2 (0xB0), from bytes laid out
 * as eMule's SendFileRequest and its OP_MULTIPACKET_EXT2 handler write them to us (extended
 * requests version 1, ours).
 */
class MultiPacketExt2Test {
    private val part = Ed2kHasher.PART_SIZE
    private val md4 = Hash.fromString("00112233445566778899AABBCCDDEEFF")

    private fun ident(size: Long, desc: Int = 0x03): ByteArray {
        val b = ByteBuffer.allocate(25).order(ByteOrder.LITTLE_ENDIAN)
        b.put(desc.toByte()).put(md4.getValue()).putLong(size)
        return b.array()
    }

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    private fun parse(b: ByteArray) = MultiPacketExt2().apply { get(ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)) }

    private fun bytesOf(s: org.dkf.jed2k.protocol.Serializable): ByteArray {
        val b = ByteBuffer.allocate(s.bytesCount()).order(ByteOrder.LITTLE_ENDIAN)
        s.put(b)
        assertEquals("bytesCount exact", 0, b.remaining())
        return b.array()
    }

    @Test fun nameStatusAndSourcesAsEmuleSendsThem() {
        // 3 parts: ed2k count 3, bits 101; then OP_SETREQFILEID and OP_REQUESTSOURCES2 v4, options 0
        val m = parse(ident(2 * part + 5) + bytes(0x58, 3, 0, 0x05) + bytes(0x4F) + bytes(0x83, 4, 0, 0))
        assertTrue(m.valid)
        assertEquals(2 * part + 5, m.id.size)
        assertTrue(m.wantName())
        assertEquals(listOf(true, false, true), m.nameRequest.parts.toList())
        assertEquals(md4, Hash(m.nameRequest))
        assertTrue(m.wantStatus)
        assertEquals(4, m.sxVersion)
        assertEquals(-1, m.unknownOpcode)
    }

    @Test fun aRequesterWithNothingSendsCountZero() {
        val m = parse(ident(part + 1) + bytes(0x58, 0, 0) + bytes(0x81))
        assertTrue(m.nameRequest.hasNothing)
        assertNull(m.nameRequest.parts)
        assertFalse(m.wantStatus)
        assertEquals("SX1", 0, m.sxVersion)
    }

    @Test fun exactMultipleOfEightPartsReadsTheWriterBytes() {
        // 8 x PART: eMule's WritePartStatus writes count 9 and ceil(9/8) = 2 bytes; the sub-op after must still be read
        val m = parse(ident(8 * part) + bytes(0x58, 9, 0, 0xFF, 0x00) + bytes(0x4F))
        assertEquals(9, m.nameRequest.parts.size)
        assertEquals(8, m.nameRequest.parts.count { it })
        assertTrue(m.wantStatus)
    }

    @Test fun exactMultipleOfEightPartsFromOurWriterIsReadByOurReader() {
        // 8 x PART: our FileRequest writes count 9 and only ceil(8/8) = 1 byte (as eMule's ProcessExtendedInfo reads)
        val have = BooleanArray(8) { it != 3 }
        val req = FileRequest(md4, 1, have, 9, -1)
        val withSubOps = bytesOf(MultiPacketExt2(FileIdentifier(md4, 8 * part, null), req, true, 4))
        assertArrayEquals(ident(8 * part) + bytes(0x58, 9, 0, 0xF7) + bytes(0x4F) + bytes(0x83, 4, 0, 0), withSubOps)
        val m = parse(withSubOps)
        assertEquals(9, m.nameRequest.parts.size)
        assertEquals(have.toList() + false, m.nameRequest.parts.toList())
        assertTrue("0x4F lu après l'octet unique", m.wantStatus)
        assertEquals(4, m.sxVersion)
        assertEquals(-1, m.unknownOpcode)
        // the bits last in the payload
        val alone = parse(bytesOf(MultiPacketExt2(FileIdentifier(md4, 8 * part, null), req, false, -1)))
        assertEquals(have.toList() + false, alone.nameRequest.parts.toList())
        assertFalse(alone.wantStatus)
        // eMule's longer form, last in the payload, still read
        val emule = parse(ident(8 * part) + bytes(0x58, 9, 0, 0xF7, 0x00))
        assertEquals(have.toList() + false, emule.nameRequest.parts.toList())
        assertEquals(-1, emule.unknownOpcode)
    }

    @Test fun exactMultipleOfEightPartsStatusFromOurWriterIsReadByOurReader() {
        // Ed2kUploads.statusBody for 8 x PART: count 9, ceil(8/8) = 1 byte
        val ours = bytes(9, 0, 0xF7)
        val emule = bytes(9, 0, 0xF7, 0x00)
        fun bits(s: FileStatusAnswer) = (0 until s.bitfield.size()).count { s.bitfield.getBit(it) }
        // standalone OP_FILESTATUS (0x50): no underflow, the same bits either way
        for (body in listOf(ours, emule)) {
            val s = FileStatusAnswer().apply { get(ByteBuffer.wrap(md4.getValue() + body).order(ByteOrder.LITTLE_ENDIAN)) }
            assertEquals(9, s.bitfield.size())
            // 0xF7: every part but the fourth, the first one being the lowest bit
            assertEquals(listOf(3, 8), (0 until 9).filterNot { s.bitfield.getBit(it) })
            assertEquals(7, bits(s))
        }
        // in OP_MULTIPACKETANSWER_EXT2, our writer, then a sub-answer after the short form
        val out = bytesOf(MultiPacketAnswerExt2(FileIdentifier(md4, 8 * part, null), "x", ours))
        val back = MultiPacketAnswerExt2().apply { get(ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)) }
        assertEquals("x", back.name)
        assertEquals(7, bits(back.status))
        val aich = ByteArray(20) { 9 }
        for (body in listOf(ours, emule)) {
            val b = ident(8 * part) + bytes(0x50) + body + bytes(0x9D) + aich
            val a = MultiPacketAnswerExt2().apply { get(ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)) }
            assertEquals(7, bits(a.status))
            assertArrayEquals("0x9D lu après l'état", aich, a.aichAnswer)
            assertEquals(-1, a.unknownOpcode)
        }
    }

    @Test fun anUnknownSubOpStopsCleanly() {
        val m = parse(ident(part + 1) + bytes(0x4F) + bytes(0x77, 0x58, 0, 0))
        assertTrue(m.valid)
        assertTrue(m.wantStatus)
        assertFalse("ce qui suit l'inconnu n'est pas lu", m.wantName())
        assertEquals(0x77, m.unknownOpcode)
    }

    @Test fun aCutSubOpKeepsWhatCameBefore() {
        val m = parse(ident(2 * part + 5) + bytes(0x4F) + bytes(0x83, 4))
        assertTrue(m.wantStatus)
        assertEquals(-1, m.sxVersion)
    }

    @Test fun anUnknownMandatoryOptionMakesItInvalidWithoutThrowing() {
        val m = parse(ident(part + 1, desc = 0x13) + bytes(0x4F))
        assertFalse(m.valid)
        assertFalse(m.wantStatus)
    }

    @Test fun ourRequestIsWhatEmuleReads() {
        // as PeerConnection.requestFile builds it: we have parts 0 and 2 of 3, status wanted, SX2 v4
        val req = FileRequest(md4, 1, booleanArrayOf(true, false, true), 3, -1)
        val b = bytesOf(MultiPacketExt2(FileIdentifier(md4, 2 * part + 5, null), req, true, 4))
        assertArrayEquals(ident(2 * part + 5) + bytes(0x58, 3, 0, 0x05) + bytes(0x4F) + bytes(0x83, 4, 0, 0), b)
        // nothing yet: count 0, no bits; small file: no status, no sources
        val none = bytesOf(MultiPacketExt2(FileIdentifier(md4, 1000, null), FileRequest(md4, 1, null, 1, -1), false, -1))
        assertArrayEquals(ident(1000) + bytes(0x58, 0, 0), none)
    }

    @Test fun answerRoundTrip() {
        val aich = ByteArray(20) { (it + 1).toByte() }
        val status = bytes(3, 0, 0x05)
        val out = bytesOf(MultiPacketAnswerExt2(FileIdentifier(md4, 2 * part + 5, aich), "été.bin", status))
        val name = "été.bin".toByteArray(Charsets.UTF_8)
        val expected = ByteArrayOutputStream().apply {
            write(0x07)
            write(md4.getValue())
            write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(2 * part + 5).array())
            write(aich)
            write(0x59)
            write(name.size)
            write(0)
            write(name)
            write(0x50)
            write(status)
        }.toByteArray()
        assertArrayEquals(expected, out)
        val back = MultiPacketAnswerExt2().apply { get(ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)) }
        assertEquals("été.bin", back.name)
        assertArrayEquals(aich, back.id.aich)
        assertNotNull(back.status)
        assertEquals(md4, back.status.hash)
        assertEquals(3, back.status.bitfield.size())
    }

    @Test fun answerStopsOnAnUnknownSubAnswer() {
        val b = ident(1000) + bytes(0x50, 0, 0) + bytes(0x42, 1, 2, 3)
        val a = MultiPacketAnswerExt2().apply { get(ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)) }
        assertNotNull(a.status)
        assertEquals(0, a.status.bitfield.size())
        assertNull(a.name)
        assertEquals(0x42, a.unknownOpcode)
    }

    @Test fun registeredAsEmulePacketsAlsoWhenCompressed() {
        val c = PacketCombiner()
        val body = ident(2 * part + 5) + bytes(0x58, 0, 0) + bytes(0x4F)
        val plain = c.unpack(PacketHeader().apply { reset(PacketKey(PacketHeader.OP_EMULEPROT, 0xA9.toByte()), body.size + 1) }, ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN))
        assertTrue(plain is MultiPacketExt2)
        // eMule compresses large answers (OP_PACKEDPROT): a 0xB0 must still come out as one
        val answer = ident(1000) + bytes(0x59, 200, 0) + ByteArray(200) { 'a'.code.toByte() }
        val d = Deflater().apply {
            setInput(answer)
            finish()
        }
        val z = ByteArray(answer.size + 64)
        val n = d.deflate(z)
        d.end()
        val packed = c.unpack(
            PacketHeader().apply { reset(PacketKey(PacketHeader.OP_PACKEDPROT, 0xB0.toByte()), n + 1) },
            ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN).put(z, 0, n).flip() as ByteBuffer,
        )
        assertTrue(packed is MultiPacketAnswerExt2)
        assertEquals("a".repeat(200), (packed as MultiPacketAnswerExt2).name)
    }
}
