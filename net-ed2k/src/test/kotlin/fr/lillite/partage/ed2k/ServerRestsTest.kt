package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** SV-37: how long a server that refuses us is left alone. */
class ServerRestsTest {
    private val root: File = Files.createTempDirectory("repos").toFile()
    private val file = File(root, "repos.tsv")
    private val t0 = System.currentTimeMillis()
    private val minute = 60_000L

    @After fun tearDown() { root.deleteTree() }

    @Test fun restsGrowThenTheAppStops() {
        val rests = ServerRests(file)
        val waits = listOf(2L, 30L, 120L, 1440L)
        for (w in waits) {
            rests.refused("a:1", RefusalKind.REFUSED, t0)
            assertTrue(rests.resting("a:1", t0 + w * minute - 1))
            assertFalse(rests.resting("a:1", t0 + w * minute))
        }
        assertTrue(rests.refused("a:1", RefusalKind.REFUSED, t0).stopped)
        assertTrue(rests.resting("a:1", t0 + 365L * 1440 * minute))
        rests.clear("a:1")
        assertFalse(rests.resting("a:1", t0))
    }

    @Test fun aSilentServerIsTriedAgainOnceADay() {
        val rests = ServerRests(null)
        repeat(20) { rests.refused("a:1", RefusalKind.SILENT, t0) }
        assertFalse(rests["a:1"]!!.stopped)
        assertFalse(rests.resting("a:1", t0 + 1440 * minute))
    }

    @Test fun onlyRefusalsThatAreSureStopTheApp() {
        val rests = ServerRests(file)
        // down for days, then full once: not given up
        repeat(6) { rests.refused("a:1", RefusalKind.SILENT, t0) }
        assertFalse(rests.refused("a:1", RefusalKind.REFUSED, t0).stopped)
        // closed by who knows what (a captive portal): rests, never given up
        repeat(8) { rests.refused("b:2", RefusalKind.REFUSED, t0, sure = false) }
        assertFalse(rests["b:2"]!!.stopped)
        assertTrue("deux heures après beaucoup de refus douteux", rests.resting("b:2", t0 + 119 * minute))
        assertFalse(rests.resting("b:2", t0 + 120 * minute))
        repeat(6) { rests.refused("e:5", RefusalKind.REFUSED, t0, sure = false) }
        assertFalse("trente minutes au plus", rests.resting("e:5", t0 + 30 * minute))
        rests.refused("c:3", RefusalKind.BANNED, t0)
        rests.save()
        // another network: only what the servers did for sure is kept
        ServerRests(file).apply {
            networkChanged()
            assertEquals(setOf("a:1", "c:3"), all().map { it.id }.toSet())
        }
        // refused long ago: counted from one again
        assertEquals(1, rests.refused("a:1", RefusalKind.REFUSED, t0 + 10L * 1440 * minute).refusals)
    }

    @Test fun keptAfterARestartWithItsReason() {
        ServerRests(file).apply {
            refused("a:1", RefusalKind.BANNED, t0, "You are\tbanned")
            refused("b:2", RefusalKind.CUT, t0)
            save()
        }
        val again = ServerRests(file)
        assertTrue(again["a:1"]!!.stopped)
        assertEquals("You are banned", again["a:1"]!!.said)
        assertEquals(RefusalKind.CUT, again["b:2"]!!.kind)
        // a damaged line, or a date far ahead (clock moved back), never keeps a server away
        file.writeText(listOf("x", "", "c:3;1;${t0 + 9_000_000L * minute};CUT;", "d:4;z;z;CUT").joinToString(System.lineSeparator()).replace(';', Char(9)))
        val odd = ServerRests(file)
        assertFalse(odd.resting("c:3", t0 + 1441 * minute))
        assertNull(odd["d:4"])
    }

    @Test fun onlyARealBanIsTakenForOne() {
        listOf(
            "You are banned", "ERROR : You have been blacklisted from this server.", "Your IP is temporarily banned",
            "Your ip address has been blocked", "Your IP 1.2.3.4 is banned", "Your IP (1.2.3.4) has been banned.", "You've been banned",
            "ERROR: IP banned", "Vous êtes banni", "Votre adresse IP a été bloquée",
        ).forEach { assertTrue(it, ServerRests.saysBanned(it)) }
        listOf(
            "Welcome! Spammers will be banned.", "If you are banned, write to admin", "Fake files are blocked here",
            "Les tricheurs seront bannis", "You are not banned",
            "WARNING: you have blocked ports", "Your client has blocked ports, you get a LowID",
            "Share fakes and you get banned", "Your client is not blocked", "Vous êtes jamais banni", "Bienvenue", "Do not ask why you were kicked",
        ).forEach { assertFalse(it, ServerRests.saysBanned(it)) }
        assertTrue(ServerRests.explains("ERROR : too many connections from your address"))
        assertTrue(ServerRests.explains("Server is full"))
        assertFalse(ServerRests.explains("Welcome to the server, 12000 users online"))
    }
}
