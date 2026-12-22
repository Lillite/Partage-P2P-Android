package fr.lillite.partage.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** CX-61: a new port is never drawn where the phone, BitTorrent's defaults or a service would get in the way. */

class PortDrawTest {
    private val dynamic = 32768..60999

    @Test
    fun cx61DrawsNeverLandInAvoidedRanges() {
        val random = java.util.Random(61)
        repeat(10_000) {
            val p = PortDraw.draw(1024..65535, random = random, free = { true }, dynamic = dynamic)
            assertTrue("port $p in the dynamic range", p !in dynamic)
            assertTrue("port $p in BitTorrent's default range", p !in 6881..6999)
            assertTrue("port $p reserved", p !in PortDraw.RESERVED)
            assertTrue(p >= 1024)
        }
    }

    @Test
    fun cx61TakenAndBusyPortsAreSkipped() {
        val random = java.util.Random(7)
        val taken = (10_000..10_049).toSet()
        repeat(2_000) {
            val p = PortDraw.draw(10_000..10_099, taken, random, free = { it % 2 == 0 }, dynamic = dynamic)
            assertTrue("port $p", p !in taken && p % 2 == 0)
        }
    }

    @Test
    fun cx61SecondPortIsCheckedToo() {
        // eMule's UDP port is its TCP port + 10: both must stay out of the dynamic range
        val random = java.util.Random(3)
        repeat(2_000) {
            val p = PortDraw.draw(32_700..32_767, random = random, free = { true }, dynamic = dynamic, alsoAllowed = { PortDraw.allowed(it + 10, dynamic) })
            assertTrue("port $p + 10", p + 10 !in dynamic)
        }
    }

    @Test
    fun cx61RangeWithNoAllowedPortStillGivesAFreeOne() {
        // the whole range is dynamic: a free port of the range all the same, never one outside it
        repeat(200) {
            val p = PortDraw.draw(40_000..40_010, taken = setOf(40_000), free = { it != 40_001 }, dynamic = dynamic)
            assertTrue("port $p", p in 40_002..40_010)
        }
        // not always the same one
        val many = (1..200).map { PortDraw.draw(40_000..40_010, random = java.util.Random(it.toLong()), free = { true }, dynamic = dynamic) }.toSet()
        assertTrue("$many", many.size > 1)
    }

    @Test
    fun cx61DynamicRangeIsReadFromTheKernel() {
        val f = java.nio.file.Files.createTempFile("range", ".txt").toFile()
        try {
            f.writeText("40000\t50000\n")
            assertEquals(40_000..50_000, PortDraw.dynamicRange(f))
            f.writeText("garbage")
            assertEquals(PortDraw.DEFAULT_DYNAMIC, PortDraw.dynamicRange(f))
            f.writeText("50000 40000")
            assertEquals(PortDraw.DEFAULT_DYNAMIC, PortDraw.dynamicRange(f))
        } finally {
            f.delete()
        }
        assertEquals(PortDraw.DEFAULT_DYNAMIC, PortDraw.dynamicRange(File("/nonexistent/range")))
    }

    @Test
    fun cx61AllowedListsEveryAvoidedPort() {
        for (p in listOf(80, 1023, 1900, 4444, 5351, 5353, 6771, 6881, 6999, 7070, 7654, 7656, 32768, 60999)) {
            assertFalse("port $p", PortDraw.allowed(p, dynamic))
        }
        for (p in listOf(1024, 6880, 7000, 10_000, 32767, 61000, 65535)) assertTrue("port $p", PortDraw.allowed(p, dynamic))
    }
}
