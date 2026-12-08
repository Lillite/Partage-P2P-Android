package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.SearchQuery
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.io.File

class DhtIndexTest {
    private fun h(i: Int) = "%040x".format(i)

    @Test fun searchPersistAndCompact() = runBlocking {
        val f = File(Files.createTempDirectory("dhtidx").toFile(), "i.jsonl")
        val idx = DhtIndex(f, maxEntries = 10)
        assertTrue(idx.add(DhtEntry(h(1), "Le Fabuleux Destin d'Amélie Poulain 1080p", 4_000_000_000, 2, listOf("Amelie/film.mkv", "Amelie/sous-titres.srt"), seen = 1)))
        assertFalse(idx.add(DhtEntry(h(1), "doublon", 1, 1)))
        assertEquals(1, idx.search("amelie 1080P").size)
        assertEquals(1, idx.search("sous titres").size) // found through a file path
        assertEquals(0, idx.search("amelie 720p").size)

        val hits = DhtIndexSource(idx).search(SearchQuery("fabuleux")).toList()
        assertTrue(hits.single().link.startsWith("magnet:?xt=urn:btih:${h(1)}"))

        assertEquals(1, DhtIndex(f).size) // reloaded from disk
        for (i in 2..12) idx.add(DhtEntry(h(i), "torrent $i", 1, 1, seen = i.toLong()))
        assertTrue(idx.size <= 10)
        assertTrue(h(12) in idx)
        assertFalse(h(1) in idx) // oldest dropped
        assertEquals(idx.size, DhtIndex(f, maxEntries = 10).size)
    }
}
