package fr.lillite.partage.core.files

import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ExtractorTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun zip(f: File, vararg entries: Pair<String, ByteArray>) = ZipArchiveOutputStream(f).use { z ->
        entries.forEach { (n, b) -> z.putArchiveEntry(ZipArchiveEntry(n)); z.write(b); z.closeArchiveEntry() }
    }

    @Test fun zipNextToTheArchive() {
        val a = tmp.newFile("Album.zip")
        zip(a, "01.mp3" to ByteArray(1000) { 1 }, "dossier/02.mp3" to ByteArray(2000) { 2 })
        assertEquals(Extractor.Kind.ZIP, Extractor.kindOf(a))
        val r = Extractor.extract(a) as Extractor.Result.Done
        assertEquals(File(tmp.root, "Album"), r.dir)
        assertEquals(2, r.files)
        assertEquals(3000L, r.bytes)
        assertEquals(2000L, File(r.dir, "dossier/02.mp3").length())
        assertTrue("l'archive est gardée (partage)", a.isFile)
        assertFalse(File(tmp.root, ".Album.extraction").exists())
        // A second time: never over the first folder.
        assertEquals(File(tmp.root, "Album (2)"), (Extractor.extract(a) as Extractor.Result.Done).dir)
    }

    @Test fun sevenZAndSplitVolumes() {
        val a = tmp.newFile("Jeu.7z")
        SevenZOutputFile(a).use { z ->
            val e = z.createArchiveEntry(File("x"), "doc/lisez-moi.txt"); z.putArchiveEntry(e); z.write("bonjour".toByteArray()); z.closeArchiveEntry()
        }
        assertEquals(Extractor.Kind.SEVEN_Z, Extractor.kindOf(a))
        val r = Extractor.extract(a) as Extractor.Result.Done
        assertEquals("bonjour", File(r.dir, "doc/lisez-moi.txt").readText())

        // The same archive cut in two volumes.
        val bytes = a.readBytes()
        File(tmp.root, "Jeu2.7z.001").writeBytes(bytes.copyOfRange(0, bytes.size / 2))
        File(tmp.root, "Jeu2.7z.002").writeBytes(bytes.copyOfRange(bytes.size / 2, bytes.size))
        assertEquals(Extractor.Result.LaterVolume, Extractor.extract(File(tmp.root, "Jeu2.7z.002")))
        val v = Extractor.extract(File(tmp.root, "Jeu2.7z.001")) as Extractor.Result.Done
        assertEquals(File(tmp.root, "Jeu2"), v.dir)
        assertEquals("bonjour", File(v.dir, "doc/lisez-moi.txt").readText())
    }

    @Test fun tarGz() {
        val a = tmp.newFile("sources.tar.gz")
        TarArchiveOutputStream(GzipCompressorOutputStream(a.outputStream())).use { t ->
            val b = "contenu".toByteArray()
            t.putArchiveEntry(TarArchiveEntry("projet/fichier.txt").apply { size = b.size.toLong() }); t.write(b); t.closeArchiveEntry()
            t.putArchiveEntry(TarArchiveEntry("projet/lien", TarArchiveEntry.LF_SYMLINK).apply { linkName = "/etc/passwd" }); t.closeArchiveEntry()
        }
        assertEquals(Extractor.Kind.TAR_GZ, Extractor.kindOf(a))
        val r = Extractor.extract(a) as Extractor.Result.Done
        assertEquals(File(tmp.root, "sources"), r.dir)
        assertEquals("contenu", File(r.dir, "projet/fichier.txt").readText())
        assertFalse("les liens ne sont jamais créés", File(r.dir, "projet/lien").exists())
    }

    @Test fun neverOutsideTheFolder() {
        val a = tmp.newFile("piege.zip")
        zip(a, "../evade.txt" to "x".toByteArray(), "/absolu.txt" to "y".toByteArray(), "ok.txt" to "z".toByteArray())
        val r = Extractor.extract(a) as Extractor.Result.Done
        assertFalse(File(tmp.root, "evade.txt").exists())
        assertTrue(File(r.dir, "absolu.txt").isFile)
        assertTrue(File(r.dir, "ok.txt").isFile)
        assertEquals(2, r.files)
    }

    @Test fun bombAndSpaceStopCleanly() {
        val a = tmp.newFile("bombe.zip")
        zip(a, "zeros.bin" to ByteArray(5_000_000))
        val bomb = Extractor.extract(a, limits = Extractor.Limits(maxRatio = 10, ratioFloor = 100_000))
        assertTrue(bomb.toString(), bomb is Extractor.Result.Failed && "bombe" in bomb.reason)
        val full = Extractor.extract(a, limits = Extractor.Limits(maxBytes = 1_000_000))
        assertTrue(full.toString(), full is Extractor.Result.Failed && "place" in full.reason)
        val cancel = Extractor.extract(a, cancelled = { true })
        assertTrue(cancel is Extractor.Result.Failed)
        assertEquals("rien ne reste après un échec", listOf("bombe.zip"), tmp.root.list()!!.toList())
    }

    @Test fun protectedZipAndRarAreReported() {
        val a = File(tmp.root, "protege.zip").also { f -> javaClass.getResourceAsStream("/archives/protege.zip")!!.use { f.writeBytes(it.readBytes()) } }
        val r = Extractor.extract(a)
        assertTrue(r.toString(), r is Extractor.Result.Failed && "mot de passe" in r.reason)
        val rar = File(tmp.root, "film.rar").also { it.writeBytes(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00) + ByteArray(100)) }
        assertEquals(Extractor.Kind.RAR, Extractor.kindOf(rar))
        assertTrue(Extractor.extract(rar) is Extractor.Result.Unsupported)
        assertTrue(Extractor.isLaterVolume(File("film.part2.rar")))
        assertFalse(Extractor.isLaterVolume(File("film.part1.rar")))
        val notArchive = File(tmp.root, "texte.txt").also { it.writeText("bonjour tout le monde") }
        assertTrue(Extractor.extract(notArchive) is Extractor.Result.Unsupported)
    }
}
