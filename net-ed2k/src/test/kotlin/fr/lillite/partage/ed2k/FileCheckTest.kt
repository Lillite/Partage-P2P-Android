package fr.lillite.partage.ed2k

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class FileCheckTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(name: String, bytes: ByteArray): File = tmp.newFile(name).apply { writeBytes(bytes) }

    @Test fun normalFilesPass() {
        val avi = "RIFF\u0000\u0000\u0000\u0000AVI LIST".toByteArray(Charsets.ISO_8859_1) + ByteArray(5000) { (it % 251).toByte() }
        assertEquals(emptyList<FileCheck.Problem>(), FileCheck.check(file("film.avi", avi), avi.size.toLong()))
        val zip = tmp.newFile("a.zip")
        ZipOutputStream(zip.outputStream()).use { z -> z.putNextEntry(ZipEntry("x.txt")); z.write("bonjour".toByteArray()); z.closeEntry() }
        assertEquals(emptyList<FileCheck.Problem>(), FileCheck.check(zip, zip.length()))
    }

    @Test fun findsEmptyDisguisedTruncatedAndDrm() {
        assertEquals(listOf(FileCheck.Problem.EMPTY), FileCheck.check(file("vide.mkv", ByteArray(3_000_000)), 3_000_000))
        val exe = ByteArray(4096).also { b ->
            b[0] = 'M'.code.toByte(); b[1] = 'Z'.code.toByte(); b[0x3C] = 0x80.toByte()
            "PE\u0000\u0000".toByteArray(Charsets.ISO_8859_1).copyInto(b, 0x80)
        }
        assertTrue(FileCheck.Problem.DISGUISED_PROGRAM in FileCheck.check(file("film.avi", exe), 4096))
        val zip = tmp.newFile("b.zip")
        ZipOutputStream(zip.outputStream()).use { z -> z.putNextEntry(ZipEntry("x.bin")); z.write(ByteArray(10_000).also { java.util.Random(3).nextBytes(it) }); z.closeEntry() }
        val cut = file("coupe.zip", zip.readBytes().copyOf(3000))
        assertEquals(listOf(FileCheck.Problem.TRUNCATED_ARCHIVE), FileCheck.check(cut, 3000))
        // ASF with a Content Encryption Object
        val guid = byteArrayOf(0xFB.toByte(), 0xB3.toByte(), 0x11, 0x22, 0x23, 0xBD.toByte(), 0xD2.toByte(), 0x11, 0xB4.toByte(), 0xB7.toByte(), 0x00, 0xA0.toByte(), 0xC9.toByte(), 0x55, 0xFC.toByte(), 0x6E)
        val wmv = ByteArray(2000) { 1 }.also { guid.copyInto(it, 100) }
        assertTrue(FileCheck.Problem.DRM in FileCheck.check(file("clip.wmv", wmv), 2000))
        assertTrue(FileCheck.Problem.SIZE in FileCheck.check(file("x.bin", ByteArray(10) { 1 }), 11))
    }
}
