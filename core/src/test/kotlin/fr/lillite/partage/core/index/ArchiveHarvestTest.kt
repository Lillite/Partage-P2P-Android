package fr.lillite.partage.core.index

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.URLDecoder
import java.nio.file.Files

class ArchiveHarvestTest {
    private val dir: File = Files.createTempDirectory("ia").toFile()

    private fun field(name: String, value: String) = ""","$name":"$value""""

    private fun item(id: String, hash: String?, title: String? = null) =
        """{"identifier":"$id"${hash?.let { field("btih", it) } ?: ""}${title?.let { field("title", it) } ?: ""},"item_size":1234,"mediatype":"movies","addeddate":"2020-05-01T10:00:00Z"}"""

    private fun page(items: List<String>, cursor: String?) =
        """{"items":[${items.joinToString(",")}],"count":${items.size}${cursor?.let { field("cursor", it) } ?: ""},"total":3}"""

    /** A fake Internet Archive: two pages, then only the items added since a day. */
    private class FakeArchive(val pages: Map<String?, String>) {
        val calls = mutableListOf<String>()
        fun get(url: String): String {
            calls += URLDecoder.decode(url, "UTF-8")
            val cursor = Regex("[?&]cursor=([^&]+)").find(url)?.groupValues?.get(1)?.let { URLDecoder.decode(it, "UTF-8") }
            return pages[cursor] ?: error("page inconnue $cursor")
        }
    }

    @Test fun rs101ItReadsEveryPageKeepsTheHashesAndCountsTheItemsWithoutTorrent() {
        val h1 = "A".repeat(40)
        val h2 = "b".repeat(40)
        val fake = FakeArchive(mapOf(null to page(listOf(item("film1", h1, "Un film"), item("sans", null)), "c2"), "c2" to page(listOf(item("film2", h2)), null)))
        var now = 0L
        val ia = ArchiveHarvest(fake::get, ArchiveState(File(dir, "s.json")), clock = { now }, sleep = { now += it })
        val pages = ia.pages("feature_films").toList()
        assertEquals(2, pages.size)
        assertEquals(listOf(h1.lowercase(), h2), pages.flatMap { p -> p.torrents.map { it.hash } })
        assertEquals("Un film", pages[0].torrents[0].name)
        assertEquals("le titre manque : l'identifiant", "film2", pages[1].torrents[0].name)
        assertEquals("MOVIE", pages[0].torrents[0].kind)
        assertEquals(1234L, pages[0].torrents[0].size)
        assertEquals(1, pages[0].withoutTorrent)
        assertTrue(fake.calls[0].contains("q=collection:feature_films") && fake.calls[0].contains("btih"))
        assertTrue(fake.calls[1].endsWith("cursor=c2"))
    }

    @Test fun rs101AtMostOneCallASecond() {
        val fake = FakeArchive(mapOf(null to page(listOf(item("a", "1".repeat(40))), "x"), "x" to page(listOf(item("b", "2".repeat(40))), "y"), "y" to page(emptyList(), null)))
        var now = 10_000L
        val at = mutableListOf<Long>()
        val ia = ArchiveHarvest({
            at += now
            fake.get(it)
        }, ArchiveState(File(dir, "p.json")), clock = { now }, sleep = { now += it })
        ia.pages("etree").forEach { now += 200 } // writing a page takes 0,2 s
        assertEquals(3, at.size)
        at.zipWithNext().forEach { (a, b) -> assertTrue("écart ${b - a} ms", b - a >= ArchiveHarvest.GAP_MS) }
    }

    @Test fun rs101ACutHarvestGoesOnAtItsPageAndAFinishedOneAsksOnlyTheNewOnes() {
        val state = File(dir, "r.json")
        val fake = FakeArchive(mapOf(null to page(listOf(item("a", "1".repeat(40))), "c2"), "c2" to page(listOf(item("b", "2".repeat(40))), null)))
        val day = 1_700_000_000_000L
        // cut after the first page was written and the second asked for: the cursor moved on
        val first = ArchiveHarvest(fake::get, ArchiveState(state), clock = { day }, sleep = {}).pages("etree").iterator()
        first.next()
        first.next()
        assertEquals("c2", ArchiveState(state).of("etree").cursor)
        // a new pass goes on at that page, then is done
        val again = ArchiveHarvest(fake::get, ArchiveState(state), clock = { day + 86_400_000L * 3 }, sleep = {}).pages("etree").toList()
        assertEquals(1, again.size)
        val done = ArchiveState(state).of("etree")
        assertNull(done.cursor)
        val weekBefore = ArchiveHarvest.day(day - 7 * 86_400_000L)
        assertEquals("une semaine avant le jour où la passe a commencé", weekBefore, done.since)
        fake.calls.clear()
        ArchiveHarvest(fake::get, ArchiveState(state), clock = { day }, sleep = {}).pages("etree").toList()
        assertTrue(fake.calls[0], fake.calls[0].contains("addeddate:[$weekBefore TO *]"))
    }

    @Test fun rs101AnErrorOfTheApiAndABadCollectionNameAreRefused() {
        assertTrue(runCatching { ArchiveHarvest.parse("""{"error":"bad query"}""", 0) }.exceptionOrNull()?.message.orEmpty().contains("bad query"))
        assertFalse(ArchiveHarvest.validCollection("a b&q=x"))
        assertTrue(ArchiveHarvest.validCollection("opensource_movies"))
        assertTrue(runCatching { ArchiveHarvest.url("x&y", null, null) }.isFailure)
        // a field given as a list
        val p = ArchiveHarvest.parse("""{"items":[{"identifier":["z"],"btih":["${"c".repeat(40)}"],"mediatype":"audio","title":"Les Misérables"}]}""", 0, "librivoxaudio")
        assertEquals("le titre ne le dit pas : la collection", "AUDIOBOOK", p.torrents.single().kind)
        assertNull(p.cursor)
        assertEquals("https://archive.org/download/z/z_archive.torrent", p.links["c".repeat(40)])
        assertEquals("MUSIC", ArchiveHarvest.parse("""{"items":[{"identifier":"gd1977","btih":"${"d".repeat(40)}","mediatype":"etree"}]}""", 0, "etree").torrents.single().kind)
    }

    @Test fun rs101ARefusedCursorStartsThePassAgainAndAStopSpendsNoCall() {
        val state = File(dir, "x.json")
        ArchiveState(state).put("etree", ArchiveState.Mark(cursor = "vieux", since = "2026-01-01", passStarted = "2026-12-01"))
        val fake = FakeArchive(mapOf(null to page(listOf(item("a", "1".repeat(40))), null)))
        assertTrue(runCatching { ArchiveHarvest(fake::get, ArchiveState(state), sleep = {}).pages("etree").toList() }.isFailure)
        val after = ArchiveState(state).of("etree")
        assertNull("curseur oublié", after.cursor)
        assertEquals("2026-01-01", after.since)
        assertEquals(1, ArchiveHarvest(fake::get, ArchiveState(state), sleep = {}).pages("etree").count())
        fake.calls.clear()
        assertTrue(runCatching { ArchiveHarvest(fake::get, ArchiveState(state), sleep = {}).pages("etree") { true }.toList() }.exceptionOrNull() is java.util.concurrent.CancellationException)
        assertEquals(0, fake.calls.size)
    }
}
