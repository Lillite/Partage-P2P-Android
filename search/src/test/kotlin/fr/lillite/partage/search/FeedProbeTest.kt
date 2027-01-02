package fr.lillite.partage.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FeedProbeTest {
    @Test
    fun theTitleIsTheOneOfTheChannel() {
        assertEquals("Mes & flux", FeedProbe.title("<rss><channel><title><![CDATA[<b>Mes</b> &amp; flux]]></title><item><title>x</title></item></channel></rss>"))
        assertEquals("Atom", FeedProbe.title("""<feed xmlns="http://www.w3.org/2005/Atom"><title type="text">Atom</title><entry><title>x</title></entry></feed>"""))
        // no item yet: the title of the page is still found
        assertEquals("Vide", FeedProbe.title("<rss><channel><title>Vide</title></channel></rss>"))
        // a channel without a title does not take the one of its first item
        assertNull(FeedProbe.title("<rss><channel><item><title>x</title></item></channel></rss>"))
        assertEquals(FeedProbe.Kind.ATOM, FeedProbe.kind("""<feed xml:lang="fr" xmlns="http://www.w3.org/2005/Atom">"""))
    }

    @Test(timeout = 10_000)
    fun longTextsAreReadQuickly() {
        listOf("<", "<channel ", "<channel>", "<title>", "<title ", "<feed ", "<![CDATA[").forEach { piece ->
            val text = piece.repeat(20_000)
            val inATitle = piece.repeat(60_000 / piece.length)
            FeedProbe.kind(text)
            FeedProbe.title(text)
            FeedProbe.title("<channel><title>$inATitle></title><item>")
        }
    }

    @Test
    fun theCountsOfARowAreReadAsBefore() {
        val row = "<table><tr><td><a href=\"magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=x\">x</a> %s</td></tr></table>"
        fun counts(text: String) = MagnetPageSource.btdigg().parse(row.format(text)).single().let { it.completeSources to it.sources }
        assertEquals(12 to 15, counts("Seeders: 12 Leechers : 3"))
        assertEquals(1200 to 1200, counts("seeds 1,200"))
        assertEquals(4 to 9, counts("Sources\uFF1A 4 peers5"))
    }
}
