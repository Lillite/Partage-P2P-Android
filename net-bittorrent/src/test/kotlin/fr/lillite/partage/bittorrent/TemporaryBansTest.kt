package fr.lillite.partage.bittorrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** LD-45: who is kept out for a while, why, and until when. */
class TemporaryBansTest {
    private var t = 1_000_000L
    private val bans = TemporaryBans { t }

    @Test fun theListTellsWhoWhyAndUntilWhen() {
        assertTrue(bans.add("9.9.9.9", "prend sans donner"))
        t += 1000
        assertTrue(bans.add("2001:db8::1", "client de la liste"))
        assertEquals(
            listOf(TemporaryBan("2001:db8::1", "client de la liste", t + 3 * 3_600_000), TemporaryBan("9.9.9.9", "prend sans donner", t - 1000 + 3 * 3_600_000)),
            bans.list(),
        )
        assertFalse("déjà banni : le filtre n'a pas à être refait", bans.add("9.9.9.9", "prend sans donner"))
    }

    @Test fun aLiftedBanDoesNotComeBackBeforeItsEnd() {
        bans.add("9.9.9.9", "a")
        bans.lift("9.9.9.9")
        t += 3 * 3_600_000
        assertFalse(bans.add("9.9.9.9", "a"))
        assertTrue(bans.list().isEmpty())
        t += 1
        assertTrue(bans.add("9.9.9.9", "a"))
    }

    @Test fun aBanEndsByItselfOrWhenLifted() {
        bans.add("9.9.9.9", "a")
        bans.add("8.8.8.8", "b")
        assertTrue(bans.lift("8.8.8.8"))
        assertFalse(bans.lift("8.8.8.8"))
        assertFalse(bans.dropEnded())
        t += 3 * 3_600_000 + 1
        assertTrue("terminé : plus affiché", bans.list().isEmpty())
        assertTrue(bans.dropEnded())
        assertTrue(bans.addresses.isEmpty())
    }
}
