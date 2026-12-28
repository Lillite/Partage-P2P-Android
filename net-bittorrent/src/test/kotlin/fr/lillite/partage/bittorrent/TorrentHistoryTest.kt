package fr.lillite.partage.bittorrent

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** The BitTorrent history keeps every torrent added, even removed, and never leaks a passkey. */
class TorrentHistoryTest {
    private val dir: File = Files.createTempDirectory("historique-bt").toFile()
    private fun history() = TorrentHistory(File(dir, "historique-bt.json"), File(dir, "historique"))

    private val hash = "0123456789abcdef0123456789abcdef01234567"
    private val passkey = "https://tracker.prive.invalid/9f8e7d6c5b4a39281706f5e4d3c2b1a0/announce"

    @Test fun keptAfterRemovalAndAfterARestart() {
        val h = history()
        h.recordAdd(BtHistoryEntry(id = hash, v1Hash = hash, name = "Trouvé dans la DHT", trackers = listOf("udp://tracker.opentrackr.org:1337/announce"), origin = TorrentOrigin.DHT, originDetail = "Index DHT local"))
        h.recordMetadata(hash, "Film (2026)", 4_000_000_000, 3, false, byteArrayOf(1, 2, 3))
        h.recordFinished(hash)
        h.recordRemoved(hash, null)
        val again = history()[hash]!!
        assertEquals("Film (2026)", again.name)
        assertEquals(4_000_000_000, again.size)
        assertEquals(TorrentOrigin.DHT, again.origin)
        assertTrue(again.metadataAt > 0 && again.finishedAt > 0 && again.removedAt > 0)
        assertTrue(again.hasTorrentFile)
        assertArrayEquals(byteArrayOf(1, 2, 3), history().torrentFile(hash))
        // added again: same line, back at the top, no longer removed, first origin kept
        val other = "fedcba9876543210fedcba9876543210fedcba98"
        h.recordAdd(BtHistoryEntry(id = other, name = "Autre"))
        h.recordAdd(BtHistoryEntry(id = hash, name = "", origin = TorrentOrigin.SEARCH, trackers = listOf("udp://open.stealth.si:80/announce")))
        val list = h.entries.value
        assertEquals(listOf(hash, other), list.map { it.id })
        assertEquals(0, list[0].removedAt)
        assertEquals("Film (2026)", list[0].name)
        assertEquals(TorrentOrigin.DHT, list[0].origin)
        assertEquals(2, list[0].trackers.size)
    }

    @Test fun magnetHasEverythingToFindTheTorrentAgain() {
        val e = BtHistoryEntry(id = hash, v1Hash = hash, name = "Un nom & des espaces", size = 1234, trackers = listOf("udp://tracker.opentrackr.org:1337/announce"), webSeeds = listOf("https://seed.example/f"))
        val m = TorrentHistory.shareMagnet(e)
        assertTrue(m, m.startsWith("magnet:?xt=urn:btih:$hash"))
        assertTrue(m, "dn=Un%20nom%20%26%20des%20espaces" in m)
        assertTrue(m, "xl=1234" in m)
        assertTrue(m, "tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337%2Fannounce" in m)
        assertTrue(m, "ws=https%3A%2F%2Fseed.example%2Ff" in m)
        val v2 = "a".repeat(64)
        assertTrue(TorrentHistory.shareMagnet(e.copy(v2Hash = v2)).contains("xt=urn:btmh:1220$v2"))
    }

    @Test fun privateTorrentNeverExposesThePasskey() {
        val h = history()
        h.recordAdd(BtHistoryEntry(id = hash, v1Hash = hash, name = "Privé", trackers = listOf(passkey), isPrivate = true))
        val e = h[hash]!!
        val shared = TorrentHistory.shareMagnet(e)
        assertFalse(shared, "9f8e7d6c5b4a39281706f5e4d3c2b1a0" in shared)
        assertFalse(shared, "tr=" in shared)
        assertTrue(shared.startsWith("magnet:?xt=urn:btih:$hash"))
        assertFalse(TorrentHistory.shownTracker(passkey).contains("9f8e7d6c5b4a39281706f5e4d3c2b1a0"))
        // still usable on this phone: the full magnet keeps the tracker for adding again
        assertTrue(TorrentHistory.fullMagnet(e).contains("tr="))
        // a public torrent's ordinary tracker is shown as it is
        assertEquals("udp://tracker.opentrackr.org:1337/announce", TorrentHistory.shownTracker("udp://tracker.opentrackr.org:1337/announce"))
        // a tracker with a key makes the torrent private (the engine's rule): no tracker shared
        val mixed = BtHistoryEntry(id = hash, trackers = listOf("udp://tracker.opentrackr.org:1337/announce", "https://t.example/announce?passkey=Qx7Rt2Lm9Np4Vb6Kc8Jh"))
        assertFalse(TorrentHistory.shareMagnet(mixed).contains("Qx7Rt2Lm9Np4Vb6Kc8Jh"))
        assertFalse(TorrentHistory.shareMagnet(mixed).contains("tr="))
        // an address java.net.URI cannot read (it might hide a key) stays home too
        val odd = BtHistoryEntry(id = hash, trackers = listOf("udp://tracker.opentrackr.org:1337/announce", "https://t.example/ann|ounce?k=Zz9"))
        assertFalse(TorrentHistory.shareMagnet(odd).contains("Zz9"))
    }

    @Test fun searchRemoveAndClear() {
        val h = history()
        h.recordAdd(BtHistoryEntry(id = hash, name = "Le Voyage de Chihiro", trackers = listOf("udp://tracker.opentrackr.org:1337/announce")))
        h.recordMetadata(hash, "", 0, 0, false, byteArrayOf(9))
        val other = "fedcba9876543210fedcba9876543210fedcba98"
        h.recordAdd(BtHistoryEntry(id = other, name = "Autre chose", originDetail = "The Pirate Bay"))
        assertEquals(listOf(hash), h.search("voyage chihiro").map { it.id })
        assertEquals(listOf(hash), h.search("VOYAGE DE").map { it.id })
        assertEquals(listOf(hash), h.search("0123456789ab").map { it.id })
        assertEquals(listOf(hash), h.search("opentrackr").map { it.id })
        assertEquals(listOf(other), h.search("pirate").map { it.id })
        h.remove(hash)
        assertNull(h[hash])
        assertNull(h.torrentFile(hash))
        assertEquals(1, history().entries.value.size)
        h.clear()
        assertTrue(history().entries.value.isEmpty())
    }

    @Test fun unreadableFileIsKeptAside() {
        File(dir, "historique-bt.json").writeText("{pas du json")
        assertTrue(history().entries.value.isEmpty())
        val aside = dir.listFiles().orEmpty().single { it.name.startsWith("historique-bt.json.illisible") }
        assertEquals("{pas du json", aside.readText())
    }

    @Test fun onlyFilesTheAppDownloadedAreNotedAsLeft() {
        val h = history()
        val left = listOf(BtLeftFile("/dl/film.mkv", 5))
        fun leftBy(origin: TorrentOrigin, downloaded: Long): List<BtLeftFile> {
            val id = origin.name.padEnd(40, 'a') + downloaded
            h.recordAdd(BtHistoryEntry(id = id, origin = origin))
            h.recordRemoved(id, null, downloaded = downloaded, left = left)
            return h[id]!!.left
        }
        assertEquals(left, leftBy(TorrentOrigin.SEARCH, 10))
        assertEquals("rien reçu : les fichiers étaient déjà là", emptyList<BtLeftFile>(), leftBy(TorrentOrigin.FILE, 0))
        assertEquals(emptyList<BtLeftFile>(), leftBy(TorrentOrigin.CREATED, 10))
        assertEquals(emptyList<BtLeftFile>(), leftBy(TorrentOrigin.CROSS_SEED, 10))
        assertEquals(emptyList<BtLeftFile>(), leftBy(TorrentOrigin.IMPORT, 10))
        // ajouté puis retiré de nouveau, sans rien télécharger : c'est toujours l'appli qui les avait écrits
        val id = TorrentOrigin.SEARCH.name.padEnd(40, 'a') + 10
        h.recordAdd(BtHistoryEntry(id = id))
        h.recordRemoved(id, null, downloaded = 0, left = left)
        assertEquals(left, h[id]!!.left)
    }
}
