package fr.lillite.partage.core

import fr.lillite.partage.core.feed.ReleaseInfo
import fr.lillite.partage.core.media.SubtitleVtt
import fr.lillite.partage.core.trackers.TrackerLists
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class TagTextTest {
    @Test
    fun theResultIsTheOneOfReplace() {
        val tag = Regex("<[^>]+>")
        val parts = listOf("<", ">", "<b>", "</b>", "a", " ", "<>", "\n", "<<")
        val random = Random(74)
        repeat(20_000) {
            val text = List(random.nextInt(0, 10)) { parts.random(random) }.joinToString("")
            assertEquals(text, tag.replace(text, " "), tag.replaceClosed(text, ">", " "))
        }
    }

    @Test
    fun theGroupOfATitleIsTheOneReadBefore() {
        val before = Regex("""-([A-Za-z0-9][A-Za-z0-9_.]{1,30})(?:\.(?:mkv|mp4|avi|torrent|nzb))?\s*(?:\[[^\]]*\])?\s*$""")
        val parts = listOf("-", "ab", "GRP", ".mkv", ".", " ", "[", "]", "[x]", "12", "\n", "_")
        val random = Random(75)
        var found = 0
        repeat(100_000) {
            val title = List(random.nextInt(0, 10)) { parts.random(random) }.joinToString("")
            val group = before.find(title.trim())?.groupValues?.get(1)?.removeSuffix(".")?.takeIf { g -> !g.all { it.isDigit() } }
            if (group != null) found++
            assertEquals(title, group, ReleaseInfo.parse(title).group)
        }
        assertTrue("$found titres avec un groupe", found > 1_000)
    }

    @Test
    fun aSubtitleWithAnImpossibleHourIsLeftOut() {
        val ass = "[Events]\nDialogue: 0,99999999999999999999:00:01.00,99999999999999999999:00:02.00,D,,0,0,0,,a\n" +
            "Dialogue: 0,0:00:01.00,0:00:02.00,D,,0,0,0,,b"
        assertEquals(listOf("WEBVTT", "", "00:00:01.000 --> 00:00:02.000", "b"), SubtitleVtt.fromAss(ass).trim().lines())
    }

    @Test(timeout = 10_000)
    fun longTextsAreReadQuickly() {
        listOf("<", "<a ", "{", "<font ", "<b ", "-ab[").forEach { piece ->
            val text = piece.repeat(60_000)
            TrackerLists.parseHtml(text)
            ReleaseInfo.parse(text)
            SubtitleVtt.fromSrt(text)
            SubtitleVtt.fromAss("[Events]\nDialogue: 0,0:00:01.00,0:00:02.00,D,,0,0,0,,$text")
        }
        ReleaseInfo.parse("x-ab" + " ".repeat(60_000) + "x")
    }
}
