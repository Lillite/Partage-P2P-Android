package fr.lillite.partage.ed2k

import org.dkf.jed2k.BlockManager
import org.dkf.jed2k.disk.HeldBlocks
import org.dkf.jed2k.exception.ErrorCode
import org.dkf.jed2k.exception.JED2KException
import org.dkf.jed2k.hash.MD4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.random.Random

/** ED-80: blocks out of order stay in memory only up to a limit; the piece's hash is the same. */
class BlocsHorsOrdreTest {
    private val blocks = List(12) { Random(it).nextBytes(if (it == 11) 77 else 1000) }
    private val hash = MD4().apply { blocks.forEach { update(it) } }.digest()
    private var reads = 0
    private var readable = true
    private val reader = BlockManager.BlockReader { i, into ->
        if (!readable) throw JED2KException(ErrorCode.IO_EXCEPTION)
        reads++
        into.put(blocks[i], 0, into.remaining())
        into.flip()
    }

    private fun buffer(i: Int) = ByteBuffer.allocate(1000).apply {
        put(blocks[i])
        flip()
    }

    @Test fun theHashIsRightWhateverTheOrderAndTheLimit() {
        for ((max, seed) in listOf(0, 1, 3, 100).flatMap { max -> (1..20).map { max to it } }) {
            val held = HeldBlocks(max)
            val m = BlockManager(0, blocks.size, held)
            var free = 0
            for (i in blocks.indices.shuffled(Random(seed))) {
                free += m.registerBlock(i, buffer(i), reader).size
                assertTrue("gardés : ${held.count()} pour $max", held.count() <= max)
                assertEquals("tampons rendus ou gardés", held.count(), m.byteBuffersCount)
            }
            assertEquals("chaque tampon rendu une fois", blocks.size, free)
            assertEquals(0, held.count())
            assertArrayEquals("limite $max, ordre $seed", hash, m.pieceHash().value)
        }
        assertTrue(reads > 0)
    }

    @Test fun aFailedReadIsTriedAgainAtTheEnd() {
        val m = BlockManager(0, blocks.size, HeldBlocks(0))
        for (i in blocks.indices.drop(1)) m.registerBlock(i, buffer(i), reader)
        readable = false
        m.registerBlock(0, buffer(0), reader)
        readable = true
        m.finish(reader)
        assertArrayEquals(hash, m.pieceHash().value)
    }

    @Test fun aDroppedPieceGivesItsPlacesBack() {
        val held = HeldBlocks(4)
        val m = BlockManager(0, blocks.size, held)
        for (i in 1..6) m.registerBlock(i, buffer(i), reader)
        assertEquals(4, held.count())
        assertFalse(held.take())
        m.forget()
        assertEquals(0, held.count())
    }
}
