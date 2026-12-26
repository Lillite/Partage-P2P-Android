package fr.lillite.partage.core.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Un fichier scellé qu'une erreur du Keystore empêche de lire n'est jamais écrasé. */
class SealedFileTest {
    private val dir: File = Files.createTempDirectory("scelle").toFile()
    private val file = File(dir, "cles.bin")
    private var down = false

    private fun open(raw: ByteArray): String = if (down) error("Keystore occupé") else raw.decodeToString()

    @Test fun aReadableFileIsReadAndSimplyReplaced() {
        val s = SealedFile(file, "Test")
        assertNull(s.read(::open))
        file.writeText("clés")
        assertEquals("clés", s.read(::open))
        assertNull(s.retry(::open))
        s.beforeWrite()
        assertEquals(listOf("cles.bin"), dir.list()!!.toList())
    }

    @Test fun aPassingErrorIsReadAgain() {
        file.writeText("clés")
        down = true
        val s = SealedFile(file, "Test")
        assertNull(s.read(::open))
        assertNull(s.retry(::open))
        down = false
        assertEquals("clés", s.retry(::open))
        assertNull("déjà rendu", s.retry(::open))
        s.beforeWrite()
        assertEquals("clés", file.readText())
    }

    @Test fun aLastingErrorPutsTheFileAside() {
        file.writeText("clés")
        down = true
        val s = SealedFile(file, "Test")
        s.read(::open)
        s.beforeWrite()
        file.writeText("neuves")
        s.beforeWrite()
        assertEquals("neuves", file.readText())
        assertArrayEquals("clés".toByteArray(), dir.listFiles()!!.single { it.name.startsWith("cles.bin.illisible") }.readBytes())
    }
}
