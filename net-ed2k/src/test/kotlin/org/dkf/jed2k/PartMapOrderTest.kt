package org.dkf.jed2k

import fr.lillite.partage.ed2k.Ed2kUploads
import org.dkf.jed2k.protocol.BitField
import org.dkf.jed2k.protocol.Endpoint
import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.TransferResumeData
import org.dkf.jed2k.protocol.client.FileStatusAnswer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** ED-92, ED-93: which parts a source has, in eMule's bit order on the network; our resume files read back whole. */
class PartMapOrderTest {
    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }
    private fun wrap(b: ByteArray) = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
    private fun BitField.parts() = (0 until size()).filter { getBit(it) }

    @Test fun theFirstPartIsTheLowestBit() {
        // eMule's WritePartStatus: 11 parts, the first, the second and the tenth
        val s = FileStatusAnswer().apply { get(wrap(Hash.EMULE.value + bytes(11, 0, 0x03, 0x02))) }
        assertEquals(listOf(0, 1, 9), s.bitfield.parts())
        val out = ByteBuffer.allocate(s.bytesCount()).order(ByteOrder.LITTLE_ENDIAN).also { s.put(it) }
        assertArrayEquals("écrit comme lu", Hash.EMULE.value + bytes(11, 0, 0x03, 0x02), out.array())
    }

    @Test fun aUdpAnswerTellsTheSameParts() {
        val at = Endpoint(InetSocketAddress("11.13.0.7", 4662))
        val source = Peer(at)
        val entry = QueuedSources.Entry(Hash.EMULE).apply {
            endpoint = at
            udpPort = 4672
            peer = source
        }
        val queued = QueuedSources(null)

        // onRanking wants a live connection: the entry is put in place directly
        @Suppress("UNCHECKED_CAST")
        val entries = QueuedSources::class.java.getDeclaredField("entries").apply { isAccessible = true }.get(queued) as MutableMap<Hash, QueuedSources.Entry>
        entries[Hash.EMULE] = entry
        assertTrue(queued.onUdp(QueuedSources.OP_REASKACK, bytes(3, 0, 0x01, 12, 0), InetSocketAddress("11.13.0.7", 4672)))
        assertEquals(listOf(0), source.parts.parts())
        assertEquals(12, entry.rank)
        // eight whole parts, ours: a rank of 1 or 256 looks like the byte of a ninth part
        for (rank in listOf(1, 12, 256)) {
            val said = Ed2kUploads.reaskAnswer(4, 8 * Constants.PIECE_SIZE, BooleanArray(8) { it == 2 }, rank)
            queued.onUdp(QueuedSources.OP_REASKACK, said, InetSocketAddress("11.13.0.7", 4672))
            assertEquals(listOf(2), source.parts.parts())
            assertEquals(rank, entry.rank)
        }
    }

    /** aMule and eMule refuse a status whose count is not theirs, and with it our answer about their rank. */
    @Test fun ourUdpAnswerHasTheCountEmuleWants() {
        assertArrayEquals(bytes(3, 0, 0x01, 7, 0), Ed2kUploads.reaskAnswer(4, 2 * Constants.PIECE_SIZE, booleanArrayOf(true, false), 7))
        assertArrayEquals(bytes(3, 0, 0x01, 7, 0), Ed2kUploads.reaskAnswer(4, 2 * Constants.PIECE_SIZE + 1, booleanArrayOf(true, false, false), 7))
        assertArrayEquals("complet", bytes(0, 0, 7, 0), Ed2kUploads.reaskAnswer(4, 1, null, 7))
        assertArrayEquals("ancienne version", bytes(7, 0), Ed2kUploads.reaskAnswer(3, 1, null, 7))
    }

    /** eMule always tells the empty last part of an exact size as complete: it is no part. */
    @Test fun theEmptyLastPartIsNotCounted() {
        val told = BitField(3).apply { setBit(2) }
        told.onlyFirst(2)
        assertEquals(0, told.count())
        assertEquals(2, told.size())
        assertEquals("source complète", 0, BitField(0).apply { onlyFirst(2) }.size())
    }

    @Test fun ourUdpQuestionTellsOurParts() {
        fun ping(size: Long, vararg have: Int): ByteArray {
            val pieces = Utils.divCeil(size, Constants.PIECE_SIZE).toInt()
            val picker = PiecePicker(pieces, 1).apply { have.forEach { restoreHave(it) } }
            return QueuedSources.reaskPing(Transfer(AddTransferParams(Hash.EMULE, 0, size, File("x"), false), picker), 4).drop(16).toByteArray()
        }
        assertArrayEquals(bytes(3, 0, 0x01, 0, 0), ping(2 * Constants.PIECE_SIZE + 1, 0))
        // an exact number of parts: eMule counts one more, and refuses another count
        assertArrayEquals(bytes(3, 0, 0x02, 0, 0), ping(2 * Constants.PIECE_SIZE, 1))
    }

    @Test fun aResumeFileIsReadBackWhole() {
        for ((size, part) in (1..33).flatMap { n -> setOf(0, n - 1).map { n to it } }) {
            val saved = TransferResumeData().apply {
                pieces.resize(size)
                pieces.setBit(part)
                peers.add(Endpoint(InetSocketAddress("11.13.0.7", 4662)))
            }
            val b = ByteBuffer.allocate(saved.bytesCount()).order(ByteOrder.LITTLE_ENDIAN).also { saved.put(it) }
            b.flip()
            val back = TransferResumeData().apply { get(b) }
            assertEquals("partie $part sur $size", listOf(part), back.pieces.parts())
            assertEquals("sources après $size parties", 1, back.peers.size)
        }
    }
}
