package fr.lillite.partage.core.files

import org.junit.Assert.assertEquals
import org.junit.Test

class NameCleanerTest {
    @Test fun dotsAndUnderscoresBecomeSpaces() {
        assertEquals("The Movie 2019 1080p BluRay x264-GRP.mkv", NameCleaner.clean("The.Movie.2019.1080p.BluRay.x264-GRP.mkv"))
        assertEquals("Ma chanson preferee.mp3", NameCleaner.clean("Ma_chanson_preferee.mp3"))
    }

    @Test fun numbersKeepTheirDots() {
        assertEquals("Film 2020 DTS 5.1 H.264.mkv", NameCleaner.clean("Film.2020.DTS.5.1.H.264.mkv"))
        assertEquals("Serie S01E02 AAC2.0.mkv", NameCleaner.clean("Serie.S01E02.AAC2.0.mkv"))
    }

    @Test fun advertsGoAway() {
        assertEquals("Film 2021 FRENCH.avi", NameCleaner.clean("www.Torrent9.com - Film.2021.FRENCH.avi"))
        assertEquals("Album complet.zip", NameCleaner.clean("[www.site-dl.org] Album complet.zip"))
        assertEquals("Livre.epub", NameCleaner.clean("Livre - www.ebooks.net.epub"))
    }

    @Test fun customRules() {
        val rules = listOf(NameCleaner.Rule("VOSTFR", "VOST"), NameCleaner.Rule("\\s*\\[[^]]*]$", "", regex = true))
        assertEquals("Anime 01 VOST.mkv", NameCleaner.clean("Anime.01.VOSTFR.[ABCD1234].mkv", rules))
    }

    @Test fun neverEmptyNorHidden() {
        assertEquals("www site com.mkv", NameCleaner.clean("www.site.com.mkv"))
        assertEquals(".nomedia", NameCleaner.clean(".nomedia"))
        assertEquals("abc", NameCleaner.clean("abc"))
        assertEquals("bad rule.txt", NameCleaner.clean("bad rule.txt", listOf(NameCleaner.Rule("(", "", regex = true))))
    }
}
