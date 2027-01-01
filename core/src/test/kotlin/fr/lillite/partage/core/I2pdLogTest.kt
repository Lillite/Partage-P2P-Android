package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** JR-15: i2pd's journal in the diagnostic, with what names us or our peers always hidden. */
class I2pdLogTest {
    private fun dir(): File = Files.createTempDirectory("i2pd-log").toFile()

    private val b32 = "ukeu3k5oycgaauneqgtnvselmt4yemvoilkln7jpvamvfx7dnkdq.b32.i2p"
    private val ident = "zmzpltxslPX8SMe2fdRj8d5V~GdgbPNtbWKbMjj1lhw="
    private val dest = "A".repeat(387) + "~-AAAA"

    @Test fun ourDestinationsIdentitiesAndAddressesNeverLeave() {
        val lines = listOf(
            "12:34:56@781/warn - SAM: session $b32 created",
            "12:34:57@781/info - NetDb: router $ident is unreachable",
            "12:34:58@781/warn - Destination: $dest published",
            "12:34:59@781/error - SSU2: 203.0.113.7:12345 connection failed",
            "12:35:00@781/error - NTCP2: [2001:db8:85a3::8a2e:370:7334]:4567 refused",
            "12:35:01@781/error - NTCP2: 2001:0db8:0000:0000:0000:ff00:0042:8329 refused",
        )
        val out = lines.map { I2pdLog.mask(it) }
        val all = out.joinToString("\n")
        listOf(b32.substringBefore('.'), ident, dest, "203.0.113.7", "2001:db8", "2001:0db8").forEach { assertFalse(it, all.contains(it)) }
        assertEquals("12:34:56@781/warn - SAM: session [b32].b32.i2p created", out[0])
        assertEquals("12:34:57@781/info - NetDb: router [i2p] is unreachable", out[1])
        assertTrue(out[3], out[3].contains("[IP]:12345 connection failed"))
        // the clock of each line stays readable
        out.forEachIndexed { i, l -> assertTrue(l, l.startsWith(lines[i].substringBefore(" - "))) }
    }

    @Test fun withACleanerTheSameAddressKeepsTheSameStandIn() {
        val cleaner = ReportScrubber()
        val a = I2pdLog.mask("SSU2: 198.51.100.4:9000 timeout", cleaner)
        val b = I2pdLog.mask("SSU2: 198.51.100.4:9000 again", cleaner)
        assertFalse(a.contains("198.51.100.4"))
        assertEquals(a.substringAfter("SSU2: ").substringBefore(' '), b.substringAfter("SSU2: ").substringBefore(' '))
    }

    @Test fun onlyTheEndOfALongJournalIsReadAndNoHalfLine() {
        val f = File(dir(), "i2pd.log")
        f.writeText((1..10_000).joinToString("\n") { "12:00:00@1/warn - ligne numéro $it" } + "\n")
        val tail = I2pdLog.tail(f, maxLines = 100, maxBytes = 4_000)
        assertTrue(tail.size <= 100)
        assertEquals("12:00:00@1/warn - ligne numéro 10000", tail.last())
        assertTrue(tail.all { it.startsWith("12:00:00@1/warn - ligne numéro ") })
        assertEquals(100, I2pdLog.tail(f, maxLines = 100).size)
    }

    @Test fun aMissingJournalGivesNothing() {
        assertEquals(emptyList<String>(), I2pdLog.tail(File(dir(), "absent.log")))
        assertEquals(File(File(File("/data"), "i2pd"), "i2pd.log"), I2pdLog.file(File("/data")))
    }
}
