package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.HitMark
import fr.lillite.partage.core.index.IndexQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** RS-60, RS-62, RS-63, RS-71: the lot 14 rules as the DHT index applies them (memory store here; SQLite in core). */
class IndexQualityLot14Test {
    private fun h(i: Int) = "%040x".format(i)
    private fun dir() = Files.createTempDirectory("lot14").toFile()
    private fun index() = DhtIndex(File(dir(), "i.jsonl"), disk = null)

    @Test fun rs60QuotaPerNodeAndPerBlock() {
        val q = SampleQuota(perNode = 3, perBlock = 5, windowMs = 1_000)
        repeat(3) { assertTrue(q.take("203.0.113.7", now = 0)) }
        assertFalse(q.take("203.0.113.7", now = 0)) // this node is over its quota
        assertTrue(q.take("203.0.113.8", now = 0))
        assertTrue(q.take("203.0.113.9", now = 0))
        assertFalse(q.take("203.0.113.10", now = 0)) // the same /24 is over its quota
        assertTrue(q.take("198.51.100.1", now = 0)) // another block is not touched
        assertTrue(q.take("203.0.113.7", now = 1_000)) // a new window
    }

    @Test fun rs60BlocksOfIpv4AndIpv6() {
        assertEquals("203.0.113/24", SampleQuota.blockOf("203.0.113.77"))
        assertEquals("203.0.113/24", SampleQuota.blockOf("/203.0.113.1"))
        assertEquals(SampleQuota.blockOf("2001:db8:1:2::1"), SampleQuota.blockOf("2001:db8:1:ffff::9"))
        assertTrue(SampleQuota.blockOf("2001:db8:1::1") != SampleQuota.blockOf("2001:db8:2::1"))
        assertNull(SampleQuota.blockOf("router.example.org")) // a name: never looked up
    }

    @Test fun rs60AbsurdNamesNeverEnterTheIndex() {
        val idx = index()
        assertFalse(idx.add(DhtEntry(h(1), "\u0001\u0002 poison", 10, 1)))
        assertFalse(idx.add(DhtEntry(h(2), "x".repeat(IndexQuality.MAX_NAME + 1), 10, 1)))
        assertFalse(idx.add(DhtEntry(h(3), "@@@@", 10, 1)))
        assertEquals(3L, idx.refused.get())
        assertTrue(idx.add(DhtEntry(h(4), "Sintel", 10, 1)))
        assertEquals(1, idx.size)
    }

    @Test fun rs62VersionsAreShownAsOneResult() {
        val idx = index()
        val mb = 1L shl 20
        assertTrue(idx.add(DhtEntry(h(1), "Sintel", 900 * mb, 1, listOf("Sintel/Sintel.mkv"), seen = 2, kind = "MOVIE")))
        assertTrue(idx.add(DhtEntry(h(2), "Sintel v2", 900 * mb, 1, listOf("Sintel v2/Sintel.mkv"), seen = 1, kind = "MOVIE")))
        idx.setSwarm(h(1), 20, 0)
        val found = idx.search("sintel")
        assertEquals(1, found.size)
        val hits = found.single().toHits("Index DHT local")
        assertEquals(2, hits.size)
        assertEquals(1, hits.map { it.groupKey }.distinct().size) // one key: one result in the search
        assertEquals(hits[0].id?.key, hits[0].groupKey)
    }

    @Test fun rs63DeadEntryIsMarkedAndKept() {
        val idx = index()
        assertTrue(idx.add(DhtEntry(h(1), "Sintel", 900L shl 20, 1, listOf("Sintel.mkv"), kind = "MOVIE")))
        repeat(IndexQuality.DEAD_AFTER) { idx.setSwarm(h(1), 0, 0, at = 100L + it) }
        val e = idx.get(h(1))!!
        assertEquals(IndexQuality.DEAD_AFTER, e.deadScrapes)
        assertEquals(100L, e.deadSince)
        assertTrue(HitMark.DEAD in e.toHit("Index DHT local")!!.check.marks)
        idx.setSwarm(h(1), 1, 0, at = 200)
        assertFalse(HitMark.DEAD in idx.get(h(1))!!.toHit("Index DHT local")!!.check.marks)
    }

    @Test fun rs69TouchAndStalestInMemory() {
        val idx = index()
        idx.add(DhtEntry(h(1), "Sintel", 10, 1, seen = 5))
        idx.add(DhtEntry(h(2), "Tears of Steel", 10, 1, seen = 6))
        assertEquals(1, idx.touch(listOf(h(1)), at = 50))
        assertEquals(50L, idx.get(h(1))!!.seen)
        idx.setSwarm(h(2), 1, 0, at = 7)
        assertEquals(listOf(h(1), h(2)), idx.stalest(10, before = 100))
    }

    @Test fun rs71MemoryIndexExportsACsvTheImporterReads() {
        val idx = index()
        idx.add(DhtEntry(h(1), "Sintel; « édition » \"spéciale\"", 10, 1, seen = 5_000))
        val out = File(dir(), "export.csv")
        assertEquals(1, idx.exportTo(out))
        val back = fr.lillite.partage.core.index.IndexImport.csv(out.inputStream()).toList()
        assertEquals(listOf(h(1)), back.map { it.hash })
        assertEquals("Sintel; « édition » \"spéciale\"", back.single().name)
    }
}
