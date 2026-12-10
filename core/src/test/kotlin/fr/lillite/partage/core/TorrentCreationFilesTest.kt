package fr.lillite.partage.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** CT-15 (source key) and CT-19 (what the created file holds), without libtorrent. */
class TorrentCreationFilesTest {
    private fun b(s: String) = s.toByteArray(Charsets.UTF_8)

    // A v1 multi-file info with a pad file, as libtorrent writes it for a hybrid torrent.
    private val info = b(
        "d5:filesld6:lengthi300000e4:pathl5:a.jpgeed4:attr1:p6:lengthi93216e4:pathl4:.pad5:93216eed6:lengthi5e4:pathl5:b.txteee" +
            "4:name6:photos12:piece lengthi131072e6:pieces60:" + "A".repeat(60) + "e",
    )
    private val torrent = b("d8:announce26:udp://t.example:1/announce10:created by11:Partage P2P4:info") + info + b("e")

    @Test fun ct15SourceGoesInTheInfoDictionaryAndChangesTheIdentity() {
        val before = TorrentFiles.inspect(torrent)
        val tagged = TorrentFiles.withInfoSource(torrent, "  MonTracker ")
        val after = TorrentFiles.inspect(tagged)
        assertNotEquals(before.v1Hash, after.v1Hash)
        assertEquals(before.name, after.name)
        assertEquals(before.trackers, after.trackers)
        assertEquals("MonTracker", TorrentFiles.layout(tagged).source)
        val text = String(tagged, Charsets.ISO_8859_1)
        // keys stay sorted: "pieces" < "source"
        assertTrue(text.contains("6:pieces60:" + "A".repeat(60) + "6:source10:MonTrackere"))
        // everything outside info is copied as it was
        assertTrue(text.startsWith("d8:announce26:udp://t.example:1/announce10:created by11:Partage P2P4:info"))
    }

    @Test fun ct15BlankSourceLeavesTheFileUntouched() {
        assertArrayEquals(torrent, TorrentFiles.withInfoSource(torrent, "  "))
    }

    @Test fun ct15ASecondSourceReplacesTheFirst() {
        val twice = TorrentFiles.withInfoSource(TorrentFiles.withInfoSource(torrent, "A"), "B")
        assertEquals("B", TorrentFiles.layout(twice).source)
        assertEquals(1, Regex("6:source").findAll(String(twice, Charsets.ISO_8859_1)).count())
    }

    @Test fun ct19LayoutOfAV1TorrentLeavesPadFilesOut() {
        val l = TorrentFiles.layout(torrent)
        assertEquals(131072L, l.pieceLength)
        assertEquals(3, l.pieces)
        assertEquals(2, l.files)
        assertEquals(300005L, l.totalSize)
        assertNull(l.source)
    }

    @Test fun ct19LayoutOfASingleFileAndOfAV2Tree() {
        val single = b("d4:infod6:lengthi10e4:name1:x12:piece lengthi16384e6:pieces20:" + "B".repeat(20) + "ee")
        assertEquals(TorrentFiles.Layout(16384, 1, 1, 10, null), TorrentFiles.layout(single))
        val v2 = b(
            "d4:infod9:file treed1:ad0:d6:lengthi40000eee1:dd1:bd0:d6:lengthi1eeeee12:meta versioni2e4:name1:v12:piece lengthi16384eee",
        )
        val l = TorrentFiles.layout(v2)
        assertEquals(2, l.files)
        assertEquals(40001L, l.totalSize)
        assertEquals(3 + 1, l.pieces)
    }
}
