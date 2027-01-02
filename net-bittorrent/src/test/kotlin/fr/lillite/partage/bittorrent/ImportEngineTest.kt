package fr.lillite.partage.bittorrent

import fr.lillite.partage.bittorrent.importer.DiskImportFolder
import fr.lillite.partage.bittorrent.importer.ImportClient
import fr.lillite.partage.bittorrent.importer.ImportedTorrent
import fr.lillite.partage.bittorrent.importer.QbtBackup
import fr.lillite.partage.core.TransferState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/** LF-1, LF-2, LF-5: a list exported as « BT_backup » comes back whole in a fresh engine, files untouched. */
class ImportEngineTest {
    private fun settings() = BtSettings(listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false)

    @Test fun anExportedListIsImportedWithItsLabelsAndWithoutDownloadingAgain() = runBlocking {
        val root = Files.createTempDirectory("btimport").toFile()
        val dl = File(root, "dl").apply { mkdirs() }
        val folder = File(dl, "album").apply { mkdirs() }
        Random(3).nextBytes(500_000).also { File(folder, "a.bin").writeBytes(it) }
        val single = File(dl, "seul.bin").apply { writeBytes(Random(4).nextBytes(300_000)) }
        val t1 = TorrentBuilder().path(folder).generate().entry().bencode()
        val t2 = TorrentBuilder().path(single).generate().entry().bencode()

        val first = TorrentEngine(File(root, "data1"), dl, settings())
        val backup = File(root, "BT_backup").apply { mkdirs() }
        val ids: List<String>
        try {
            first.start()
            val a = first.addTorrentBytesEx(t1, AddOptions(category = "Musique", tags = setOf("flac"), ratioTarget = 2f, skipHashCheck = true)).id
            val b = first.addTorrentBytesEx(t2, AddOptions(skipHashCheck = true)).id
            ids = listOf(a, b)
            waitFor(60) { first.transfers.value.count { it.id in ids && it.state == TransferState.SEEDING } == 2 }
            first.pause(b)
            // a stopped torrent that is complete shows as « Terminé » (FINISHED), else as PAUSED
            waitFor(30) { first.transfers.value.any { it.id == b && it.state in stoppedStates } }
            first.setDisplayName(a, "Mon album")
            // resume data written for both before the export
            waitFor(30) { first.exportForQbittorrent(a) != null && first.exportForQbittorrent(b) != null }
            first.exportAllForQbittorrent().files.forEach { (name, bytes) -> File(backup, name).writeBytes(bytes) }
        } finally { first.stop() }
        assertTrue(File(backup, "queue").readText().lines().filter { it.isNotBlank() }.containsAll(ids))

        val scan = QbtBackup.scan(DiskImportFolder(backup))
        assertEquals(2, scan.torrents.size)
        assertTrue(scan.problems.isEmpty())
        val second = TorrentEngine(File(root, "data2"), File(root, "ailleurs"), settings())
        try {
            second.start()
            scan.torrents.forEach { t -> assertFalse(second.importTorrent(t, dl.absolutePath, recheck = false).duplicate) }
            waitFor(60) { second.transfers.value.any { it.id == ids[0] && it.state == TransferState.SEEDING } }
            waitFor(30) { second.transfers.value.any { it.id == ids[1] && it.state in stoppedStates } }
            val a = second.torrents.value.single { it.id == ids[0] }
            assertEquals("Musique", a.category)
            assertEquals(setOf("flac"), a.tags)
            assertEquals(dl.absolutePath, File(a.savePath).absolutePath)
            assertEquals(2f, second.shareLimits(ids[0]).first!!, 0.001f)
            waitFor(10) { second.torrents.value.single { t -> t.id == ids[0] }.name == "Mon album" }
            // a second import of the same torrent never replaces it
            assertTrue(second.importTorrent(scan.torrents[0], dl.absolutePath, recheck = false).duplicate)
        } finally { second.stop() }

        // without libtorrent resume data (Transmission, µTorrent) the files are checked, then shared
        val third = TorrentEngine(File(root, "data3"), File(root, "ailleurs3"), settings())
        try {
            third.start()
            val t = ImportedTorrent(
                ImportClient.TRANSMISSION, t1, savePath = dl.absolutePath, category = "Musique", paused = false, origin = "x.resume",
                downloaded = 1L shl 30, addedAt = 1_000_000, doneAt = 1_000_100,
            )
            third.importTorrent(t, dl.absolutePath, recheck = false)
            waitFor(60) { third.transfers.value.any { it.id == ids[0] && it.state == TransferState.SEEDING } }
            assertEquals(TorrentOrigin.IMPORT, third.history[ids[0]]!!.origin)
            // LD-20, LC-8: what the other client downloaded is the user's, never erased by itself
            val before = dl.walkTopDown().filter { it.isFile }.associate { it.path to it.length() }
            assertEquals(emptyList<Any>(), third.autoRemovePreview(AutoRemove(ageDays = 1, minFreeMiB = 1L shl 40, withFiles = true)))
            third.endAction(ids[0], EndAction.REMOVE_FILES, "essai")
            waitFor(20) { third.transfers.value.none { it.id == ids[0] } }
            kotlinx.coroutines.delay(1_500)
            assertEquals(before, dl.walkTopDown().filter { it.isFile }.associate { it.path to it.length() })
        } finally { third.stop() }
    }

    /** LF-1: the folder a real qBittorrent 5.3.2 wrote (its data is not here): accepted by the engine, choices kept. */
    @Test fun aFolderWrittenByARealQbittorrentIsTakenByTheEngine() = runBlocking {
        val root = Files.createTempDirectory("btreal").toFile()
        val dl = File(root, "dl").apply { mkdirs() }
        val scan = QbtBackup.scan(DiskImportFolder(File(javaClass.getResource("/import-reel/qbittorrent-5.3.2")!!.toURI())))
        val e = TorrentEngine(File(root, "data"), dl, settings())
        try {
            e.start()
            val ids = scan.torrents.associate { t -> t.name to e.importTorrent(t, dl.absolutePath, recheck = false).id }
            waitFor(30) { e.torrents.value.count { it.id in ids.values } == 2 }
            val named = ids.getValue("Mes vacances")
            waitFor(30) { e.torrents.value.single { it.id == named }.name == "Mes vacances" }
            val row = e.torrents.value.single { it.id == named }
            assertEquals("Films été", row.category)
            assertEquals(setOf("hd", "fr"), row.tags)
            assertEquals(2.5f, e.shareLimits(named).first!!, 0.001f)
            assertEquals(listOf(FilePriority.SKIP, FilePriority.NORMAL), e.filePriorities(named))
        } finally { e.stop() }
    }

    @Test fun similarTorrentsAndReplacedTrackers() = runBlocking {
        val root = Files.createTempDirectory("btsimilar").toFile()
        val dl = File(root, "dl").apply { mkdirs() }
        val shared = Random(5).nextBytes(2_200_000)
        val one = File(dl, "un").apply { mkdirs() }.also { File(it, "film.bin").writeBytes(shared) }
        val two = File(dl, "deux").apply { mkdirs() }
        File(two, "film.bin").writeBytes(shared)
        File(two, "bonus.bin").writeBytes(Random(6).nextBytes(1000))
        val t1 = TorrentBuilder().path(one).generate().entry().bencode()
        val t2 = TorrentBuilder().path(two).addTracker("udp://a.example:1/announce").generate().entry().bencode()
        val e = TorrentEngine(File(root, "data"), dl, settings())
        try {
            e.start()
            val a = e.addTorrentBytesEx(t1, AddOptions(skipHashCheck = true)).id
            val b = e.addTorrentBytesEx(t2, AddOptions(skipHashCheck = true)).id
            waitFor(30) { e.transfers.value.count { it.id in setOf(a, b) } == 2 }
            val got = e.similarTo(a)
            assertEquals(listOf(b), got.map { it.facts.id })
            // hybrid torrents: the same file has the same BEP 52 root, whatever the folder
            assertEquals(SimilarTorrents.Why.SAME_CONTENT, got.single().why)
            assertEquals(SIMILAR_LIST, got.single().facts.where)
            assertTrue(e.replaceTrackers(b, listOf(listOf("udp://b.example:2/announce", "javascript:x"), listOf("https://c.example/announce"))))
            val urls = e.detail(b)!!.trackers.map { it.url }
            assertTrue(urls.containsAll(listOf("udp://b.example:2/announce", "https://c.example/announce")))
            assertFalse("udp://a.example:1/announce" in urls || "javascript:x" in urls)
            assertFalse(e.replaceTrackers("0".repeat(40), emptyList()))
        } finally { e.stop() }
    }

    private val stoppedStates = setOf(TransferState.PAUSED, TransferState.FINISHED)

    private fun waitFor(seconds: Int, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) {
            if (runCatching(condition).getOrDefault(false)) return
            Thread.sleep(250)
        }
        throw AssertionError("Délai dépassé")
    }
}
