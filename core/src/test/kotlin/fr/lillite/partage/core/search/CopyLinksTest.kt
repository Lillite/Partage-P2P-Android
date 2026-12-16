package fr.lillite.partage.core.search

import fr.lillite.partage.core.ContentId
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.ParsedLink
import fr.lillite.partage.core.SearchHit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** RS-88: every copy of a result brings its trackers, peers, web seeds and sources. */
class CopyLinksTest {
    private val hash = "0123456789abcdef0123456789abcdef01234567"
    private fun bt(link: String, origin: String = "Site public") =
        SearchHit("Debian", 1, link, NetworkId.BITTORRENT, origin, ContentId.BtInfoHash(hash))

    private val best = bt("magnet:?xt=urn:btih:$hash&dn=Debian&tr=udp%3A%2F%2Ftracker.a.org%3A1337%2Fannounce")
    private val other = bt(
        "magnet:?xt=urn:btih:$hash&tr=udp%3A%2F%2Ftracker.a.org%3A1337%2Fannounce&tr=https%3A%2F%2Ftracker.b.org%2Fannounce" +
            "&x.pe=93.184.216.34%3A6881&ws=https%3A%2F%2Fmirror.example.org%2Fdebian.iso",
        "Autre site public",
    )

    @Test fun rs88TrackersPeersAndWebSeedsOfTheOtherCopiesAreAdded() {
        val merged = CopyLinks.merge(best, listOf(best, other)) { true }
        val m = Links.parse(merged) as ParsedLink.Magnet
        assertEquals(listOf("udp://tracker.a.org:1337/announce", "https://tracker.b.org/announce"), m.trackers)
        assertEquals(listOf("https://mirror.example.org/debian.iso"), m.webSeeds)
        assertTrue("pair de l'autre copie", "x.pe=93.184.216.34%3A6881" in merged)
        assertEquals("même empreinte", hash, m.infoHash?.hex)
    }

    @Test fun rs88NothingMixedWhenOneCopyIsNotKnownPublic() {
        val privateSite = bt("magnet:?xt=urn:btih:$hash&tr=https%3A%2F%2Ftracker.b.org%2Fannounce", "Site privé")
        assertEquals(best.link, CopyLinks.merge(best, listOf(best, other, privateSite)) { it.origin != "Site privé" })
    }

    @Test fun rs88NothingMixedWhenOneCopyHasAPrivateTracker() {
        val passkey = bt("magnet:?xt=urn:btih:$hash&tr=https%3A%2F%2Ftracker.c.org%2Fa1b2c3d4e5f6a7b8c9d0e1f2%2Fannounce")
        assertEquals(best.link, CopyLinks.merge(best, listOf(best, other, passkey)) { true })
    }

    @Test fun rs88OtherTorrentsAreIgnored() {
        val different = SearchHit("Autre", 1, "magnet:?xt=urn:btih:${"f".repeat(40)}&tr=https%3A%2F%2Ftracker.z.org%2Fannounce", NetworkId.BITTORRENT, "Site public", ContentId.BtInfoHash("f".repeat(40)))
        assertEquals(best.link, CopyLinks.merge(best, listOf(best, different)) { true })
    }

    @Test fun rs88Ed2kSourcesOfEveryCopyAreAdded() {
        val md4 = "0123456789abcdef0123456789abcdef"
        fun e(link: String) = SearchHit("Film", 700, link, NetworkId.ED2K, "Serveur", ContentId.Ed2kHash(md4))
        val a = e("ed2k://|file|Film.avi|700|$md4|/")
        val b = e("ed2k://|file|Film.avi|700|$md4|/|sources,93.184.216.34:4662,93.184.216.35:4662|/")
        val merged = CopyLinks.merge(a, listOf(a, b)) { true }
        val f = Links.parse(merged) as ParsedLink.Ed2kFile
        assertEquals(md4, f.hash.hex)
        assertEquals(2, f.sources.size)
    }
}
