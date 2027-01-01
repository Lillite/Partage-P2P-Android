package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** RS-32: the live feed filtered by words and category, as the search filters. */
class LiveFeedFilterTest {
    private fun hit(title: String) = SearchHit(title, 1L shl 30, "magnet:?xt=urn:btih:" + "a".repeat(40), NetworkId.BITTORRENT, "DHT", null)

    private fun shown(filter: LiveFeedFilter, vararg titles: String) = titles.filter { filter.matches(hit(it)) }

    @Test fun rs32EveryWordMustBeginAWordOfTheName() {
        val f = LiveFeedFilter("sintel 1080")
        assertEquals(listOf("Sintel.2010.1080p.mkv"), shown(f, "Sintel.2010.1080p.mkv", "Sintel 720p", "Big Buck Bunny 1080p"))
        // accents and case do not matter
        assertTrue(LiveFeedFilter("eleve").matches(hit("L'Élève (2024)")))
    }

    @Test fun rs32AMinusWordLeavesOut() {
        val f = LiveFeedFilter("debian -netinst")
        assertEquals(listOf("debian-13-dvd.iso"), shown(f, "debian-13-dvd.iso", "debian-13-netinst.iso"))
        // exclusions alone are enough
        assertEquals(listOf("ubuntu.iso"), shown(LiveFeedFilter("-debian"), "ubuntu.iso", "debian.iso"))
    }

    @Test fun rs32AWordWithPunctuationIsItsWords() {
        assertEquals(listOf("Spider-Man.2002.mkv"), shown(LiveFeedFilter("spider-man"), "Spider-Man.2002.mkv", "Spider.Woman.mkv"))
        assertTrue(LiveFeedFilter("l'eleve").matches(hit("L'Élève")))
        // an exclusion of several words is that phrase
        assertEquals(listOf("X.Files.S01", "Men.In.Black"), shown(LiveFeedFilter("-x-men"), "X.Men.2000", "X.Files.S01", "Men.In.Black"))
    }

    @Test fun rs32TheCallersWordsAreUsed() {
        val f = LiveFeedFilter("sintel")
        assertTrue(f.matches(hit("autre"), LiveFeedFilter.wordsOf("Sintel 2010")))
        assertFalse(f.matches(hit("Sintel"), LiveFeedFilter.wordsOf("autre")))
    }

    @Test fun rs32TheCategoryIsReadAsTheSearchReadsIt() {
        val video = LiveFeedFilter(category = Category.VIDEO)
        // by the extension, else by what the release name says; a name that says nothing is kept
        assertTrue(video.matches(hit("Sintel.mkv")))
        assertFalse(video.matches(hit("album.flac")))
        assertTrue(video.matches(hit("Some.Show.S01E02.1080p.WEB")))
        assertTrue(video.matches(hit("unknown name")))
        assertFalse(LiveFeedFilter("sintel", Category.AUDIO).matches(hit("Sintel.mkv")))
    }

    @Test fun rs32NoFilterShowsEverything() {
        val f = LiveFeedFilter("   ")
        assertTrue(f.empty)
        assertTrue(f.matches(hit("anything")))
        assertFalse(LiveFeedFilter("-").let { !it.empty && !it.matches(hit("x")) })
    }

    @Test fun rs174AWordWrittenWithoutSpacesIsFoundInsideAWord() {
        // Chinese: the title is often one word of the name
        assertEquals(listOf("流浪地球2.2023.1080p.mkv"), shown(LiveFeedFilter("地球"), "流浪地球2.2023.1080p.mkv", "三体.S01.mkv"))
        // Japanese and Thai
        assertTrue(LiveFeedFilter("進撃").matches(hit("[字幕]アニメ進撃の巨人.mkv")))
        assertTrue(LiveFeedFilter("ฟ้า").matches(hit("หนังฟ้าใหม่.2024.mp4")))
        // an exclusion in those alphabets leaves out the names that hold it anywhere
        assertEquals(listOf("三体.S01.mkv"), shown(LiveFeedFilter("-地球"), "流浪地球2.mkv", "三体.S01.mkv"))
        // Latin and Cyrillic keep the start of a word
        assertFalse(LiveFeedFilter("tel").matches(hit("Sintel.2010.mkv")))
        assertFalse(LiveFeedFilter("ровск").matches(hit("Петровский.2020.mkv")))
        assertTrue(LiveFeedFilter("петров").matches(hit("Петровский.2020.mkv")))
    }
}
