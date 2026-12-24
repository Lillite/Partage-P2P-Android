package fr.lillite.partage.ed2k

import org.dkf.jed2k.exception.ErrorCode
import org.dkf.jed2k.exception.JED2KException
import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.client.FileIdentifier
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** RS-45: eMule 0.50's file identifier (CFileIdentifierBase::WriteIdentifier / CFileIdentifierSA::ReadIdentifier). */
class FileIdentifierTest {
    private val md4 = Hash.fromString("0123456789ABCDEF0123456789ABCDEF")
    private val aich = ByteArray(20) { (0xA0 + it).toByte() }

    private fun bytesOf(id: FileIdentifier): ByteArray {
        val b = ByteBuffer.allocate(id.bytesCount()).order(ByteOrder.LITTLE_ENDIAN)
        id.put(b)
        assertEquals("bytesCount exact", 0, b.remaining())
        return b.array()
    }

    private fun read(bytes: ByteArray): FileIdentifier = FileIdentifier().apply { get(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)) }

    /** Hand-built from eMule's layout: desc, MD4, uint64 LE size, [AICH]. */
    private fun golden(desc: Int, size: Long, root: ByteArray?): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(desc)
        out.write(md4.getValue())
        for (i in 0 until 8) out.write(((size ushr (8 * i)) and 0xFF).toInt())
        root?.let { out.write(it) }
        return out.toByteArray()
    }

    @Test fun md4AndSizeIs25BytesLikeEmule() {
        val b = bytesOf(FileIdentifier(md4, 300_000, null))
        assertEquals(25, b.size)
        assertArrayEquals(golden(0x03, 300_000, null), b)
    }

    @Test fun withAichRootIs45BytesLikeEmule() {
        val b = bytesOf(FileIdentifier(md4, 300_000, aich))
        assertEquals(45, b.size)
        assertArrayEquals(golden(0x07, 300_000, aich), b)
        val back = read(b)
        assertEquals(md4, back.md4)
        assertEquals(300_000L, back.size)
        assertArrayEquals(aich, back.aich)
    }

    @Test fun sizeAbove4GiBIsReadBackLittleEndian() {
        val size = 0x1_0000_0001L
        val b = bytesOf(FileIdentifier(md4, size, null))
        // 01 00 00 00 01 00 00 00 after the hash
        assertArrayEquals(byteArrayOf(1, 0, 0, 0, 1, 0, 0, 0), b.copyOfRange(17, 25))
        assertEquals(size, read(b).size)
    }

    @Test fun unknownMandatoryOptionIsRejected() {
        for (bit in listOf(0x08, 0x10)) {
            try {
                read(golden(0x03 or bit, 10, null))
                fail("option obligatoire $bit acceptée")
            } catch (e: JED2KException) {
                assertEquals(ErrorCode.WRONG_FILE_IDENTIFIER, e.errorCode)
            }
        }
    }

    @Test fun missingMd4IsRejected() {
        try {
            read(byteArrayOf(0x02) + ByteArray(8))
            fail("identifiant sans MD4 accepté")
        } catch (e: JED2KException) {
            assertEquals(ErrorCode.WRONG_FILE_IDENTIFIER, e.errorCode)
        }
    }

    @Test fun negativeSizeIsRejected() {
        try {
            read(golden(0x03, -1L, null))
            fail("taille au-delà de 2^63 acceptée")
        } catch (e: JED2KException) {
            assertEquals(ErrorCode.WRONG_FILE_IDENTIFIER, e.errorCode)
        }
    }

    @Test fun optionalOptionsAreAccepted() {
        val id = read(golden(0xE3, 1234, null))
        assertEquals(1234L, id.size)
        assertNull(id.aich)
    }

    @Test fun missingSizeIsOnlyAbsent() {
        val id = read(byteArrayOf(0x01) + md4.getValue())
        assertEquals(0L, id.size)
        assertTrue(id.matchesRelaxed(md4, 999, null))
    }

    @Test fun relaxedComparisonLikeEmule() {
        val id = FileIdentifier(md4, 1000, aich)
        assertTrue(id.matchesRelaxed(md4, 1000, aich))
        assertTrue("taille absente d'un côté", id.matchesRelaxed(md4, 0, aich))
        assertTrue("AICH absent d'un côté", id.matchesRelaxed(md4, 1000, null))
        assertTrue("AICH absent de l'autre", FileIdentifier(md4, 1000, null).matchesRelaxed(md4, 1000, aich))
        assertFalse("autre taille", id.matchesRelaxed(md4, 1001, aich))
        assertFalse("autre AICH", id.matchesRelaxed(md4, 1000, ByteArray(20)))
        assertFalse("autre MD4", id.matchesRelaxed(Hash.TERMINAL, 1000, aich))
    }

    @Test fun truncatedIdentifierFails() {
        try {
            read(golden(0x07, 10, aich).copyOf(30))
            fail("identifiant coupé accepté")
        } catch (e: JED2KException) {
            assertEquals(ErrorCode.BUFFER_UNDERFLOW_EXCEPTION, e.errorCode)
        }
    }
}
