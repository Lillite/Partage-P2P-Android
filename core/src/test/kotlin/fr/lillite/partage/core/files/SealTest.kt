package fr.lillite.partage.core.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/** DG-71: what is written, and what is read back. */
class SealTest {
    private val film = ByteArray(3_000_000) { (it * 31).toByte() }

    @Test fun theSealIsTheOneOfWhatWentThrough() {
        val out = ByteArrayOutputStream()
        val seal = Seal.copy(ByteArrayInputStream(film), out)
        assertEquals(film.size.toLong(), seal.size)
        assertTrue(film.contentEquals(out.toByteArray()))
        assertEquals(seal, Seal.of(ByteArrayInputStream(film)))
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", Seal.of(ByteArrayInputStream(ByteArray(0))).sha256)
    }

    /** A full storage: the right size, holes instead of the end. */
    @Test fun theSameSizeWithHolesIsNotTheSame() {
        val damaged = film.copyOf().also { it.fill(0, 2_000_000, 2_100_000) }
        assertNotEquals(Seal.of(ByteArrayInputStream(film)), Seal.of(ByteArrayInputStream(damaged)))
    }

    /** What is read back wrong never replaces the file that was there. */
    @Test fun aWrongCopyLeavesTheOldFile() {
        val dir = java.nio.file.Files.createTempDirectory("sceau").toFile()
        val f = File(dir, "film.mkv").apply { writeText("ancien") }
        val failed = runCatching {
            f.writeAtomically(verify = { if (Seal.of(it) != Seal.of(ByteArrayInputStream(film))) throw IOException("abîmé") }) { it.write(film, 0, 10) }
        }
        assertTrue(failed.isFailure)
        assertEquals("ancien", f.readText())
        assertEquals(listOf("film.mkv"), dir.list()!!.toList())
        dir.deleteRecursively()
    }
}
