package org.dkf.jed2k

import org.dkf.jed2k.protocol.BitField
import org.junit.Assert.assertEquals
import org.junit.Test

/** ED-91: the parts of an incomplete source are counted whichever they are; the first of eight used to throw. */
class PartCountTest {
    @Test fun everyPartIsCounted() {
        for (size in listOf(1, 7, 8, 9, 16, 21)) {
            for (part in 0 until size) {
                val parts = BitField(size).apply { setBit(part) }
                assertEquals("partie $part sur $size", 1, parts.count())
            }
            assertEquals("toutes les $size parties", size, BitField(size, true).count())
            assertEquals("aucune des $size parties", 0, BitField(size).count())
        }
    }
}
