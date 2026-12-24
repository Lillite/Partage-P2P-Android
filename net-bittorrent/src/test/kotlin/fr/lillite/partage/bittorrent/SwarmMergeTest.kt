package fr.lillite.partage.bittorrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** LF-15: which files are filled from which, and which pieces they hold whole. */
class SwarmMergeTest {
    private val mib = 1L shl 20

    private fun f(torrent: String, size: Long, done: Long, name: String = "film.mkv", root: String? = null, wanted: Boolean = true, offset: Long = 0) =
        MergeFile(torrent, 0, offset, size, name, root, done, "/dl/$torrent/$name", wanted)

    @Test fun sameFileIsFoundBySizeNameOrRoot() {
        val target = f("a", 700 * mib, 0)
        val source = f("b", 700 * mib, 700 * mib, name = "Film.MKV")
        val other = f("c", 700 * mib + 1, 700 * mib + 1)
        assertEquals(listOf(MergePair(target, source)), SwarmMerge.pairs(listOf(target, source, other), sameName = false, tolerance = 0, allCopies = false))
        // with the name: « Film.MKV » is the same name; a tolerance of one byte takes « c » too, never itself
        assertEquals(1, SwarmMerge.pairs(listOf(target, source), sameName = true, tolerance = 0, allCopies = false).size)
        assertEquals(listOf("b"), SwarmMerge.pairs(listOf(target, other, source), sameName = false, tolerance = 0, allCopies = false).map { it.source.torrent })
        assertEquals("c", SwarmMerge.pairs(listOf(target, other), sameName = false, tolerance = 1, allCopies = false).single().source.torrent)
        // v2: only the exact file root, whatever the size says
        val v2t = f("a", 700 * mib, 0, root = "ab".repeat(32))
        val v2s = f("b", 700 * mib, 700 * mib, root = "cd".repeat(32))
        assertTrue(SwarmMerge.pairs(listOf(v2t, v2s), sameName = false, tolerance = 0, allCopies = false).isEmpty())
        // small files never; a skipped file only with « complete every copy »; a complete target never
        assertTrue(SwarmMerge.pairs(listOf(f("a", mib - 1, 0), f("b", mib - 1, mib - 1)), false, 0, false).isEmpty())
        val skipped = f("a", 700 * mib, 0, wanted = false)
        assertTrue(SwarmMerge.pairs(listOf(skipped, source), false, 0, allCopies = false).isEmpty())
        assertEquals(1, SwarmMerge.pairs(listOf(skipped, source), false, 0, allCopies = true).size)
        assertTrue(SwarmMerge.pairs(listOf(f("a", 700 * mib, 700 * mib), source), false, 0, false).isEmpty())
    }

    @Test fun neverIntoAHeldOrSharedFileAndARefusedPairGivesWayToTheNextSource() {
        val target = f("a", 700 * mib, 0)
        val b = f("b", 700 * mib, 700 * mib)
        val c = f("c", 700 * mib, 700 * mib)
        // paused, sending only or someone else's files: nothing written into it
        assertTrue(SwarmMerge.pairs(listOf(target.copy(canTake = false), b), false, 0, false).isEmpty())
        // a file another torrent of the list uses too (a cross-seed of it): never a target
        val shared = target.copy(path = "/dl/commun/film.mkv")
        val twin = f("d", 700 * mib, 0).copy(path = "/dl/commun/film.mkv")
        assertTrue(SwarmMerge.pairs(listOf(shared, twin, b), false, 0, false).isEmpty())
        // the pair with « b » refused: « c » is tried
        val first = SwarmMerge.pairs(listOf(target, b, c), false, 0, false).single()
        assertEquals("b", first.source.torrent)
        assertEquals("c", SwarmMerge.pairs(listOf(target, b, c), false, 0, false, refused = setOf(SwarmMerge.key(first))).single().source.torrent)
        // a v1 target that refused a v2 file refuses every other copy of it (same file root), not other bytes
        val root = "ef".repeat(32)
        val v2b = b.copy(root = root)
        val v2c = c.copy(root = root.uppercase())
        val v2 = SwarmMerge.pairs(listOf(target, v2b, v2c), false, 0, false).single()
        assertEquals("b", v2.source.torrent)
        val refused = setOf(SwarmMerge.key(v2), SwarmMerge.contentKey(v2)!!)
        assertTrue(SwarmMerge.pairs(listOf(target, v2b, v2c), false, 0, false, refused).isEmpty())
        assertEquals("d", SwarmMerge.pairs(listOf(target, v2b, f("d", 700 * mib, 700 * mib)), false, 0, false, refused).single().source.torrent)
        assertNull(SwarmMerge.contentKey(first))
    }

    @Test fun onlyPiecesWhollyInTheFile() {
        // a file from byte 100 to byte 100 + 1000, pieces of 256: pieces 1, 2, 3 are inside (256..1023)
        val file = f("a", 1000, 0, offset = 100)
        assertEquals(1..3, SwarmMerge.piecesIn(file, 256, total = 2000))
        // the last file of the torrent: its short last piece counts
        val last = f("a", 1000, 0, offset = 1000)
        assertEquals(4..7, SwarmMerge.piecesIn(last, 250, total = 2000))
        assertEquals(250, SwarmMerge.pieceLength(7, 250, 2000))
        assertEquals(200, SwarmMerge.pieceLength(7, 300, 2300))
    }
}
