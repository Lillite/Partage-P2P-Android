package fr.lillite.partage.bittorrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Pure rules of the « Créer un torrent » screen (cahier CT), without the native library. */
class CreateRulesTest {
    @Test fun ct6SharedFilesMustShareOneFolder() {
        assertEquals("/s/Films", CreateRules.commonFolder(listOf("/s/Films/a.mkv", "/s/Films/b.srt")))
        assertNull(CreateRules.commonFolder(listOf("/s/Films/a.mkv", "/s/Music/b.mp3")))
        assertNull(CreateRules.commonFolder(emptyList()))
        assertEquals("/s", CreateRules.commonFolder(listOf("/s/x")))
    }

    @Test fun ct9UncheckedFilesAndFoldersStayOut() {
        val excluded = setOf("/r/share/b.jpg", "/r/share/sub")
        assertTrue(CreateRules.accepts("/r/share", excluded, true))
        assertTrue(CreateRules.accepts("/r/share/a.jpg", excluded, true))
        assertFalse(CreateRules.accepts("/r/share/b.jpg", excluded, true))
        assertFalse(CreateRules.accepts("/r/share/sub/c.jpg", excluded, true))
        // a name that only starts like an excluded folder is kept
        assertTrue(CreateRules.accepts("/r/share/subway.jpg", excluded, true))
        assertEquals(setOf("/r/b", "/r/c"), CreateRules.excludedFor(listOf("/r/a", "/r/b", "/r/c"), setOf("/r/a")))
    }

    @Test fun ct9OnlyIncludedFilesAndTheirFoldersPass() {
        val f = CreateRules.Filter("/r/share", emptySet(), setOf("/r/share/a.jpg", "/r/share/deep/x/b.jpg"), skipHidden = true)
        assertTrue(f.accepts("/r/share"))
        assertTrue(f.accepts("/r/share/a.jpg"))
        assertTrue(f.accepts("/r/share/deep"))
        assertTrue(f.accepts("/r/share/deep/x"))
        assertTrue(f.accepts("/r/share/deep/x/b.jpg"))
        assertFalse(f.accepts("/r/share/c.jpg"))
        assertFalse(f.accepts("/r/share/other"))
        assertFalse(f.accepts("/r/share/deep/y.jpg"))
    }

    @Test fun ct9ExclusionUnderTheRootOnlyAndRootAlwaysAccepted() {
        // the chosen item itself is kept even with a hidden name
        assertTrue(CreateRules.Filter("/r/.secret", emptySet(), null, skipHidden = true).accepts("/r/.secret"))
        val f = CreateRules.Filter("/r/share", setOf("/r/share/sub/"), null, skipHidden = true)
        assertFalse(f.accepts("/r/share/sub/z/c.jpg"))
        assertTrue(f.accepts("/r/share/z/c.jpg"))
        // many exclusions stay fast: a set lookup per folder level
        val many = (0 until 200_000).map { "/r/share/f$it" }.toSet()
        val big = CreateRules.Filter("/r/share", many, null, skipHidden = false)
        val t0 = System.nanoTime()
        repeat(200_000) { big.accepts("/r/share/g$it") }
        assertTrue((System.nanoTime() - t0) < 5_000_000_000L)
    }

    @Test fun ct10HiddenFilesFollowTheCase() {
        assertFalse(CreateRules.accepts(File("/r/.hidden").path, emptySet(), skipHidden = true))
        assertTrue(CreateRules.accepts(File("/r/.hidden").path, emptySet(), skipHidden = false))
    }

    @Test fun ct11AutomaticPieceSizeFollowsLibtorrent() {
        assertEquals(16 * 1024, CreateRules.autoPieceSize(1_000_000))
        assertEquals(32 * 1024, CreateRules.autoPieceSize(5_000_000))
        assertEquals(256 * 1024, CreateRules.autoPieceSize(500_000_000))
        assertEquals(1024 * 1024, CreateRules.autoPieceSize(10_000_000_000))
        assertEquals(8 * 1024 * 1024, CreateRules.autoPieceSize(500_000_000_000))
        assertEquals(16L * 1024 * 1024, CreateRules.autoPieceSize(5_000_000_000_000).toLong())
        assertEquals(0L, CreateRules.pieceCount(0, 0))
        assertEquals(3L, CreateRules.pieceCount(300_005, 131_072))
        assertEquals(62L, CreateRules.pieceCount(1_000_000, 0))
    }

    @Test fun ct13EveryOfferedSizeIsAPowerOfTwoFrom16KiBTo64MiB() {
        assertEquals(16 * 1024, TorrentCreator.pieceSizes.first())
        assertEquals(64 * 1024 * 1024, TorrentCreator.pieceSizes.last())
        assertTrue(TorrentCreator.pieceSizes.all { it and (it - 1) == 0 })
    }

    @Test fun ct14BadAddressesAreReported() {
        val trackers = "udp://t.example:1/announce\n\nhttps://t2.example/announce\nwss://t3.example\nftp://nope\ntracker.example\n"
        assertEquals(listOf("ftp://nope", "tracker.example"), CreateRules.invalidTrackers(trackers))
        assertEquals(listOf("udp://x"), CreateRules.invalidWebSeeds("https://seed.example/f\nudp://x\n"))
        assertTrue(CreateRules.invalidTrackers("").isEmpty())
    }

    @Test fun ct16NodesAndSimilarTorrentsAreChecked() {
        assertEquals("router.example" to 6881, CreateRules.parseNode("router.example:6881"))
        assertEquals("2001:db8::1" to 6881, CreateRules.parseNode("[2001:db8::1]:6881"))
        assertNull(CreateRules.parseNode("router.example"))
        assertNull(CreateRules.parseNode("router.example:0"))
        assertNull(CreateRules.parseNode("2001:db8::1:6881"))
        assertEquals(listOf("bad"), CreateRules.invalidNodes("a.example:1\nbad\n"))
        assertEquals(listOf("xyz"), CreateRules.invalidSimilar("0123456789abcdef0123456789ABCDEF01234567\nxyz"))
    }

    @Test fun ct17APrivateTorrentNeverGetsPublicTrackersNorDhtNodes() {
        val req = CreateRequest(File("/x"), isPrivate = true, addPublicTrackers = true, dhtNodes = listOf("a.example:1"))
        val s = CreateRules.sanitize(req)
        assertFalse(s.addPublicTrackers)
        assertTrue(s.dhtNodes.isEmpty())
        val pub = req.copy(isPrivate = false)
        assertEquals(pub, CreateRules.sanitize(pub))
    }

    @Test fun lf7PatternsLeaveFilesAndFoldersOutOfACreatedTorrent() {
        val f = CreateRules.Filter("/src", emptySet(), null, skipHidden = true, patterns = listOf("*.nfo", "Thumbs.db", "Extras/", "sub/*.txt"))
        assertTrue(f.accepts("/src"))
        assertTrue(f.accepts("/src/film.mkv"))
        assertFalse(f.accepts("/src/film.NFO"))
        assertFalse(f.accepts("/src/a/Thumbs.db"))
        assertFalse(f.accepts("/src/Extras"))
        assertFalse(f.accepts("/src/a/Extras/b.mkv"))
        assertFalse(f.accepts("/src/sub/notes.txt"))
        assertTrue(f.accepts("/src/notes.txt"))
        assertEquals(listOf("a.nfo", "x/Extras/y"), CreateRules.excludedByPatterns(listOf("a.nfo", "b.mkv", "x/Extras/y"), listOf("*.nfo", "Extras/", " ")))
        assertTrue(CreateRules.excludedByPatterns(listOf("a"), listOf(" ")).isEmpty())
    }
}
