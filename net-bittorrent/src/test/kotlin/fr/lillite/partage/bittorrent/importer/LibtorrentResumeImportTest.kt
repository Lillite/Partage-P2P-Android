package fr.lillite.partage.bittorrent.importer

import fr.lillite.partage.core.Bencoding
import fr.lillite.partage.core.TorrentFiles
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** RS-113: Deluge's « state » folder and libtorrent's « .resume » files, taken over with their pieces. */
class LibtorrentResumeImportTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun torrent(name: String): ByteArray =
        Bencoding.encode(mapOf("info" to mapOf("name" to name, "piece length" to 16384L, "pieces" to ByteArray(40), "length" to 30000L)))

    private fun id(t: ByteArray) = TorrentFiles.inspect(t).v1Hash!!

    private fun resume(savePath: String, paused: Boolean, added: Long) = Bencoding.encode(mapOf(
        "file-format" to "libtorrent resume file", "save_path" to savePath, "paused" to (if (paused) 1L else 0L),
        "auto_managed" to 0L, "pieces" to byteArrayOf(1, 0), "added_time" to added, "total_uploaded" to 7L,
    ))

    @Test fun rs113DelugeStateIsTakenOverWithItsResumeData() {
        val dir = tmp.newFolder("state")
        val a = torrent("Alpha")
        val b = torrent("Beta")
        File(dir, "${id(a)}.torrent").writeBytes(a)
        File(dir, "${id(b)}.torrent").writeBytes(b)
        val ra = resume("/home/u/Téléchargements", paused = true, added = 2_000)
        // Deluge keeps each torrent's resume data as bencoded text; anything else is told, never encoded again
        val all = Bencoding.encode(mapOf(
            id(a) to ra,
            id(b) to resume("/media/disque", paused = false, added = 1_000),
            "pas-une-empreinte" to ra,
            "0".repeat(40) to Bencoding.decode(ra),
        ))
        File(dir, LibtorrentResumeImport.DELUGE_RESUME).writeBytes(all)
        val scan = LibtorrentResumeImport.scan(DiskImportFolder(dir))
        assertEquals(listOf(id(b), id(a)), scan.torrents.map { id(it.torrentBytes) })
        val alpha = scan.torrents[1]
        assertEquals(ImportClient.LIBTORRENT, alpha.client)
        assertEquals("/home/u/Téléchargements", alpha.savePath)
        assertTrue(alpha.paused)
        assertEquals(7L, alpha.uploaded)
        // the pieces it had come with it: libtorrent's own resume data, byte for byte
        assertArrayEquals(ra, alpha.libtorrentResume)
        assertEquals("/media/disque", scan.torrents[0].savePath)
        assertEquals(2, scan.problems.size)
    }

    @Test fun rs113ResumeFilesAreReadWithTheirTorrentOrTheMetadataInside() {
        val dir = tmp.newFolder("reprise")
        val a = torrent("Avec son torrent")
        val b = torrent("Métadonnées dedans")
        File(dir, "a.torrent").writeBytes(a)
        File(dir, "a.resume").writeBytes(resume("/dl/a", paused = false, added = 1))
        val inside = Bencoding.encode(mapOf("save_path" to "/dl/b", "info" to Bencoding.Raw(Bencoding.decodeSpanned(b).raw("info")!!)))
        File(dir, "b.fastresume").writeBytes(inside)
        File(dir, "sans.resume").writeBytes(resume("/dl/c", paused = false, added = 3))
        val scan = LibtorrentResumeImport.scan(DiskImportFolder(dir))
        // in the order they were added (the one with no date first)
        assertEquals(listOf(id(b), id(a)), scan.torrents.map { id(it.torrentBytes) })
        assertEquals("/dl/b", scan.torrents[0].savePath)
        assertEquals(listOf("sans.resume"), scan.problems.map { it.origin })
    }

    @Test fun rs113ADamagedDelugeFileIsToldAndTheResumeFilesStillCome() {
        val dir = tmp.newFolder("state")
        val a = torrent("Seul")
        File(dir, "a.torrent").writeBytes(a)
        File(dir, "a.resume").writeBytes(resume("/dl", paused = false, added = 1))
        File(dir, LibtorrentResumeImport.DELUGE_RESUME).writeBytes("d3:abc".toByteArray())
        val scan = LibtorrentResumeImport.scan(DiskImportFolder(dir))
        assertEquals(listOf(id(a)), scan.torrents.map { id(it.torrentBytes) })
        assertEquals(listOf(LibtorrentResumeImport.DELUGE_RESUME), scan.problems.map { it.origin })
    }

    @Test fun rs113DelugesBackupIsReadWhenItsFileIsDamaged() {
        val dir = tmp.newFolder("state")
        val a = torrent("Sauvé par la copie")
        File(dir, "${id(a)}.torrent").writeBytes(a)
        File(dir, LibtorrentResumeImport.DELUGE_RESUME).writeBytes("d3:abc".toByteArray())
        File(dir, LibtorrentResumeImport.DELUGE_BACKUP).writeBytes(Bencoding.encode(mapOf(id(a) to resume("/dl", paused = false, added = 1))))
        val scan = LibtorrentResumeImport.scan(DiskImportFolder(dir))
        assertEquals(listOf(id(a)), scan.torrents.map { id(it.torrentBytes) })
        assertTrue(scan.problems.isEmpty())
    }
}
