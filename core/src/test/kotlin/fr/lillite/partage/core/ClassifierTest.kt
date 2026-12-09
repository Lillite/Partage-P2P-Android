package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClassifierTest {
    private fun c(n: String, files: List<Classifier.File>? = null) = Classifier.classify(n, files)

    @Test fun movies() {
        val r = c("Dune.Part.Two.2024.MULTi.TRUEFRENCH.1080p.BluRay.x265.HDR-GROUP")
        assertEquals(ContentKind.MOVIE, r.kind)
        assertEquals("Dune Part Two", r.baseTitle)
        assertEquals(2024, r.year)
        assertEquals(1080, r.resolution)
        assertEquals("BluRay", r.source)
        assertEquals("x265", r.codec)
        assertTrue(r.hdr)
        assertTrue(r.multi)
        assertEquals("TRUEFRENCH", r.frenchTag)
        assertTrue("fr" in r.languages)
        assertEquals("GROUP", r.releaseGroup)
        val odyssey = c("2001 A Space Odyssey (1968) 2160p UHD WEB-DL")
        assertEquals(1968, odyssey.year)
        assertEquals(2160, odyssey.resolution)
        assertEquals("WEB-DL", odyssey.source)
        assertEquals(ContentKind.MOVIE, odyssey.kind)
        assertEquals(ContentKind.MOVIE, c("Le Fabuleux Destin d'Amélie Poulain 2001 VFF 720p HDTV XviD").kind)
    }

    @Test fun shows() {
        val r = c("The.Office.US.S02E05-06.720p.WEB-DL.x264")
        assertEquals(ContentKind.TV_SHOW, r.kind)
        assertEquals(mapOf(2 to setOf(5, 6)), r.episodes)
        assertEquals("S02E05-06", r.episodesLabel)
        assertEquals("The Office US", r.baseTitle)
        assertEquals("S01-S03", c("Breaking Bad S01-S03 COMPLETE 1080p").episodesLabel)
        assertEquals("S02", c("Kaamelott Saison 2 FRENCH DVDRIP").episodesLabel)
        assertEquals("S01E13", c("Dark 1x13 VOSTFR WEBRip").episodesLabel)
        val anime = c("[SubsPlease] Frieren - 12 (1080p) [ABCD1234].mkv")
        assertEquals(ContentKind.TV_SHOW, anime.kind)
        assertEquals("S01E12", anime.episodesLabel)
        assertEquals("SubsPlease", anime.releaseGroup)
        assertEquals(ContentKind.TV_SHOW, c("Friends Intégrale VF").kind)
    }

    @Test fun otherKinds() {
        assertEquals(ContentKind.MUSIC, c("Daft Punk - Discography 1997-2013 (FLAC)").kind)
        assertEquals(ContentKind.MUSIC, c("Artist - Album (2020) [MP3 320 kbps]").kind)
        assertEquals(ContentKind.AUDIOBOOK, c("Stephen King - It (Unabridged) Audiobook").kind)
        assertEquals(ContentKind.EBOOK, c("Victor Hugo - Les Misérables.epub").kind)
        assertEquals(ContentKind.GAME, c("Cyberpunk 2077 v2.1 [FitGirl Repack]").kind)
        assertEquals(ContentKind.SOFTWARE, c("VLC media player 3.0.21 x64 Portable").kind)
        assertEquals(ContentKind.SOFTWARE, c("ubuntu-24.04-desktop-amd64.iso").kind)
        assertEquals(ContentKind.UNKNOWN, c("Some random folder").kind)
        // files decide when known
        val files = listOf(Classifier.File("Book/ch01.mp3", 40L shl 20), Classifier.File("Book/ch02.mp3", 40L shl 20), Classifier.File("cover.jpg", 1 shl 16))
        assertEquals(ContentKind.AUDIOBOOK, c("Narrated by X - Some Book", files).kind)
        assertEquals(ContentKind.MUSIC, c("Some Band - Live", files).kind)
    }

    @Test fun bannedNamesAreFlagged() {
        assertTrue(c("something pthc something").banned)
        assertFalse(c("The Pirates of the Caribbean").banned)
    }

    @Test fun twoLetterLanguageCodesOnlyInTheTechnicalPart() {
        assertFalse("it" in c("It Follows 2014 1080p BluRay").languages)
        assertTrue("en" in c("Movie 2014 1080p ENG ITA BluRay").languages)
        assertTrue("it" in c("Movie 2014 1080p ENG ITA BluRay").languages)
    }
}
