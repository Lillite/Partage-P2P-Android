package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.ParsedLink
import fr.lillite.partage.core.index.Ed2kCatalogEntry
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** RS-105: collections and lists of ed2k links read for the eMule catalogue. */
class Ed2kCatalogImportTest {
    private fun md4(i: Int) = "%032x".format(i)

    @Test fun rs105AnEmuleBinaryCollectionIsRead() {
        val name = "Vacances".toByteArray()
        val file = "Plage.jpg".toByteArray()
        val b = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(2).putInt(1)
        b.put(0x02).putShort(1).put(0x01).putShort(name.size.toShort()).put(name)
        b.putInt(1)
        b.putInt(3)
        b.put((0x80 or 0x01).toByte()).put(0x28).put(ByteArray(16) { md4(5).substring(it * 2, it * 2 + 2).toInt(16).toByte() })
        b.put((0x80 or 0x0B).toByte()).put(0x02).putLong(5_000_000_000L)
        b.put((0x80 or (0x10 + file.size)).toByte()).put(0x01).put(file)
        val rows = Ed2kCatalogImport.rows(b.array().copyOf(b.position()).inputStream()).toList()
        assertEquals(listOf(Ed2kCatalogEntry(md4(5), "Plage.jpg", 5_000_000_000L)), rows)
    }

    @Test fun rs105LinksAreReadOnTheirLinesInAnyTextWithTheirSources() {
        val aich = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        val text = """
            Ma liste de liens
            ed2k://|file|Premier.avi|1000|${md4(1)}|/
            <a href="ed2k://|file|Deuxième%20fichier.mkv|2000|${md4(2)}|h=$aich|/">lien</a> et ed2k://|file|Trois.mp3|3000|${md4(3)}|/|sources,1.2.3.4:4662,5.6.7.8:4672|/
            ed2k://|file|Abîmé.avi|pas-une-taille|${md4(4)}|/
            ed2k://|server|1.2.3.4|4661|/
        """.trimIndent()
        val tally = Ed2kCatalogImport.Tally()
        val rows = Ed2kCatalogImport.rows(text.byteInputStream(), tally).toList()
        assertEquals(listOf(md4(1), md4(2), md4(3)), rows.map { it.md4 })
        assertEquals("Deuxième fichier.mkv", rows[1].name)
        assertEquals(aich, rows[1].aich)
        assertEquals(listOf("1.2.3.4:4662", "5.6.7.8:4672"), rows[2].sources)
        // the damaged link and the server link (no file) are told
        assertEquals(2, tally.unreadable)
    }

    @Test fun rs105TheAppsOwnFullLinksKeepTheirSourcesAndACutLinkTakesNothingNext() {
        val p = "${md4(10)}:${md4(11)}"
        val full = Links.ed2kLink("Complet.mkv", 20_000_000, md4(12), null, listOf(md4(10), md4(11)), listOf("1.2.3.4:4662"), listOf("[2001:db8::1]:4662"))
        // a link cut short (no « |/ ») before a good one on the same line
        val text = "ed2k://|file|Coupé.avi|1000|${md4(13)} puis $full\nfin p=$p"
        val tally = Ed2kCatalogImport.Tally()
        val rows = Ed2kCatalogImport.rows(text.byteInputStream(), tally).toList()
        assertEquals(listOf(md4(12)), rows.map { it.md4 })
        assertEquals(listOf("1.2.3.4:4662"), rows[0].sources)
    }

    @Test fun rs105APageOnOneHugeLineIsReadInPiecesWithoutLosingALink() {
        val n = 40_000
        val text = (1..n).joinToString(" ") { "<a href=\"ed2k://|file|Episode $it.mkv|${1_000 + it}|${md4(it)}|/\">x</a>" }
        // more than 1 MB on one line: every link read once
        val rows = Ed2kCatalogImport.rows(text.byteInputStream()).toList()
        assertEquals(n, rows.size)
        assertEquals(n, rows.map { it.md4 }.toSet().size)
    }

    @Test fun rs105AVeryLongListIsReadLineByLine() {
        val n = 60_000
        val text = (1..n).joinToString("\n") { "ed2k://|file|Episode $it.mkv|${1_000 + it}|${md4(it)}|/" }
        // more than eMule's own collection limit (10 000), all of it read
        assertEquals(n, Ed2kCatalogImport.rows(text.byteInputStream()).count())
    }

    @Test fun rs105AFileOfTheCatalogueComesWithItsFullLink() {
        val hit = Ed2kCatalogSource.hitOf(Ed2kCatalogEntry(md4(9), "Film.avi", 1234, "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567", listOf("1.2.3.4:4662")))
        val back = Links.parse(hit.link) as ParsedLink.Ed2kFile
        assertEquals(md4(9), back.hash.hex)
        assertEquals("ABCDEFGHIJKLMNOPQRSTUVWXYZ234567", back.aichRoot)
        assertEquals(listOf("1.2.3.4" to 4662), back.sources)
        assertEquals(Ed2kCatalogSource.NAME, hit.origin)
        // old addresses, never checked: not shown as sources
        assertEquals(0, hit.sources)
    }
}
