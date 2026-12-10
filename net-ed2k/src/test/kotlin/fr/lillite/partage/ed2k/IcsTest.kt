package fr.lillite.partage.ed2k

import org.dkf.jed2k.PeerConnection
import org.dkf.jed2k.PiecePicker
import org.dkf.jed2k.protocol.BitField
import org.dkf.jed2k.protocol.Hash
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** P-8: Intelligent Chunk Selection as eMuleAI does it (selection, OP_FILEINCSTATUS both ways). */
class IcsTest {
    private fun bits(n: Int, vararg on: Int) = BitField(n).apply { on.forEach { setBit(it) } }

    private fun picker(n: Int, complete: Int) = PiecePicker(n, 50).apply {
        ics = true
        repeat(complete) { addAvailability(null) } // complete sources
    }

    /** Index of the piece the next choice starts. */
    private fun PiecePicker.next(): Int {
        val before = downloadingQueue.map { it.pieceIndex }.toSet()
        assertTrue(chooseNextPiece(null))
        return downloadingQueue.map { it.pieceIndex }.single { it !in before }
    }

    @Test fun releaseModeFinishesRarePartsNobodyStarted() {
        // 3 complete sources: RELEASE (10 or fewer)
        val p = picker(6, 3)
        p.addAvailability(bits(6, 2, 3)) // a partial source has parts 2 and 3 whole
        p.addIncomplete(bits(6, 1)) // another one has started part 1
        // first and last parts first, as eMuleAI
        assertEquals(0, p.next())
        assertEquals(5, p.next())
        // parts 1 and 4 are the rarest (3 sources); 1 is being spread by someone else already
        assertEquals(4, p.next())
        assertEquals(1, p.next())
        assertTrue(p.next() in setOf(2, 3))
    }

    @Test fun spreadModeAvoidsStartedParts() {
        // 20 complete sources: SPREAD (25 or fewer): same size and rarity, fewer started first
        val p = picker(5, 20)
        p.next(); p.next() // first and last
        p.addIncomplete(bits(5, 1, 3)); p.addIncomplete(bits(5, 1))
        assertEquals(2, p.next())
        assertEquals(3, p.next())
        assertEquals(1, p.next())
    }

    @Test fun ties() {
        // SHARE mode: equal middle parts are taken at random, not always the lowest index
        val seen = HashSet<Int>()
        repeat(200) {
            val p = picker(8, 40)
            p.next(); p.next()
            seen += p.next()
        }
        assertTrue(seen.toString(), seen.size >= 4)
    }

    @Test fun sequentialStillWins() {
        val p = picker(6, 3).apply { sequential = true }
        assertEquals(listOf(0, 1, 2), List(3) { p.next() })
    }

    @Test fun startedParts() {
        val p = picker(4, 1)
        assertTrue((0 until 4).none { p.isStarted(it) })
        p.restoreHave(2)
        assertTrue(p.isStarted(2))
        // chosen but no data yet: still a pure gap for others
        val i = p.next()
        assertTrue(!p.isStarted(i))
    }

    @Test fun packetBothWays() {
        val hash = Hash.fromString("0123456789ABCDEF0123456789ABCDEF")
        val started = booleanArrayOf(true, false, false, true, false, false, false, false, true)
        // our file of 9 parts, eMule's count 9 (or 10 for an exact multiple)
        val body = Ed2kUploads.incStatus(hash.getValue(), 9, started)
        assertArrayEquals(hash.getValue() + byteArrayOf(9, 0, 0x09, 0x01), body)
        val bf = PeerConnection.parseIncStatus(body, hash, 9)!!
        assertEquals(listOf(0, 3, 8), (0 until 9).filter { bf.getBit(it) })
        // eMule's extra empty part
        assertEquals(listOf(0, 3, 8), PeerConnection.parseIncStatus(Ed2kUploads.incStatus(hash.getValue(), 10, started), hash, 9)!!.let { b -> (0 until 9).filter { b.getBit(it) } })
        // another file, a wrong count, a short packet: ignored
        assertNull(PeerConnection.parseIncStatus(body, Hash.fromString("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFF"), 9))
        assertNull(PeerConnection.parseIncStatus(body, hash, 20))
        assertNull(PeerConnection.parseIncStatus(body.copyOf(19), hash, 9))
    }
}
