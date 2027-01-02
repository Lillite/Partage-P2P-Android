package fr.lillite.partage.player

import fr.lillite.partage.core.media.ResumeBook
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** LG-5 : tant que « Reprendre à … » n'a pas de réponse, la place proposée n'est pas remplacée par le début du film. */
class ResumeAskedTest {
    private fun at(key: String, ms: Long) = ResumeBook.Entry(key = key, title = "", positionMs = ms, durationMs = 7_200_000, updatedAt = 1, source = "")

    @Test fun thePlaceOfferedIsKeptUntilTheAnswer() {
        val asked = ResumeOffer("film", 3_600_000)
        assertFalse(PlayerSaver.keeps(asked, at("film", 4_000)))
        assertTrue("plus loin que la place proposée", PlayerSaver.keeps(asked, at("film", 3_700_000)))
        assertTrue("un autre fichier", PlayerSaver.keeps(asked, at("autre", 4_000)))
        assertTrue("question répondue", PlayerSaver.keeps(null, at("film", 4_000)))
    }
}
