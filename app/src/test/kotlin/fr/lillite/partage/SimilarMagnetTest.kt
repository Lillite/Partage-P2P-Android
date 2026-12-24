package fr.lillite.partage

import fr.lillite.partage.bittorrent.SimilarTorrents
import fr.lillite.partage.ui.similarMagnet
import org.junit.Assert.assertEquals
import org.junit.Test

/** LF-8: the magnet of a torrent seen in the DHT index, v1, v2 or hybrid. */
class SimilarMagnetTest {
    @Test fun v1V2AndNameSpaces() {
        val v1 = "a".repeat(40)
        val v2 = "b".repeat(64)
        assertEquals("magnet:?xt=urn:btih:$v1&dn=Mon%20film", similarMagnet(SimilarTorrents.Facts(v1, "Mon film")))
        assertEquals("magnet:?xt=urn:btmh:1220$v2&dn=x", similarMagnet(SimilarTorrents.Facts(v2, "x")))
        assertEquals("magnet:?xt=urn:btih:$v1&xt=urn:btmh:1220$v2&dn=a%2Bb", similarMagnet(SimilarTorrents.Facts(v1, "a+b", v1Hash = v1, v2Hash = v2)))
    }
}
