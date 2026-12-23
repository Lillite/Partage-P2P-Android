package fr.lillite.partage.bittorrent

import fr.lillite.partage.bittorrent.i2p.Bencode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** RS-29: the web seeds of the Internet Archive and Academic Torrents for their magnets. */
class WebMirrorsTest {
    private val archive = listOf("http://bt1.archive.org:6969/announce", "http://bt2.archive.org:6969/announce")

    @Test fun anArchiveTorrentGetsTheArchiveAsWebSeed() {
        assertEquals(listOf(WebMirrors.ARCHIVE_SEED), WebMirrors.seedsFor(archive, "night_of_the_living_dead", emptyList(), 5))
        // already there (a .torrent of the Archive has its url-list), another tracker, a name that is no item
        assertTrue(WebMirrors.seedsFor(archive, "item", listOf("https://archive.org/download/"), 5).isEmpty())
        assertTrue(WebMirrors.seedsFor(listOf("udp://tracker.example:1337"), "item", emptyList(), 5).isEmpty())
        assertTrue(WebMirrors.seedsFor(listOf("http://archive.org.evil.example/announce"), "item", emptyList(), 5).isEmpty())
        assertTrue(WebMirrors.seedsFor(archive, "../etc", emptyList(), 5).isEmpty())
        // one file: libtorrent would leave the item's folder out of the address
        assertTrue(WebMirrors.seedsFor(archive, "film.mp4", emptyList(), 1).isEmpty())
    }

    @Test fun academicTorrentsMirrorsComeFromItsOwnTorrent() {
        assertTrue(WebMirrors.isAcademic(listOf("https://academictorrents.com/announce.php")))
        assertTrue(!WebMirrors.isAcademic(archive))
        assertEquals("https://academictorrents.com/download/" + "ab".repeat(20) + ".torrent", WebMirrors.academicTorrentUrl("AB".repeat(20)))
        val t = Bencode.encode(mapOf("url-list" to listOf("https://mirror.example/data/", "ftp://m/x", "http://m2.example/d/")))
        assertEquals(listOf("https://mirror.example/data/", "http://m2.example/d/"), WebMirrors.urlListOf(t))
        assertEquals(listOf("https://one.example/f"), WebMirrors.urlListOf(Bencode.encode(mapOf("url-list" to "https://one.example/f"))))
        assertTrue(WebMirrors.urlListOf(ByteArray(3)).isEmpty())
    }
}
