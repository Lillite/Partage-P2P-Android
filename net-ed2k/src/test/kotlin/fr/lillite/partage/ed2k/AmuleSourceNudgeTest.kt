package fr.lillite.partage.ed2k

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ticket #157 : la relance de sources d'AmuleSourceNudge ne vise que « aucune source du tout ». */
class AmuleSourceNudgeTest {
    // "show dl" of the CI run that failed (PR 150, c53be9c)
    private val dropped = """
        |This is amulecmd 2.3.3
        | > 471A7AF469BFF1BD0FA0440F35ECCA28 notes.txt
        | > 	 [0.0%]    0/   0          - Waiting - 002.part.met - Auto [Hi]
    """.trimMargin()

    // the same file while we are still an A4AF source of it ("+01"), then a real one
    private val a4af = """
        | > 471A7AF469BFF1BD0FA0440F35ECCA28 notes.txt
        | > 	 [0.0%]    0/   0 +01      - Waiting - 002.part.met - Auto [Hi]
        | > B471875AB6072E2AAB5BA550421EA758 envoi.bin
        | > 	 [83.4%]    1/   1 +01 (01) - Downloading - 001.part.met - Auto [Hi] - 683.35 kB/s
    """.trimMargin()
    private val source = " > 471A7AF469BFF1BD0FA0440F35ECCA28 notes.txt\n > \t [0.0%]    0/   2          - Waiting - 002.part.met - Auto [Hi]"

    @Test fun aFileLeftWithNoSourceAtAllIsSeen() {
        assertTrue(AmuleSourceNudge.hasNoSource(dropped, "notes.txt"))
        assertFalse("source A4AF : rien à faire", AmuleSourceNudge.hasNoSource(a4af, "notes.txt"))
        assertFalse(AmuleSourceNudge.hasNoSource(source, "notes.txt"))
        assertFalse("fichier absent (terminé)", AmuleSourceNudge.hasNoSource(a4af.lines().drop(2).joinToString("\n"), "notes.txt"))
        assertFalse(AmuleSourceNudge.hasNoSource(a4af, "envoi.bin"))
    }

    @Test fun theLinkIsAddedAgainOnlyAfterTheWait() {
        var shown = dropped
        val sent = mutableListOf<String>()
        val console: (String) -> String = { cmd ->
            sent += cmd
            if (cmd == "show dl") shown else ""
        }
        val nudge = AmuleSourceNudge("notes.txt", { "ed2k://|file|notes.txt|3|00|/" }, console)
        assertFalse(nudge.check(now = T0)) // first sight
        assertFalse(nudge.check(now = T0 + 10_000)) // 10 s without a source
        assertTrue(nudge.check(now = T0 + 20_000)) // 20 s: the link again
        assertEquals("add ed2k://|file|notes.txt|3|00|/", sent.last())
        shown = a4af
        assertFalse(nudge.check(now = T0 + 30_000))
        shown = dropped
        assertFalse("le délai repart de zéro", nudge.check(now = T0 + 40_000))
        assertFalse(nudge.check(now = T0 + 50_000))
        assertTrue(nudge.check(now = T0 + 60_000))
        assertEquals(2, nudge.nudges)
        var t = T0 + 60_000
        repeat(10) {
            t += 20_000
            nudge.check(now = t)
        }
        assertEquals("au plus ${AmuleSourceNudge.MAX_NUDGES} relances", AmuleSourceNudge.MAX_NUDGES, nudge.nudges)
        assertEquals("show dl", sent.first()) // aMule is looked at before anything is added
    }

    private companion object {
        const val T0 = 1_000_000L
    }
}
