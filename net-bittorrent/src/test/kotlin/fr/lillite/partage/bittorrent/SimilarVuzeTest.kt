package fr.lillite.partage.bittorrent

import fr.lillite.partage.bittorrent.vuze.VuzePeers
import fr.lillite.partage.bittorrent.vuze.VuzeService
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

/**
 * LF-17 with real libtorrent sessions and a DHT Vuze on this machine: one user seeds a public
 * torrent; another user, who has the same big file in a torrent of their own under another name,
 * finds it in « Semblables » by the file root said in the DHT Vuze, with the stars of its LF-13
 * reviews. A private torrent of the first user is never said (LF-23).
 */
class SimilarVuzeTest {
    private val fast = VuzeService.Timing(tickMs = 100, joinRetryMs = 300, refreshMs = 60_000, getMinMs = 300, getMaxMs = 2_000, republishMs = 60_000)

    private fun options(port: Int) = BtSettings(
        listenPort = port, dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false,
        addWebTorrentTrackers = false, crossSeed = false, swarmMerge = false,
    )

    private fun until(ms: Long, ok: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            if (ok()) return true
            Thread.sleep(200)
        }
        return ok()
    }

    private fun vuze(n: Int, first: CopyOnWriteArrayList<InetSocketAddress>): Pair<VuzeService, InetSocketAddress> {
        val host = InetAddress.getByName("127.0.0.$n")
        val port = DatagramSocket(InetSocketAddress(host, 0)).use { it.localPort }
        val s = VuzeService(port, listOf(host), { emptyList() }, { VuzePeers.encode(1, port, port, true) }, { _, _ -> }, { first.toList() }, fast)
        s.start()
        return s to InetSocketAddress(host, port)
    }

    private suspend fun create(e: TorrentEngine, root: File, name: String, file: String, bytes: ByteArray, private: Boolean = false): String {
        val dir = File(root, "src/$name").apply { mkdirs() }
        File(dir, file).writeBytes(bytes)
        File(dir, "notes.txt").writeText(name)
        return e.preview(e.createTorrent(CreateRequest(dir, addPublicTrackers = false, isPrivate = private), seed = true)).id
    }

    @Test fun aFileRootSaidInTheDhtVuzeFindsTheOtherTorrentWithItsStars() = runBlocking {
        val root = Files.createTempDirectory("semblables-vuze").toFile()
        val first = CopyOnWriteArrayList<InetSocketAddress>()
        val dhts = (0 until 5).map { vuze(60 + it, first) }
        first += dhts[0].second
        val a = TorrentEngine(File(root, "a"), File(root, "a/dl"), options(TestPorts.free()))
        val b = TorrentEngine(File(root, "b"), File(root, "b/dl"), options(TestPorts.free()))
        try {
            assertTrue("DHT Vuze de test pas formée", until(30_000) { dhts.all { it.first.status().contacts >= 3 } })
            a.vuzeService = { dhts[1].first }
            b.vuzeService = { dhts[3].first }
            a.mutableSeed = { ByteArray(32) { (it + 9).toByte() } }
            a.start()
            b.start()
            val film = ByteArray(3 shl 20) { (it * 31 + 7).toByte() }
            val secret = ByteArray(2 shl 20) { (it * 13 + 1).toByte() }
            val open = create(a, root, "Le.Film.2019", "film.mkv", film)
            create(a, root, "prive", "secret.bin", secret, private = true)
            val mine = create(b, root, "autre-nom", "copie.mkv", film)
            val alsoSecret = create(b, root, "autre-secret", "copie.bin", secret)
            assertTrue(until(30_000) { a.torrents.value.count { it.totalSize > 0 } == 2 && b.torrents.value.count { it.totalSize > 0 } == 2 })

            // the first user says the roots of their public torrent and reviews it
            a.rootsDue(force = true)
            assertEquals("", a.writeReview(open, 5, "Très bonne copie"))

            // the second user finds it by the root of the common file, whatever the names
            var found: SimilarTorrents.Match? = null
            assertTrue("racine jamais lue", until(30_000) { runBlocking { b.similarWithRoots(mine) }.firstOrNull { it.facts.where == SIMILAR_VUZE }.also { found = it } != null })
            val m = found!!
            assertEquals(SimilarTorrents.Why.ANNOUNCED_CONTENT, m.why)
            assertEquals("Le.Film.2019", m.facts.name)
            assertEquals(a.torrents.value.first { it.id == open }.v1Hash, m.facts.v1Hash)

            // and the stars of its reviews (LF-13)
            var withStars: SimilarTorrents.Match? = null
            assertTrue("avis jamais lus", until(30_000) { runBlocking { b.similarReviews(mine, listOf(m)) }.single().also { withStars = it }.stars != null })
            assertEquals(5.0, withStars!!.stars!!, 0.0)
            assertEquals(1, withStars!!.reviews)

            // the local list does not wait for the DHT Vuze
            assertTrue(b.similarTo(mine).none { it.facts.where == SIMILAR_VUZE })

            // LF-23: the private torrent was never said, its common file finds nothing
            Thread.sleep(2_000)
            assertTrue(b.similarWithRoots(alsoSecret).none { it.facts.where == SIMILAR_VUZE })
            assertNotNull(b.torrents.value.firstOrNull { it.id == alsoSecret })

            // LF-23: from a private torrent of the second user, nothing at all is asked in the DHT Vuze
            val closed = create(b, root, "b-prive", "copie2.mkv", film, private = true)
            assertTrue(until(30_000) { b.torrents.value.any { it.id == closed && it.totalSize > 0 } })
            val before = b.similarLookups.get()
            val fromClosed = b.similarWithRoots(closed)
            b.similarReviews(closed, fromClosed + m)
            assertEquals("aucune recherche pour un torrent privé", before, b.similarLookups.get())
        } finally {
            a.close()
            b.close()
            dhts.forEach { it.first.close() }
            root.deleteRecursively()
        }
    }
}
