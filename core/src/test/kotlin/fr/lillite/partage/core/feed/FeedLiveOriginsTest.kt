package fr.lillite.partage.core.feed

import fr.lillite.partage.core.FeedOrigin
import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** FX-27: an origin an update brings is turned on beside its network, once; a user's choice stays. */
class FeedLiveOriginsTest {
    private val all = FeedOrigin.entries.map { it.name }.toSet()

    @Test fun fx27TheServersComeOnBesideKadInAFileSavedBefore() {
        val old = FeedSettings(liveOrigins = setOf("DHT", "KAD", "SITES"), liveSince = mapOf("KAD" to 5L))
        val s = FeedLiveOrigins.adopt(old, now = 99L)
        assertTrue("ED2K" in s.liveOrigins)
        assertEquals(99L, s.liveSince["ED2K"])
        assertEquals(5L, s.liveSince["KAD"])
        assertEquals(all, s.liveOriginsKnown)
    }

    @Test fun fx27NothingComesOnForAUserWhoReadsNoEmuleOrigin() {
        val s = FeedLiveOrigins.adopt(FeedSettings(liveOrigins = setOf("DHT", "SITES")), now = 1L)
        assertFalse("ED2K" in s.liveOrigins)
        assertEquals(setOf("DHT", "SITES"), s.liveOrigins)
        assertEquals(all, s.liveOriginsKnown)
    }

    @Test fun fx27AnOriginTheUserTurnedOffStaysOff() {
        val known = FeedSettings(liveOrigins = setOf("KAD"), liveOriginsKnown = all)
        assertEquals(known, FeedLiveOrigins.adopt(known, now = 1L))
    }

    @Test fun fx27TheSitesTurnNothingOnByThemselves() {
        val s = FeedLiveOrigins.adopt(FeedSettings(liveOrigins = setOf("ARCHIVE")), now = 1L)
        assertEquals(setOf("ARCHIVE"), s.liveOrigins)
    }

    @Test fun fx27TheDiagnosticKnowsAnOriginIsOff() {
        val s = FeedSettings(liveOrigins = setOf("KAD"))
        assertTrue(FeedLiveOrigins.isOn(s, FeedOrigin.KAD))
        assertFalse(FeedLiveOrigins.isOn(s, FeedOrigin.ED2K))
    }

    @Test fun fx27AFreshInstallTurnsNothingOn() {
        val s = FeedLiveOrigins.adopt(FeedSettings(), now = 1L)
        assertTrue(s.liveOrigins.isEmpty())
        assertEquals(all, s.liveOriginsKnown)
    }

    @Test fun fx27TheBookTurnsTheServersOnOnceAndSavesIt() {
        val dir = Files.createTempDirectory("fx27").toFile()
        try {
            val f = File(dir, "flux.json")
            // a file written before FX-27: no liveOriginsKnown, Kad on, the servers never offered
            f.writeText("""{"liveOrigins":["KAD","DHT"],"liveSince":{"KAD":3}}""")
            val book = FeedBook(f) { 42L }
            assertTrue("ED2K" in book.settings.liveOrigins)
            assertTrue(f.readText().contains("liveOriginsKnown"))
            // the user turns it off: a new reading keeps it off
            book.update { it.copy(liveOrigins = it.liveOrigins - "ED2K", liveSince = it.liveSince - "ED2K") }
            assertFalse("ED2K" in FeedBook(f) { 43L }.settings.liveOrigins)
            // a fresh install writes no file at start
            val absent = File(dir, "absent.json")
            FeedBook(absent) { 1L }
            assertFalse(absent.exists())
        } finally {
            dir.deleteTree()
        }
    }
}
