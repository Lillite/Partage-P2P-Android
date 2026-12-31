package fr.lillite.partage.core.files

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** CX-12: a file written this way is the old one or the new one, never half of each. */
class AtomicWriteTest {
    private val dir: File = Files.createTempDirectory("atomique").toFile()

    @After fun tearDown() { dir.deleteRecursively() }

    @Test fun writesAndReplaces() {
        val f = File(dir, "sous/etat")
        f.writeBytesAtomically(byteArrayOf(1, 2, 3))
        assertArrayEquals(byteArrayOf(1, 2, 3), f.readBytes())
        f.writeTextAtomically("nouveau")
        assertEquals("nouveau", f.readText())
        assertEquals("aucun fichier temporaire laissé", listOf("etat"), f.parentFile.list()!!.toList())
    }

    /** A kill in the middle of the write: the old content stays whole. */
    @Test fun aCutWriteKeepsTheOldFile() {
        val f = File(dir, "kad.state")
        val old = ByteArray(4096) { it.toByte() }
        f.writeBytesAtomically(old)
        val r = runCatching {
            f.writeAtomically { out ->
                out.write(ByteArray(1000) { 7 })
                throw IOException("arrêt brutal simulé")
            }
        }
        assertTrue(r.isFailure)
        assertArrayEquals("ancien contenu intact", old, f.readBytes())
        assertEquals("le morceau écrit est effacé", listOf("kad.state"), dir.list()!!.toList())
    }

    /** What the plain write did before: the same cut leaves a broken file (the « avant »). */
    @Test fun aPlainWriteWasLeftCut() {
        val f = File(dir, "kad.state")
        f.writeBytes(ByteArray(4096) { it.toByte() })
        runCatching { f.outputStream().use { it.write(ByteArray(1000) { 7 }); throw IOException("arrêt brutal simulé") } }
        assertEquals("avant : fichier coupé à 1000 octets", 1000L, f.length())
    }

    /** PN-31: a file that cannot be replaced is still there afterwards, and so is the new one. */
    @Test fun aRefusedReplacementLosesNothing() {
        val folder = File(dir, "dossier").apply { mkdirs() }
        File(folder, "ancien").writeText("ancien")
        val new = File(dir, "nouveau").apply { writeText("nouveau") }
        assertEquals(false, new.takesPlaceOf(folder))
        assertEquals("ancien", File(folder, "ancien").readText())
        val old = File(dir, "etat").apply { writeText("ancien") }
        assertEquals("le nouveau n'existe pas", false, File(dir, "absent").takesPlaceOf(old))
        assertEquals("ancien", old.readText())
        assertTrue(new.takesPlaceOf(old))
        assertEquals("nouveau", old.readText())
        assertEquals("rien d'autre ne reste", setOf("dossier", "etat"), dir.list()!!.toSet())
    }

    /** A temporary file left by an earlier kill is simply replaced. */
    @Test fun aLeftoverTemporaryFileIsReplaced() {
        val f = File(dir, "etat")
        File(f.path + ".tmp").writeBytes(ByteArray(10) { 9 })
        f.writeTextAtomically("bon")
        assertEquals("bon", f.readText())
    }

    /** Two writers of the same file at once: each result is whole, never a mix or a lost file. */
    @Test fun concurrentWritersNeverBreakTheFile() {
        val f = File(dir, "ipfilter.cache")
        val a = ByteArray(200_000) { 1 }; val b = ByteArray(300_000) { 2 }
        val threads = (0 until 8).map { i -> Thread { repeat(20) { f.writeBytesAtomically(if (i % 2 == 0) a else b) } }.apply { start() } }
        threads.forEach { it.join() }
        val got = f.readBytes()
        assertTrue(got.contentEquals(a) || got.contentEquals(b))
        assertEquals(listOf("ipfilter.cache"), dir.list()!!.toList())
    }

    /** A name close to the 255-byte limit (a long torrent name) is still written: the temporary name is short. */
    @Test fun aNameAtTheLimitIsWritten() {
        val f = File(dir, "a".repeat(242) + ".torrent") // 250 bytes: the old "name.NNN.tmp" did not fit
        f.writeBytesAtomically(byteArrayOf(1, 2, 3))
        assertArrayEquals(byteArrayOf(1, 2, 3), f.readBytes())
        assertEquals(listOf(f.name), dir.list()!!.toList())
    }

    /** A large text is written whole and in UTF-8, encoded while it is written. */
    @Test fun aLargeTextIsWrittenWholeInUtf8() {
        val f = File(dir, "liste.p2p")
        val text = buildString { repeat(200_000) { append("plage é $it\n") } }
        f.writeTextAtomically(text)
        assertEquals(text, f.readText(Charsets.UTF_8))
        assertEquals(text.toByteArray(Charsets.UTF_8).size.toLong(), f.length())
    }
}
