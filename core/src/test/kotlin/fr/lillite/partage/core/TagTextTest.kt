package fr.lillite.partage.core

import fr.lillite.partage.core.media.SubtitleVtt
import fr.lillite.partage.core.trackers.TrackerLists
import org.junit.Assert.assertEquals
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
            assertEquals(text, tag.replace(text, " "), tag.replaceClosed(text, '>', " "))
        }
    }

    @Test(timeout = 10_000)
    fun longTextsAreReadQuickly() {
        listOf("<", "<a ", "{", "<font ", "<b ").forEach { piece ->
            val text = piece.repeat(60_000)
            TrackerLists.parseHtml(text)
            SubtitleVtt.fromSrt(text)
            SubtitleVtt.fromAss("[Events]\nDialogue: 0,0:00:01.00,0:00:02.00,D,,0,0,0,,$text")
        }
    }
}
