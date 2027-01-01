package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentInfo
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files
import kotlin.concurrent.thread

/**
 * LF-16 with a real libtorrent session, no network: a finished torrent is searched in a fake
 * Torznab-like source whose .torrent links are served over HTTP on the loopback. The private
 * torrent of the same files (other names, other folder) is added and seeds from the files already
 * there; a torrent of files of the same sizes but other bytes fails its check and leaves the list,
 * nothing written. Nothing is ever downloaded.
 */
class CrossSeedEngineTest {
    private fun until(ms: Long, ok: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            if (ok()) return true
            Thread.sleep(200)
        }
        return ok()
    }

    /** Serves [files] (path to bytes) over plain HTTP on the loopback until closed. */
    private fun serve(files: Map<String, ByteArray>): ServerSocket {
        val server = ServerSocket(0, 8, java.net.InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                s.use {
                    val line = it.getInputStream().bufferedReader().readLine().orEmpty()
                    val body = files[line.split(' ').getOrNull(1)]
                    val status = if (body == null) "404 Not Found" else "200 OK"
                    val head = listOf("HTTP/1.1 $status", "Content-Length: ${body?.size ?: 0}", "Connection: close", "", "").joinToString(CRLF)
                    val out = it.getOutputStream()
                    out.write(head.toByteArray())
                    body?.let(out::write)
                    out.flush()
                }
            }
        }
        return server
    }

    /** A .torrent of [film] and [nfo] under [dir], files named apart from the finished torrent's. */
    private suspend fun candidate(e: TorrentEngine, dir: File, film: ByteArray, nfo: ByteArray, private: Boolean): ByteArray {
        dir.mkdirs()
        File(dir, "Mon Film 2024.mkv").writeBytes(film)
        File(dir, "Mon Film 2024.nfo").writeBytes(nfo)
        return e.createTorrent(CreateRequest(dir, addPublicTrackers = false, isPrivate = private, sourceTag = if (private) "ESSAI" else ""), seed = false)
    }

    @Test fun aPrivateTorrentOfTheSameFilesSeedsWithoutDownloadingAndAFakeOneLeaves() = runBlocking {
        val root = Files.createTempDirectory("cross").toFile()
        val e = TorrentEngine(
            File(root, "data"), File(root, "dl"),
            BtSettings(
                listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false,
                addWebTorrentTrackers = false, swarmMerge = false, crossSeed = false, crossSeedAuto = true,
            ),
        )
        var server: ServerSocket? = null
        try {
            e.start()
            val film = ByteArray(3 shl 20) { (it * 31 + 7).toByte() }
            val nfo = "notes".toByteArray()
            // the finished torrent: its files on disk, seeded where they are
            val owned = File(root, "Mon.Film.2024").apply { mkdirs() }
            File(owned, "Mon.Film.2024.mkv").writeBytes(film)
            File(owned, "Mon.Film.2024.nfo").writeBytes(nfo)
            val ownedId = TorrentInfo(e.createTorrent(CreateRequest(owned, addPublicTrackers = false), seed = true)).swig().info_hashes().get_best().to_hex()
            assertTrue("torrent fini jamais prêt", until(30_000) { e.transfers.value.any { it.id == ownedId && it.doneBytes == it.totalBytes && it.totalBytes > 0 } })

            // the tracker's torrent: same files, other folder and names, private, its own source tag
            val good = candidate(e, File(root, "src/Mon Film 2024 [VF]"), film, nfo, private = true)
            // files of the same sizes, other bytes: the check fails
            val bad = candidate(e, File(root, "src2/Mon Film 2024 FAUX"), ByteArray(film.size) { (it * 17).toByte() }, nfo, private = false)
            val goodId = TorrentInfo(good).swig().info_hashes().get_best().to_hex()
            val badId = TorrentInfo(bad).swig().info_hashes().get_best().to_hex()
            server = serve(mapOf("/1.torrent" to good, "/2.torrent" to bad))
            val base = "http://127.0.0.1:${server.localPort}"
            val asked = ArrayList<String>()
            e.crossSeedFinder = { q, _ ->
                asked += q
                listOf(
                    TorrentEngine.CrossSeedCandidate("Mon Film 2024 VF", film.size + 5L, "$base/1.torrent", "Indexeur d'essai"),
                    TorrentEngine.CrossSeedCandidate("Mon Film 2024 FAUX", film.size + 5L, "$base/2.torrent", "Indexeur d'essai"),
                    TorrentEngine.CrossSeedCandidate("Trop gros", 10L * film.size, "$base/3.torrent", "Indexeur d'essai"),
                )
            }
            val before = File(owned, "Mon.Film.2024.mkv").lastModified()

            assertEquals(2, e.crossSeedSearch(ownedId))
            assertEquals(listOf("Mon Film 2024"), asked)
            val states = e.crossSeeds.proposals.value.associate { it.id to it.state }
            assertEquals(CrossSeedState.ADDED, states[goodId])
            assertEquals(CrossSeedState.INCOMPLETE, states[badId])
            // the private torrent seeds from the finished torrent's files, nothing downloaded or rewritten
            assertTrue("torrent du tracker pas en partage", until(30_000) { e.transfers.value.any { it.id == goodId && it.doneBytes == it.totalBytes } })
            assertEquals(0L, e.transfers.value.first { it.id == goodId }.downRate)
            assertEquals(film.toList(), File(owned, "Mon.Film.2024.mkv").readBytes().toList())
            assertEquals(before, File(owned, "Mon.Film.2024.mkv").lastModified())
            assertTrue(File(root, "data").walkTopDown().none { it.name == "Mon Film 2024.mkv" })
            // the fake one left the list, its files never written anywhere
            assertTrue("faux candidat resté", until(10_000) { e.transfers.value.none { it.id == badId } })
            assertNull(e.crossSeeds.torrent(badId))
            // noted as searched: the background pass leaves it alone
            assertTrue(e.crossSeeds.searchedAt(ownedId) > 0)
            // and a search asked again adds nothing twice
            assertEquals(0, e.crossSeedSearch(ownedId))
            assertEquals(2, asked.size)
            filesStay(e, File(root, "ailleurs"), owned, film, goodId, ownedId)
        } finally {
            server?.close()
            e.close()
            root.deleteTree()
        }
    }

    /** The cross-seed's files are the finished torrent's: never moved, renamed nor deleted. */
    @Suppress("LongParameterList") // what the test above made
    private fun filesStay(e: TorrentEngine, elsewhere: File, owned: File, film: ByteArray, goodId: String, ownedId: String) {
        assertTrue(e.keepsFiles(goodId))
        assertTrue(e.keepsFiles(ownedId))
        val savedAt = e.torrents.value.first { it.id == goodId }.savePath
        e.move(goodId, elsewhere.path)
        e.renameFile(goodId, 0, "autre.mkv")
        Thread.sleep(1_000)
        assertEquals(savedAt, e.torrents.value.first { it.id == goodId }.savePath)
        assertTrue(File(owned, "Mon.Film.2024.mkv").isFile)
        e.remove(goodId, deleteFiles = true)
        assertTrue("cross-seed resté", until(10_000) { e.transfers.value.none { it.id == goodId } })
        Thread.sleep(1_000)
        assertEquals(film.toList(), File(owned, "Mon.Film.2024.mkv").readBytes().toList())
        assertTrue(File(owned, "Mon.Film.2024.nfo").isFile)
        // alone again, the finished torrent is free to move
        assertTrue(!e.keepsFiles(ownedId))
    }

    @Test fun aPrivateTorrentIsOnlyCrossSeededOnAPrivateTracker() = runBlocking {
        val root = Files.createTempDirectory("cross-prive").toFile()
        val e = TorrentEngine(
            File(root, "data"), File(root, "dl"),
            BtSettings(
                listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false,
                addWebTorrentTrackers = false, swarmMerge = false, crossSeed = false, crossSeedAuto = false,
            ),
        )
        var server: ServerSocket? = null
        try {
            e.start()
            val film = ByteArray(2 shl 20) { (it * 13 + 1).toByte() }
            val nfo = "notes".toByteArray()
            val owned = File(root, "Mon.Film.2024").apply { mkdirs() }
            File(owned, "Mon.Film.2024.mkv").writeBytes(film)
            File(owned, "Mon.Film.2024.nfo").writeBytes(nfo)
            val ownedBytes = e.createTorrent(CreateRequest(owned, addPublicTrackers = false, isPrivate = true, sourceTag = "MIEN"), seed = true)
            val ownedId = TorrentInfo(ownedBytes).swig().info_hashes().get_best().to_hex()
            assertTrue("torrent fini jamais prêt", until(30_000) { e.transfers.value.any { it.id == ownedId && it.doneBytes == it.totalBytes && it.totalBytes > 0 } })
            val open = candidate(e, File(root, "src/Mon Film 2024"), film, nfo, private = false)
            val other = candidate(e, File(root, "src2/Mon Film 2024"), film, nfo, private = true)
            server = serve(mapOf("/public.torrent" to open, "/prive.torrent" to other))
            val base = "http://127.0.0.1:${server.localPort}"
            var privateOnly: Boolean? = null
            e.crossSeedFinder = { _, only ->
                privateOnly = only
                listOf(
                    TorrentEngine.CrossSeedCandidate("Mon Film 2024", film.size + 5L, "$base/public.torrent", "Indexeur d'essai"),
                    TorrentEngine.CrossSeedCandidate("Mon Film 2024 autre", film.size + 5L, "$base/prive.torrent", "Indexeur d'essai"),
                )
            }
            // only the indexers are asked, and only the private candidate is kept
            assertEquals(1, e.crossSeedSearch(ownedId))
            assertEquals(true, privateOnly)
            val ids = e.crossSeeds.proposals.value.map { it.id }
            assertEquals(listOf(TorrentInfo(other).swig().info_hashes().get_best().to_hex()), ids)
            // the user adds that torrent themselves meanwhile: theirs, never judged nor removed by the cross-seed
            val otherId = ids.single()
            e.addTorrentBytes(other, AddOptions(savePath = File(root, "a-moi").path, startPaused = true))
            assertEquals(CrossSeedState.IGNORED, e.crossSeedAdd(otherId))
            assertTrue("torrent ajouté absent de la liste", until(10_000) { e.transfers.value.any { it.id == otherId } })
            assertTrue(!e.keepsFiles(otherId))
        } finally {
            server?.close()
            e.close()
            root.deleteTree()
        }
    }

    /** DG-59: the torrent removed while the sources are asked ends the search at once, without an error kept for it. */
    @Test fun aSearchEndsWithItsTorrent() = runBlocking {
        val root = Files.createTempDirectory("cross-retire").toFile()
        val e = TorrentEngine(
            File(root, "data"), File(root, "dl"),
            BtSettings(listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false, addWebTorrentTrackers = false, crossSeed = false),
        )
        try {
            e.start()
            val file = File(root, "Mon.Film.2024.mkv").apply { writeBytes(ByteArray(1 shl 20) { (it * 31).toByte() }) }
            val id = TorrentInfo(e.createTorrent(CreateRequest(file, addPublicTrackers = false), seed = true)).swig().info_hashes().get_best().to_hex()
            assertTrue("torrent fini jamais prêt", until(30_000) { e.transfers.value.any { it.id == id && it.doneBytes == it.totalBytes && it.totalBytes > 0 } })
            val asked = kotlinx.coroutines.CompletableDeferred<Unit>()
            e.crossSeedFinder = { _, _ ->
                asked.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }
            val search = async(kotlinx.coroutines.Dispatchers.IO) { e.crossSeedSearch(id) }
            asked.await()
            e.remove(id, deleteFiles = false)
            assertEquals(0, kotlinx.coroutines.withTimeout(15_000) { search.await() })
            assertEquals(0L, e.crossSeeds.searchedAt(id))
        } finally {
            e.close()
            root.deleteTree()
        }
    }
}

private const val CRLF = "\r\n"
