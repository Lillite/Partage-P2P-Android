package fr.lillite.partage.bittorrent.importer

import fr.lillite.partage.bittorrent.FilePriority
import fr.lillite.partage.core.TorrentFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * LF-1, LF-2: folders written by the real clients (not by a test that imitates them), kept in
 * « import-reel »: the same two made-up torrents, one with a category, tags, a ratio, a time limit,
 * rate limits and a file not wanted, one stopped. Nothing in them comes from a real download.
 */
class RealClientImportTest {
    private val first = "702a9118911dcf416ab95918601a877e42bef8fd"
    private val second = "32f2287133eecfbdad37faab88e44d5fff1fef8c"

    private fun folder(name: String) = DiskImportFolder(File(javaClass.getResource("/import-reel/$name")!!.toURI()))

    private fun id(t: ImportedTorrent) = TorrentFiles.inspect(t.torrentBytes).v1Hash

    private fun checkQbittorrent(version: String, path: String) {
        val scan = QbtBackup.scan(folder("qbittorrent-$version"))
        assertEquals(emptyList<ImportProblem>(), scan.problems)
        assertEquals(setOf(first, second), scan.torrents.map(::id).toSet())
        val a = scan.torrents.single { id(it) == first }
        assertEquals("Mes vacances", a.name)
        assertEquals("Films été", a.category)
        assertEquals(setOf("hd", "fr"), a.tags)
        assertEquals(path, a.savePath)
        assertEquals(2.5f, a.ratioLimit!!, 0.001f)
        assertEquals(120, a.seedMinutes)
        assertEquals(100_000, a.downloadLimit)
        assertEquals(50_000, a.uploadLimit)
        assertTrue(a.sequential)
        assertEquals(true, a.firstLast)
        assertFalse(a.paused)
        assertEquals(listOf(FilePriority.SKIP, FilePriority.NORMAL), a.filePriorities)
        assertNotNull(a.libtorrentResume)
        assertTrue(a.addedAt > 0 && a.doneAt > 0)
        val b = scan.torrents.single { id(it) == second }
        assertTrue(b.paused)
        assertNull(b.ratioLimit)
        assertNull(b.seedMinutes)
        assertEquals("", b.category)
    }

    private fun checkTransmission(version: String, path: String) {
        val scan = TransmissionImport.scan(folder("transmission-$version"))
        assertEquals(emptyList<ImportProblem>(), scan.problems)
        assertEquals(setOf(first, second), scan.torrents.map(::id).toSet())
        val a = scan.torrents.single { id(it) == first }
        assertEquals("Vacances", a.name)
        assertEquals("Films été", a.category)
        assertEquals(setOf("Films été", "hd"), a.tags)
        assertEquals(path, a.savePath)
        assertEquals(2.5f, a.ratioLimit!!, 0.001f)
        assertEquals(100_000, a.downloadLimit)
        assertEquals(50_000, a.uploadLimit)
        assertFalse(a.paused)
        assertEquals(listOf(FilePriority.SKIP, FilePriority.NORMAL), a.filePriorities)
        assertTrue(a.addedAt > 0 && a.doneAt > 0)
        val b = scan.torrents.single { id(it) == second }
        assertTrue(b.paused)
        assertNull(b.ratioLimit)
        assertEquals(0, b.downloadLimit)
        assertNull(b.filePriorities)
    }

    @Test fun qbittorrent46FolderIsReadWhole() = checkQbittorrent("4.6.3", "/tmp/imp.20GF/dl")

    @Test fun qbittorrent53FolderIsReadWhole() = checkQbittorrent("5.3.2", "/telechargements")

    @Test fun transmission40FolderIsReadWhole() = checkTransmission("4.0.5", "/tmp/imp.20GF/dl")

    @Test fun transmission41FolderIsReadWhole() = checkTransmission("4.1.5", "/telechargements")
}
