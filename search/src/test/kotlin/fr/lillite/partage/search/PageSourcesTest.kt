package fr.lillite.partage.search

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

class PageSourcesTest {
    private val h1 = "0123456789abcdef0123456789abcdef01234567"
    private val h2 = "89abcdef0123456789abcdef0123456789abcdef"

    @Test
    fun btdiggLikeBlocks() {
        val html = """
            <div class="one_result"><div class="torrent_name"><a href="https://btdig.com/$h1/ubuntu">Ubuntu 24.04 Desktop</a></div>
              <div class="torrent_excerpt">ubuntu.iso</div>
              <span class="torrent_size">5.7 GB</span><span class="torrent_files">1</span>
              <div class="torrent_magnet"><a href="magnet:?xt=urn:btih:$h1&amp;dn=ubuntu-24.04-desktop-amd64.iso">magnet</a></div></div>
            <div class="one_result"><div class="torrent_name"><a href="https://btdig.com/$h2/debian">Debian 12 netinst</a></div>
              <span class="torrent_size">630.0 MB</span>
              <div class="torrent_magnet"><a href="magnet:?xt=urn:btih:${h2.uppercase()}">magnet</a></div></div>
        """
        val hits = MagnetPageSource.btdigg().parse(html)
        assertEquals(2, hits.size)
        assertEquals("ubuntu-24.04-desktop-amd64.iso", hits[0].title)
        assertEquals((5.7 * 1024 * 1024 * 1024).toLong(), hits[0].size)
        assertEquals(h1, (hits[0].id as fr.lillite.partage.core.ContentId.BtInfoHash).hex)
        assertEquals("Debian 12 netinst", hits[1].title) // no dn: the row's title link
        assertEquals(630L * 1024 * 1024, hits[1].size)
        assertEquals("https://btdig.com/$h2/debian", hits[1].pageUrl)
    }

    @Test
    fun tableRowsWithSeedCells() {
        val html = """<table>
            <tr><th>Name</th><th>Size</th><th>S</th><th>L</th></tr>
            <tr><td><a href="/t/1" title="Big Buck Bunny 1080p">Big Buck Bunny 1080p</a> <a href="magnet:?xt=urn:btih:$h1">m</a></td>
                <td>1.2 GB</td><td class="seeds">154</td><td class="leeches">12</td></tr>
            <tr><td><a href="/t/2">Sintel</a> <a href="magnet:?xt=urn:btih:$h2&dn=Sintel">m</a></td>
                <td>Size: 700 MB</td><td>Seeders: 1,234 Leechers: 5</td></tr>
        </table>"""
        val hits = MagnetPageSource("Test", "https://example.org/?q={q}").parse(html)
        assertEquals(2, hits.size)
        assertEquals("Big Buck Bunny 1080p", hits[0].title)
        assertEquals(154, hits[0].completeSources)
        assertEquals(166, hits[0].sources)
        assertEquals(1234, hits[1].completeSources)
        assertEquals(1239, hits[1].sources)
    }

    @Test
    fun pageWithoutMagnetsGivesNothing() {
        assertTrue(MagnetPageSource.bitsearch().parse("<html><body><p>Captcha</p><a href='/x'>x</a></body></html>").isEmpty())
    }

    @Test
    fun urlTemplate() {
        assertEquals("https://btdig.com/search?q=big+buck&p=0&order=0", MagnetPageSource.btdigg().url("big buck", 0))
    }

    @Test
    fun rssSizeFromDescription() {
        val xml = """<rss><channel><item><title>Ubuntu ISO</title>
            <link>magnet:?xt=urn:btih:$h1&amp;dn=Ubuntu</link>
            <description><![CDATA[Ubuntu ISO<br>Size: 5.7 GB<br>]]></description>
            </item></channel></rss>"""
        val hits = RssSources.bt4g().parse(xml)
        assertEquals(1, hits.size)
        assertEquals(h1, (hits[0].id as fr.lillite.partage.core.ContentId.BtInfoHash).hex)
        assertEquals((5.7 * 1024 * 1024 * 1024).toLong(), hits[0].size)
    }

    /** The size read in a text is the one the expression written out here finds, whatever surrounds it. */
    @Test
    fun theSizeOfAResultIsReadAsWritten() {
        val reference = Regex("([0-9]+(?:[.,][0-9]+)?)\\s*([KMGT]i?B|[KMGT]o|bytes)(?![A-Za-z])", RegexOption.IGNORE_CASE)
        val parts = listOf("1", "0", "47", "2024", ".", ",", " ", "  ", "GB", "MiB", "Go", "kb", "T", "bytes", "x", "é", "-", ":", "S01E02", "1.5 GB", "700 Mo")
        val random = kotlin.random.Random(74)
        var found = 0
        repeat(20_000) {
            val text = List(random.nextInt(1, 12)) { parts.random(random) }.joinToString("")
            val expected = reference.find(text)?.value?.let(PublicSources::parseSize) ?: 0L
            if (expected > 0) found++
            assertEquals(text, expected, MagnetPageSource.sizeIn(text))
        }
        assertTrue("$found tailles lues", found > 1_000)
    }

    /** Long texts of every kind are read at once. */
    @Test(timeout = 5_000)
    fun theSizeIsReadQuicklyInLongTexts() {
        (' '..'~').forEach { c -> MagnetPageSource.sizeIn(c.toString().repeat(50_000)) }
        assertEquals(1_610_612_736L, MagnetPageSource.sizeIn("lorem ipsum ".repeat(20_000) + "1.5 GB"))
    }
}
