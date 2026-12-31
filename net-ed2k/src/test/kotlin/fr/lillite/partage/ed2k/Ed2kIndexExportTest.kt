package fr.lillite.partage.ed2k

import fr.lillite.partage.core.ContentId
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.index.Ed2kStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.StringWriter
import java.nio.file.Files
import java.util.zip.GZIPOutputStream

/** RS-143: the public eMule index exported as ed2k links, read back by the eMule catalogue (RS-105). */
class Ed2kIndexExportTest {
    private fun md4(i: Int) = "%032x".format(i)

    private fun hit(name: String, md4: String) = SearchHit(
        title = name, size = 1_000, link = "ed2k://|file|x|1000|$md4|/", network = NetworkId.ED2K, origin = "t", id = ContentId.Ed2kHash(md4),
    )

    private fun index(): Ed2kIndex = Ed2kIndex(File(Files.createTempDirectory("rs143").toFile(), "index-emule.tsv"))

    @Test fun rs143OnlyTheHarvestsFilesGoOutNeverThoseOfTheUsersSearches() {
        val idx = index()
        (1..2500).forEach { idx.harvested(hit("Moisson $it.mkv", md4(it)), Ed2kStore.Origin.SERVER) }
        idx.harvested(hit("Vu par Kad.avi", md4(9000)), Ed2kStore.Origin.KAD)
        // a search of the user: this file, and one the harvest also saw, stay at home
        idx.add(listOf(hit("Ma recherche.mkv", md4(9001)), hit("Moisson 7.mkv", md4(7))))
        val out = StringWriter()
        val pages = mutableListOf<Int>()
        val n = idx.exportPublic(out, "2026-12-31") { pages += it }
        assertEquals(2500, n)
        val links = out.toString().lines().filter { it.startsWith("ed2k://") }
        assertEquals(2500, links.size)
        assertTrue(links.none { md4(9001) in it || md4(7) in it })
        assertTrue(links.any { md4(9000) in it })
        // read by pages (2 000 a page), never all at once
        assertEquals(listOf(2000, 2500), pages)
        // no address of any source in the file
        assertFalse(out.toString().contains("sources,"))
        assertTrue(out.toString().startsWith("# Partage P2P"))
    }

    @Test fun rs143TheExportCompressedIsReadBackByTheCatalogue() {
        val idx = index()
        (1..10).forEach { idx.harvested(hit("Fichier | $it.mkv", md4(it)), Ed2kStore.Origin.KAD) }
        val bytes = ByteArrayOutputStream()
        GZIPOutputStream(bytes).use { gz -> gz.bufferedWriter().use { w -> idx.exportPublic(w, "2026-12-31") } }
        val tally = Ed2kCatalogImport.Tally()
        val back = Ed2kCatalogImport.rows(bytes.toByteArray().inputStream(), tally).toList()
        assertEquals((1..10).map { md4(it) }.toSet(), back.map { it.md4 }.toSet())
        assertEquals(0, tally.unreadable)
        // the name's « | » cannot break the link
        assertTrue(back.all { it.size == 1_000L && "|" !in it.name })
    }

    @Test fun rs143NothingGoesOutWhenTheIndexIsOff() {
        val idx = Ed2kIndex(File(Files.createTempDirectory("rs143").toFile(), "index-emule.tsv")).apply { enabled = false }
        assertEquals(0, idx.exportPublic(StringWriter(), "2026-12-31"))
    }
}
