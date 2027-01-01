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

    @Test fun rs107ARefusedRatsDbDoesNotStopTheOtherFilesOfAnArchive() {
        // a .ratsdb of a newer format, then a list of magnets, in one zip
        val newer = java.io.ByteArrayOutputStream().also { b ->
            java.io.DataOutputStream(b).apply {
                write(byteArrayOf('R'.code.toByte(), 'A'.code.toByte(), 'T'.code.toByte(), 'S'.code.toByte(), 'D'.code.toByte(), 'B'.code.toByte(), 0))
                writeInt(9)
            }
        }.toByteArray()
        val zip = java.io.ByteArrayOutputStream().also { b ->
            java.util.zip.ZipOutputStream(b).use { z ->
                z.putNextEntry(java.util.zip.ZipEntry("a.ratsdb"))
                z.write(newer)
                z.putNextEntry(java.util.zip.ZipEntry("b.txt"))
                z.write("magnet:?xt=urn:btih:${h(7)}&dn=Suite\n".toByteArray())
            }
        }.toByteArray()
        val run = DataSetRun(scratch())
        assertEquals(listOf(h(7)), run.rows(zip.inputStream()).map { it.hash }.toList())
        assertEquals(1, run.unknown)
        run.requireSomethingRead(1)
        // alone, the refused file says why
        val alone = DataSetRun(scratch())
        assertEquals(0, alone.rows(newer.inputStream()).count())
        val e = runCatching { alone.requireSomethingRead(0) }.exceptionOrNull()!!
        assertTrue(e.message!!, e.message!!.contains("format 9"))
    }

    @Test fun rs99ABaseIsNotCopiedPastTheFreeSpaceFloor() {
        val gb = 1L shl 30
        val run = DataSetRun(scratch(), fr.lillite.partage.core.index.ImportSpace({ gb / 2 }, { 100 * gb }))
        val base = "SQLite format 3\u0000".toByteArray() + ByteArray(200_000)
        assertEquals(0, run.rows(base.inputStream()).count())
        val failed = runCatching { run.requireSomethingRead(0) }.exceptionOrNull()
        assertTrue("$failed", failed?.message.orEmpty().contains("Place insuffisante"))
        assertTrue("la copie entamée est listée pour être effacée", run.bases.isNotEmpty())
    }

    @Test fun rs95ARefusedOrUnknownFileGivesItsOwnReason() {
        // RS-98: without the zstd decoder (this module's tests have none, as a build without it), zstd is refused with its reason
        if (runCatching { Class.forName("com.github.luben.zstd.ZstdInputStream") }.isFailure) {
            val zstd = DataSetRun(scratch())
            assertEquals(0, zstd.rows(byteArrayOf(0x28, 0xb5.toByte(), 0x2f, 0xfd.toByte(), 0, 0).inputStream()).count())
            val refused = runCatching { zstd.requireSomethingRead(0) }.exceptionOrNull() as DataSetArchive.Unsupported
            assertEquals(DataSetArchive.Layer.ZSTD, refused.layer)
        }
        // a 7z archive, refused everywhere
        val sevenZ = DataSetRun(scratch())
        assertEquals(0, sevenZ.rows(byteArrayOf('7'.code.toByte(), 'z'.code.toByte(), 0xbc.toByte(), 0xaf.toByte(), 0x27, 0x1c, 0, 4).inputStream()).count())
        assertTrue(runCatching { sevenZ.requireSomethingRead(0) }.exceptionOrNull() is DataSetArchive.Unsupported)
        val text = DataSetRun(scratch())
        assertEquals(0, text.rows("bonjour".byteInputStream()).count())
        assertTrue(runCatching { text.requireSomethingRead(0) }.exceptionOrNull()!!.message!!.startsWith("Format inconnu"))
        assertEquals(1, text.unknown)
    }
}
