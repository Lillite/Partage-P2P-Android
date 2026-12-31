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
        (1..2500).forEach { idx.harvested(hit("$it.mkv", md4(it)), Ed2kStore.Origin.SERVER) }
        idx.harvested(hit("Vu par Kad.avi", md4(9000)), Ed2kStore.Origin.KAD)
        idx.flush()
        // a search of the user: this file, and one the harvest saw before (in another batch), stay at home
        // (names without a word the harvest could take from them: that rule is tested on its own below)
        idx.add(listOf(hit("Recherche.mkv", md4(9001)), hit("7.mkv", md4(7))))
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

    @Test fun rs143AFileFoundByTheUserThenSeenByTheHarvestStaysAtHome() {
        val idx = index()
        idx.add(listOf(hit("Trouvé par moi.mkv", md4(1))))
        idx.flush()
        idx.harvested(hit("Trouvé par moi.mkv", md4(1)), Ed2kStore.Origin.KAD)
        idx.harvested(hit("Autre chose.avi", md4(2)), Ed2kStore.Origin.KAD)
        val out = StringWriter()
        idx.exportPublic(out, "2026-12-31")
        assertFalse(md4(1) in out.toString())
        assertTrue(md4(2) in out.toString())
    }

    @Test fun rs143AFileNamedWithAWordTakenFromTheUserNeverGoesOut() {
        val idx = index()
        // the user searched « kaamelott »: the harvest asks for it, so its answers would tell it
        idx.add(listOf(hit("Kaamelott Livre I.mkv", md4(1))))
        idx.harvested(hit("Kaamelott Livre II.mkv", md4(2)), Ed2kStore.Origin.SERVER)
        idx.harvested(hit("Concert libre.flac", md4(3)), Ed2kStore.Origin.SERVER)
        // and a work searched (the names the app gives, RS-139)
        idx.harvested(hit("Dune Part Two.mkv", md4(4)), Ed2kStore.Origin.KAD)
        val out = StringWriter()
        assertEquals(1, idx.exportPublic(out, "2026-12-31", alsoPersonal = setOf("Dune")))
        assertTrue(md4(3) in out.toString())
        // the fixed words every harvest asks for (« mkv », « flac ») say nothing of the user
        assertFalse(md4(2) in out.toString() || md4(4) in out.toString())
    }

    @Test fun rs143NamesComeBackWholeWhateverTheyHold() {
        val idx = index()
        val names = listOf("100%25 Pure.mp3", "AC/DC - Live.mp3", "Dit \"oui\" <bis>.avi", "Deux\nlignes.mkv", "Ça & là ed2k.txt")
        names.forEachIndexed { i, n -> idx.harvested(hit(n, md4(i + 1)), Ed2kStore.Origin.KAD) }
        val out = StringWriter()
        idx.exportPublic(out, "2026-12-31")
        val tally = Ed2kCatalogImport.Tally()
        val back = Ed2kCatalogImport.rows(out.toString().byteInputStream(), tally).toList().associate { it.md4 to it.name }
        assertEquals(0, tally.unreadable)
        assertEquals("100%25 Pure.mp3", back[md4(1)])
        assertEquals("Dit \"oui\" <bis>.avi", back[md4(3)])
        assertEquals("Deux lignes.mkv", back[md4(4)])
        assertEquals("Ça & là ed2k.txt", back[md4(5)])
        // one link a line: no name runs onto the next
        assertEquals(names.size, out.toString().lines().count { it.startsWith("ed2k://") })
        assertTrue(back.containsKey(md4(2)))
    }

    @Test fun rs143TheAppsWayOfWritingTheGzipIsWhole() {
        val idx = index()
        (1..3).forEach { idx.harvested(hit("Libre $it.ogg", md4(it)), Ed2kStore.Origin.KAD) }
        val raw = ByteArrayOutputStream()
        // as MainViewModel.exportEd2kIndex: the writer closed, which ends the gzip and the stream under it
        raw.use { r ->
            val w = GZIPOutputStream(r, 1 shl 16).bufferedWriter(Charsets.UTF_8)
            idx.exportPublic(w, "2026-12-31")
            w.close()
        }
        val back = Ed2kCatalogImport.rows(raw.toByteArray().inputStream()).toList()
        assertEquals(3, back.size)
    }

    @Test fun rs141AGzipInAGzipIsNeverOpenedTwice() {
        val inner = ByteArrayOutputStream().also { b -> GZIPOutputStream(b).use { it.write("ed2k://|file|a|1|${md4(1)}|/\n".toByteArray()) } }
        val outer = ByteArrayOutputStream().also { b -> GZIPOutputStream(b).use { it.write(inner.toByteArray()) } }
        val tally = Ed2kCatalogImport.Tally()
        assertTrue(Ed2kCatalogImport.rows(outer.toByteArray().inputStream(), tally).toList().isEmpty())
        assertEquals(1, tally.unreadable)
    }

    @Test fun rs141AListTooBigOnceUncompressedStopsWithAnError() {
        val capped = Capped(ByteArray(10_000).inputStream(), 4_096)
        val error = runCatching { capped.readBytes() }.exceptionOrNull()
        assertTrue(error is java.io.IOException)
    }

    @Test fun rs141ACutGzipIsAnErrorNotASuccess() {
        val whole = ByteArrayOutputStream().also { b -> GZIPOutputStream(b).use { g -> repeat(2000) { i -> g.write("ed2k://|file|f$i|1|${md4(i)}|/\n".toByteArray()) } } }.toByteArray()
        val cut = whole.copyOf(whole.size / 2)
        assertTrue(runCatching { Ed2kCatalogImport.rows(cut.inputStream()).toList() }.isFailure)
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
