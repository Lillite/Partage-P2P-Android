package fr.lillite.partage.bittorrent

import fr.lillite.partage.bittorrent.importer.ClientCatalog
import fr.lillite.partage.bittorrent.importer.DiskImportFolder
import fr.lillite.partage.core.Bencoding
import fr.lillite.partage.core.TorrentFiles
import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.core.index.DataSetFormats
import fr.lillite.partage.core.index.SqliteTorrentStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** RS-113: a client's folder enters the catalogue as a list of its own, removed in one go. */
class ClientCatalogIndexTest {
    private lateinit var dir: File
    private lateinit var index: DhtIndex
    private lateinit var store: SqliteTorrentStore

    @Before fun open() {
        dir = Files.createTempDirectory("catalogue-client").toFile()
        store = SqliteTorrentStore.open(File(dir, "i.db")) ?: error("SQLite intégré introuvable")
        index = DhtIndex(File(dir, "i.jsonl"), disk = store)
    }

    @After fun close() {
        runCatching { store.close() }
        dir.deleteTree()
    }

    private fun torrent(name: String, private: Boolean = false): ByteArray {
        val info = linkedMapOf<String, Any>("name" to name, "piece length" to 16384L, "pieces" to ByteArray(20), "length" to 1000L)
        if (private) info["private"] = 1L
        return Bencoding.encode(mapOf("info" to info))
    }

    @Test fun rs113TheFolderIsAListOfTheClientsNameAndLeavesInOneGo() {
        val backup = File(dir, "BT_backup").apply { mkdirs() }
        val names = listOf("Premier film", "Deuxième album", "Troisième livre")
        val hashes = names.map { n -> torrent(n).also { File(backup, "${TorrentFiles.inspect(it).v1Hash}.torrent").writeBytes(it) }.let { TorrentFiles.inspect(it).v1Hash!! } }
        File(backup, "prive.torrent").writeBytes(torrent("Privé", private = true))
        val tally = DataSetFormats.Tally()
        val pass = ImportPass(index, File(dir, "reprise.txt"), null, null, "qBittorrent", {})
        val added = pass.part(ClientCatalog.rows(DiskImportFolder(backup), 1_000L, tally))
        val report = pass.report(added, tally.privates, tally.unreadable, 0)
        assertEquals(3, report.added)
        assertEquals(1, report.privates)
        hashes.forEach { assertEquals(listOf("qBittorrent"), index.originsOf(it)) }
        assertEquals(true, index.hasOrigin("qBittorrent"))
        // removed like any list: what only this folder gave goes
        index.removeOriginOrFail("qBittorrent")
        assertTrue(hashes.none { index.originsOf(it).isNotEmpty() })
        assertEquals(false, index.hasOrigin("qBittorrent"))
    }
}
