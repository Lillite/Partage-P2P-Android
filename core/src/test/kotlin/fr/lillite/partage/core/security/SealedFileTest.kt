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
        s.replace({ s.retry(::open) != null }) { "neuves".toByteArray() }
        assertEquals("neuves", file.readText())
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
        assertEquals("clés", file.readText())
    }

    @Test fun aReaderDoesNotTryAgainEveryTime() {
        file.writeText("clés")
        down = true
        val s = SealedFile(file, "Test")
        s.read(::open)
        assertNull(s.retrySometimes(::open))
        down = false
        assertNull("trop tôt", s.retrySometimes(::open))
        assertEquals("une écriture n'attend pas", "clés", s.retry(::open))
    }

    @Test fun aLastingErrorPutsTheFileAside() {
        file.writeText("clés")
        down = true
        val s = SealedFile(file, "Test")
        s.read(::open)
        s.replace({ s.retry(::open) != null }) { "neuves".toByteArray() }
        s.replace({ s.retry(::open) != null }) { "neuves".toByteArray() }
        assertEquals("neuves", file.readText())
        assertArrayEquals("clés".toByteArray(), dir.listFiles()!!.single { it.name.startsWith("cles.bin.illisible") }.readBytes())
    }

    @Test fun whatOpensAgainAtTheLastMomentIsMergedNotPutAside() {
        file.writeText("clés")
        down = true
        val s = SealedFile(file, "Test")
        s.read(::open)
        var content = "neuves"
        s.replace({ s.retry(::open)?.also { content = "$it et $content" } != null }) {
            down = false // sceller marche : ouvrir aussi
            content.toByteArray()
        }
        assertEquals("clés et neuves", file.readText())
        assertEquals(listOf("cles.bin"), dir.list()!!.toList())
    }
}
