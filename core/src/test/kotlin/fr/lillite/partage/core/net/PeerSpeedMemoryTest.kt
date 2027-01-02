package fr.lillite.partage.core.net

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** CX-22: bounded and persistent memory of each peer's speed for each file. */
class PeerSpeedMemoryTest {
    @Test fun fastestFirstPerFile() {
        val m = PeerSpeedMemory()
        m.record("a", "1.1.1.1:1", 100)
        m.record("a", "2.2.2.2:2", 900)
        m.record("a", "3.3.3.3:3", 500)
        m.record("b", "4.4.4.4:4", 5_000)
        assertEquals(listOf("2.2.2.2:2", "3.3.3.3:3"), m.fastest("a", 2).map { it.first })
        assertEquals(listOf("4.4.4.4:4"), m.fastest("b", 10).map { it.first })
        assertEquals(0L, m.speed("a", "9.9.9.9:9"))
    }

    @Test fun boundedLeastRecentlySeenGoesFirst() {
        val m = PeerSpeedMemory(max = 3)
        m.record("f", "p1", 10); m.record("f", "p2", 20); m.record("f", "p3", 30)
        m.record("f", "p1", 5) // seen again: p2 is now the eldest
        m.record("f", "p4", 40)
        assertEquals(3, m.size)
        assertEquals(0L, m.speed("f", "p2"))
        assertEquals(10L, m.speed("f", "p1"))
        // the real bound
        val big = PeerSpeedMemory()
        repeat(PeerSpeedMemory.MAX_ENTRIES + 500) { big.record("f", "p$it", 1L + it) }
        assertEquals(PeerSpeedMemory.MAX_ENTRIES, big.size)
    }

    @Test fun survivesARestartAndANewRunStartsFresh() {
        val dir = Files.createTempDirectory("vitesses").toFile()
        try {
            val f = java.io.File(dir, "vitesses-pairs.tsv")
            val first = PeerSpeedMemory(f, runStart = 0)
            first.record("t", "10.0.0.1:6881", 800, now = 1_000)
            first.record("t", "10.0.0.2:6881", 300, now = 1_000)
            first.save()
            val second = PeerSpeedMemory(f, runStart = 2_000)
            assertEquals(800L, second.speed("t", "10.0.0.1:6881"))
            // this run sees it slower: what it really gets now replaces the old peak
            second.record("t", "10.0.0.1:6881", 200, now = 3_000)
            assertEquals(200L, second.speed("t", "10.0.0.1:6881"))
            // a better speed within the run is kept, a worse one does not lower it
            second.record("t", "10.0.0.1:6881", 600, now = 3_100)
            second.record("t", "10.0.0.1:6881", 100, now = 3_200)
            assertEquals(600L, second.speed("t", "10.0.0.1:6881"))
            second.forget("t")
            second.save()
            assertEquals(0, PeerSpeedMemory(f).size)
        } finally { dir.deleteTree() }
    }

    @Test fun damagedLinesAreSkipped() {
        val dir = Files.createTempDirectory("vitesses").toFile()
        try {
            val f = java.io.File(dir, "v.tsv")
            val lines = listOf(listOf("t", "p1", "100", "5"), listOf("abimé"), listOf("t", "p2", "-3", "5"), listOf("t", "p3", "x", "5"))
            f.writeText(lines.joinToString("\n") { it.joinToString("\t") })
            val m = PeerSpeedMemory(f)
            assertEquals(1, m.size)
            assertTrue(m.speed("t", "p1") == 100L)
        } finally { dir.deleteTree() }
    }
}
