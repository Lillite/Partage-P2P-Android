package fr.lillite.partage.core

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class SearchReachTest {
    private fun hit(title: String, vararg origins: String) = MergedHit(
        key = title, title = title, size = 1, links = emptyList(), networks = setOf(NetworkId.BITTORRENT),
        origins = origins.toSet(), sources = 1, completeSources = 0, score = 0.0,
    )

    private fun snap(sources: Map<String, SourceState>, vararg hits: MergedHit) = SearchSnapshot(SearchQuery("x"), hits.toList(), sources)

    private fun line(r: SearchReach, name: String) = r.lines.value.first { it.name == name }

    @Test fun rs37EachSourceSaysWhatItGaveAndWhatItAloneGave() {
        val r = SearchReach(null)
        r.record(
            snap(
                mapOf("A" to SourceState.Done(2), "B" to SourceState.Done(1), "C" to SourceState.Done(0)),
                hit("1", "A", "B"), hit("2", "A"),
            ),
        )
        assertEquals(2L, line(r, "A").hits)
        assertEquals(1L, line(r, "A").onlyHere)
        assertEquals(0L, line(r, "B").onlyHere)
        assertEquals(Reach.ANSWERS, line(r, "C").reach)
        // what helps most comes first
        assertEquals("A", r.lines.value.first().name)
    }

    @Test fun rs37OneSilenceIsNotDeathThreeAre() {
        val r = SearchReach(null)
        r.record(snap(mapOf("S" to SourceState.Done(3))))
        r.record(snap(mapOf("S" to SourceState.TimedOut)))
        assertEquals(Reach.ANSWERS, line(r, "S").reach)
        r.record(snap(mapOf("S" to SourceState.TimedOut)))
        r.record(snap(mapOf("S" to SourceState.TimedOut)))
        assertEquals(Reach.MUTE, line(r, "S").reach)
        r.record(snap(mapOf("S" to SourceState.Failed("refusé"))))
        assertEquals(Reach.FAILING, line(r, "S").reach)
        r.record(snap(mapOf("S" to SourceState.Done(0))))
        assertEquals(Reach.ANSWERS, line(r, "S").reach)
        assertEquals(6, line(r, "S").asked)
        // a long-answering source, one silence: it still answers
        val k = SearchReach(null)
        repeat(3) { k.record(snap(mapOf("K" to SourceState.Done(1)))) }
        k.record(snap(mapOf("K" to SourceState.TimedOut)))
        assertEquals(Reach.ANSWERS, line(k, "K").reach)
        k.record(snap(mapOf("K" to SourceState.Failed("x"))))
        assertEquals(Reach.ANSWERS, line(k, "K").reach)
        k.record(snap(mapOf("K" to SourceState.TimedOut)))
        assertEquals(Reach.FAILING, line(k, "K").reach)
    }

    @Test fun rs37ASiteThatWantsACheckIsBlocked() {
        val r = SearchReach(null)
        r.record(snap(mapOf("S" to SourceState.Failed("Cloudflare", verifyUrl = "https://site.example/"))))
        assertEquals(Reach.BLOCKED, line(r, "S").reach)
        r.record(snap(mapOf("K" to SourceState.Failed("clé", settingsFor = "K"))))
        assertEquals(Reach.BLOCKED, line(r, "K").reach)
    }

    /** RS-218: a site whose results the user reads on its own page neither fails nor is blocked. */
    @Test fun rs218ASiteOnlyTheUserOpensIsNotCounted() {
        val r = SearchReach(null)
        r.record(snap(mapOf("P" to SourceState.Failed("page", verifyUrl = "https://site.example/?q=x", pageOnly = true))))
        assertTrue(r.lines.value.none { it.name == "P" })
    }

    @Test fun rs37NoAddressIsKept() {
        val r = SearchReach(null)
        r.record(snap(mapOf("P" to SourceState.Failed("HTTP 403 de https://tracker.example/api?passkey=abc, aussi 10.0.0.2:8080 et site.i2p"))))
        val m = line(r, "P").lastMessage!!
        assertFalse(m, "example" in m || "passkey" in m || "10.0.0.2" in m || ".i2p" in m)
        assertTrue(m.startsWith("HTTP 403"))
        listOf(
            """Unable to resolve host "tracker.prive.org": No address associated with hostname""",
            "Failed to connect to tracker.prive.org/1.2.3.4:443",
            "Hostname tracker.prive.org not verified",
            "refus de tracker.prive.org/announce.php?passkey=abcdef",
            "magnet:?xt=urn:btih:abc&tr=udp%3A%2F%2Ftracker.prive.org%3A80",
            "délai avec [2001:db8::1]:6881 et 2001:db8::2",
            "erreur authkey=zzz torrent_pass=yyy access_token=yyy",
            """réponse {"passkey":"zzz"} Authorization: Bearer yyy""",
            "GET /a1b2c3d4e5f6a7b8c9d0/announce 403",
            "tracker.forêt.prive.fr injoignable",
        ).forEach { raw ->
            val clean = SearchReach.withoutAddress(raw)
            assertFalse(clean, "prive" in clean || "abcdef" in clean || "2001" in clean || "1.2.3.4" in clean || "zzz" in clean || "yyy" in clean || "a1b2c3" in clean)
        }
        // plain words, codes, times, sizes, versions and the error's kind stay
        listOf("HTTP 403", "délai dépassé, réessayer à 12:30:45", "10.5 s", "HTTP/1.1 503", "version v2.0.1", "java.net.SocketTimeoutException: timeout", "1,5 Go")
            .forEach { assertEquals(it, SearchReach.withoutAddress(it)) }
        // an answer clears the old error
        r.record(snap(mapOf("P" to SourceState.Done(1))))
        assertNull(line(r, "P").lastMessage)
    }

    @Test fun rs37PastTheCapTheOldestGoNotTheDeadOnes() {
        var now = 0L
        val r = SearchReach(null) { now }
        repeat(SearchReach.MAX_LINES) { i ->
            now = i.toLong()
            r.record(snap(mapOf("S$i" to SourceState.Done(1)), hit("f$i", "S$i")))
        }
        now = 10_000
        r.record(snap(mapOf("Muet" to SourceState.TimedOut)))
        assertEquals(SearchReach.MAX_LINES, r.lines.value.size)
        assertTrue(r.lines.value.any { it.name == "Muet" })
        assertFalse(r.lines.value.any { it.name == "S0" })
    }

    @Test fun rs37ASilenceClearsTheOldError() {
        val r = SearchReach(null)
        r.record(snap(mapOf("S" to SourceState.Failed("HTTP 500"))))
        r.record(snap(mapOf("S" to SourceState.TimedOut)))
        assertNull(line(r, "S").lastMessage)
    }

    @Test fun rs37ASearchStillRunningCountsNothing() {
        val r = SearchReach(null)
        r.record(snap(mapOf("R" to SourceState.Running, "F" to SourceState.Fetching(3))))
        assertTrue(r.lines.value.isEmpty())
    }

    @Test fun rs37ANetworksPartsCountTooAndTheSourceKeepsItsCount() {
        val r = SearchReach(null)
        // eMule's results carry the server's or Kad's name, not the source's
        r.record(snap(mapOf("eMule" to SourceState.Done(2)), hit("1", "Kad"), hit("2", "Serveur X")))
        assertEquals(2L, line(r, "eMule").hits)
        assertEquals(1L, line(r, "Kad").onlyHere)
        assertEquals(Reach.ANSWERS, line(r, "Kad").reach)
    }

    @Test fun rs37KeptBetweenLaunchesAndForgotten() {
        val dir = createTempDirectory().toFile()
        val f = File(dir, "ou.json")
        SearchReach(f).record(snap(mapOf("A" to SourceState.Done(1)), hit("1", "A")))
        val again = SearchReach(f)
        assertEquals(1, line(again, "A").asked)
        again.clear()
        assertTrue(SearchReach(f).lines.value.isEmpty())
        // a broken file is an empty list, never a crash
        f.writeText("{pas du json")
        assertTrue(SearchReach(f).lines.value.isEmpty())
        dir.deleteTree()
    }
}
