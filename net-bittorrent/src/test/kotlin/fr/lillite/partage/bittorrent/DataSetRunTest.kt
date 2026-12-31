package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.index.DataSetArchive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.GZIPOutputStream

/** RS-94, RS-95: what one import tells the user when it cannot read everything. */
class DataSetRunTest {
    private fun h(n: Int) = "%040x".format(n)

    private fun scratch() = File.createTempFile("rs94", ".db").also { it.deleteOnExit() }

    @Test fun rs94AFileCutShortStopsWithItsReason() {
        val csv = buildString {
            appendLine("infohash;name;size_bytes")
            for (i in 50 until 3050) appendLine("${h(i)};Fichier $i;1000")
        }
        val gz = java.io.ByteArrayOutputStream().also { b -> GZIPOutputStream(b).use { it.write(csv.toByteArray()) } }.toByteArray()
        val run = DataSetRun(scratch())
        val read = run.rows(gz.copyOf(gz.size / 2).inputStream()).count()
        assertTrue("le début est lu", read > 0)
        val failed = runCatching { run.requireSomethingRead(read) }.exceptionOrNull()!!
        assertTrue(failed.message!!, failed.message!!.startsWith("Import interrompu après $read torrents"))
    }

    @Test fun rs95ARefusedOrUnknownFileGivesItsOwnReason() {
        // a 7z archive (zstd is read since RS-98)
        val sevenZ = DataSetRun(scratch())
        assertEquals(0, sevenZ.rows(byteArrayOf('7'.code.toByte(), 'z'.code.toByte(), 0xbc.toByte(), 0xaf.toByte(), 0x27, 0x1c, 0, 4).inputStream()).count())
        assertTrue(runCatching { sevenZ.requireSomethingRead(0) }.exceptionOrNull() is DataSetArchive.Unsupported)
        val text = DataSetRun(scratch())
        assertEquals(0, text.rows("bonjour".byteInputStream()).count())
        assertTrue(runCatching { text.requireSomethingRead(0) }.exceptionOrNull()!!.message!!.startsWith("Format inconnu"))
        assertEquals(1, text.unknown)
    }
}
