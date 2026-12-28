package fr.lillite.partage.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** LG-10: the video kept ahead follows the memory really free. */
class PlayerMemoryTest {
    private val mib = 1024L * 1024
    private val heap = 256 * mib

    @Test fun anEmptyHeapGivesTheWholeBuffer() {
        assertEquals(64 * mib, PlayerMemory.budget(held = 0, free = 230 * mib, maxHeap = heap))
        assertEquals(150 * mib, PlayerMemory.budget(held = 0, free = 1000 * mib, maxHeap = 1024 * mib))
    }

    @Test fun aFullHeapKeepsOnlyTheFloor() {
        assertEquals(PlayerMemory.FLOOR, PlayerMemory.budget(held = 0, free = 3 * mib, maxHeap = heap))
    }

    @Test fun theBufferNeverEatsTheReserve() {
        // 60 MiB free, 32 kept for the app: 28 for the video, however much of it is already loaded
        assertEquals(28 * mib, PlayerMemory.budget(held = 0, free = 60 * mib, maxHeap = heap))
        assertEquals(28 * mib, PlayerMemory.budget(held = 20 * mib, free = 40 * mib, maxHeap = heap))
        // the app takes 15 MiB more: the video gives them back
        assertEquals(13 * mib, PlayerMemory.budget(held = 20 * mib, free = 25 * mib, maxHeap = heap))
    }

    @Test fun tightWhenTheWholeBufferDoesNotFit() {
        assertTrue(PlayerMemory.tight(free = 95 * mib, maxHeap = heap))
        assertFalse(PlayerMemory.tight(free = 96 * mib, maxHeap = heap))
    }
}
