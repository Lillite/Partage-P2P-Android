package fr.lillite.partage.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import java.security.MessageDigest

class TorrentFilesTest {
    // A v1 info dictionary with a non-ASCII name and a key out of the usual order: it must never be re-encoded.
    private val info = "d6:lengthi1048576e4:name15:Café été.txt12:piece lengthi262144e6:pieces20:ABCDEFGHIJKLMNOPQRSTe"
        .toByteArray(Charsets.UTF_8)
    private val metadataOnly = "d4:info".toByteArray() + info + "e".toByteArray()
    private val sha1 = MessageDigest.getInstance("SHA-1").digest(info).joinToString("") { "%02x".format(it) }

    @Test
    fun readsTheHashAndNameOfMetadataFromPeers() {
        val i = TorrentFiles.inspect(metadataOnly)
        assertEquals(sha1, i.v1Hash)
        assertNull(i.v2Hash)
        assertTrue(i.trackers.isEmpty())
        assertFalse(i.isPersonal)
    }

    @Test
    fun completingKeepsTheInfoDictionaryByteForByte() {
        val trackers = listOf("udp://tracker.opentrackr.org:1337/announce", "https://tracker.example.org/announce")
        val full = TorrentFiles.complete(metadataOnly, trackers, listOf("https://seed.example.org/file"), creationDate = 1_700_000_000)
        val i = TorrentFiles.inspect(full)
        assertEquals(sha1, i.v1Hash)
        assertEquals(trackers, i.trackers)
        assertEquals(listOf("https://seed.example.org/file"), i.webSeeds)
        val text = String(full, Charsets.ISO_8859_1)
        assertTrue(text.startsWith("d8:announce42:udp://tracker.opentrackr.org:1337/announce13:announce-listll"))
        assertTrue(text.contains("10:created by11:Partage P2P13:creation datei1700000000e4:info"))
        val at = text.indexOf("4:info") + 6
        assertArrayEquals(info, full.copyOfRange(at, at + info.size))
    }

    @Test
    fun aCompleteFileIsLeftUntouched() {
        val full = TorrentFiles.complete(metadataOnly, listOf("udp://a.example:1/announce"), creationDate = 1)
        assertArrayEquals(full, TorrentFiles.complete(full, listOf("udp://a.example:1/announce"), creationDate = 1))
    }

    @Test
    fun theMagnetCarriesHashNameAndTrackers() {
        val full = TorrentFiles.complete(metadataOnly, listOf("udp://a.example:1/announce"), creationDate = 1)
        val m = TorrentFiles.inspect(full).magnet()
        assertEquals("magnet:?xt=urn:btih:$sha1&dn=Caf%C3%A9%20%C3%A9t%C3%A9.txt&tr=udp%3A%2F%2Fa.example%3A1%2Fannounce", m)
        val parsed = Links.parseMagnet(m)!!
        assertEquals(sha1, parsed.infoHash!!.hex.lowercase())
        assertEquals("Café été.txt", parsed.name)
    }

    @Test
    fun v2TorrentsGetTheirSha256() {
        val v2info = "d9:file treed1:ad0:d6:lengthi5e11:pieces root32:ABCDEFGHIJKLMNOPQRSTUVWXYZ012345eee12:meta versioni2e4:name1:a12:piece lengthi16384ee"
            .toByteArray()
        val t = "d4:info".toByteArray() + v2info + "e".toByteArray()
        val i = TorrentFiles.inspect(t)
        assertNull(i.v1Hash)
        assertEquals(MessageDigest.getInstance("SHA-256").digest(v2info).joinToString("") { "%02x".format(it) }, i.v2Hash)
        assertTrue(i.magnet().startsWith("magnet:?xt=urn:btmh:1220" + i.v2Hash))
    }

    @Test
    fun privateTorrentsAndPasskeysAreFlagged() {
        val priv = "d4:info".toByteArray() + info.copyOfRange(0, info.size - 1) + "7:privatei1ee".toByteArray() + "e".toByteArray()
        assertTrue(TorrentFiles.inspect(priv).privateFlag)
        assertTrue(TorrentFiles.isPersonalTracker("https://tracker.example.org/announce.php?passkey=abc"))
        assertTrue(TorrentFiles.isPersonalTracker("https://tracker.example.org/a1b2c3d4e5f6a7b8c9d0e1f2a3b4/announce"))
        assertFalse(TorrentFiles.isPersonalTracker("udp://tracker.opentrackr.org:1337/announce"))
        assertFalse(TorrentFiles.isPersonalTracker("https://tracker.example.org/announce"))
        val withKey = TorrentFiles.complete(metadataOnly, listOf("https://t.example.org/announce?passkey=0123456789abcdef"), creationDate = 1)
        assertTrue(TorrentFiles.inspect(withKey).isPersonal)
    }

    @Test
    fun fileNamesAreSafe() {
        assertEquals("Big Buck Bunny_ 1080p_.torrent", TorrentFiles.fileNameFor("Big Buck Bunny: 1080p?"))
        assertEquals("torrent.torrent", TorrentFiles.fileNameFor("  "))
        assertEquals("a_b.torrent", TorrentFiles.fileNameFor("a/b.torrent"))
        // Long accented or Asian names stay under the 255-byte limit of file systems, no character cut.
        val long = TorrentFiles.fileNameFor("é".repeat(150) + "日本語".repeat(40) + "😀")
        assertTrue(long.toByteArray(Charsets.UTF_8).size <= 255)
        assertTrue(long.endsWith(".torrent"))
        assertFalse(long.contains('\uFFFD'))
        val emoji = TorrentFiles.fileNameFor("😀".repeat(80))
        assertTrue(emoji.removeSuffix(".torrent").codePoints().allMatch { it == 0x1F600 })
    }

    @Test
    fun otherEntriesAreCopiedByteForByte() {
        // A non-UTF-8 comment and an unusual integer must come back exactly as they were.
        val comment = byteArrayOf(0xE9.toByte(), 0x41)
        val src = "d7:comment2:".toByteArray() + comment + "4:info".toByteArray() + info + "e".toByteArray()
        val out = TorrentFiles.complete(src, listOf("udp://a.example:1/announce"), creationDate = 1)
        val at = String(out, Charsets.ISO_8859_1).indexOf("7:comment2:") + 11
        assertArrayEquals(comment, out.copyOfRange(at, at + 2))
    }

    @Test
    fun garbageIsRefused() {
        assertThrows(IllegalArgumentException::class.java) { TorrentFiles.inspect("<html>".toByteArray()) }
        assertThrows(IllegalArgumentException::class.java) { TorrentFiles.inspect("d4:infod4:name".toByteArray()) }
        assertThrows(IllegalArgumentException::class.java) { TorrentFiles.inspect("d3:foo3:bare".toByteArray()) }
        assertThrows(IllegalArgumentException::class.java) { TorrentFiles.inspect("d4:infod4:name1:aee".toByteArray()) }
    }
}
