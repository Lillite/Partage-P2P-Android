package fr.lillite.partage.bittorrent.importer

import fr.lillite.partage.core.Bencoding
import fr.lillite.partage.core.TorrentFiles
import fr.lillite.partage.core.index.DataSetFormats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** RS-113: the folders of qBittorrent, Transmission, Deluge and libtorrent, read into the catalogue. */
class ClientCatalogTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun info(name: String, private: Boolean = false): Map<String, Any> {
        val i = linkedMapOf<String, Any>("name" to name, "piece length" to 16384L, "pieces" to ByteArray(20), "length" to 1000L)
        if (private) i["private"] = 1L
        return i
    }

    private fun torrent(name: String, private: Boolean = false, announce: String? = "udp://tracker.example:1337/announce"): ByteArray =
        Bencoding.encode(if (announce == null) mapOf("info" to info(name, private)) else mapOf("announce" to announce, "info" to info(name, private)))

    /** A private tracker's address: its personal key gives it away (no real site). */
    private val keyed = "https://tracker.example/announce?passkey=0123456789abcdef0123"

    private fun resumeWith(trackers: List<String>, extra: Map<String, Any> = emptyMap()) =
        Bencoding.encode(mapOf("save_path" to "/dl", "trackers" to trackers.map { listOf(it) }) + extra)

    private fun id(t: ByteArray) = TorrentFiles.inspect(t).v1Hash!!

    private fun write(dir: File, name: String, bytes: ByteArray) = File(dir, name).also { it.parentFile.mkdirs() }.writeBytes(bytes)

    @Test fun rs113TheFoldersOfTheThreeClientsFillTheCatalogue() {
        val root = tmp.newFolder("copie")
        // qBittorrent: BT_backup, Transmission: torrents (with resume beside), Deluge: state
        val q = torrent("Film de qBittorrent")
        val t = torrent("Album de Transmission")
        val d = torrent("Livre de Deluge")
        write(root, "BT_backup/${id(q)}.torrent", q)
        write(root, "BT_backup/${id(q)}.fastresume", Bencoding.encode(mapOf("save_path" to "/dl")))
        write(root, "torrents/album.torrent", t)
        write(root, "resume/album.resume", Bencoding.encode(mapOf("destination" to "/dl")))
        write(root, "state/${id(d)}.torrent", d)
        write(root, "state/torrents.fastresume", Bencoding.encode(mapOf(id(d) to Bencoding.encode(mapOf("save_path" to "/dl")))))
        val tally = DataSetFormats.Tally()
        val rows = ClientCatalog.rows(DiskImportFolder(root), 1_000L, tally).toList()
        assertEquals(setOf(id(q), id(t), id(d)), rows.map { it.hash }.toSet())
        assertEquals(setOf("Film de qBittorrent", "Album de Transmission", "Livre de Deluge"), rows.map { it.name }.toSet())
        assertEquals(0, tally.unreadable)
        assertEquals(0, tally.privates)
    }

    @Test fun rs113AChosenTorrentsFolderAloneIsReadToo() {
        // Transmission's « torrents » folder picked itself, without its resume data
        val dir = tmp.newFolder("torrents")
        val a = torrent("Alpha")
        val b = torrent("Beta")
        write(dir, "alpha.torrent", a)
        write(dir, "beta.torrent", b)
        val rows = ClientCatalog.rows(DiskImportFolder(dir)).toList()
        assertEquals(setOf(id(a), id(b)), rows.map { it.hash }.toSet())
    }

    @Test fun rs113MetadataKeptInsideResumeDataIsReadWithItsOwnHash() {
        // an older qBittorrent, or libtorrent's own resume data: no .torrent, « info » inside
        val dir = tmp.newFolder("BT_backup")
        val full = torrent("Dans la reprise")
        val raw = Bencoding.decodeSpanned(full).raw("info")!!
        val resume = Bencoding.encode(mapOf("save_path" to "/dl", "info" to Bencoding.Raw(raw)))
        write(dir, "ancien.fastresume", resume)
        write(dir, "autre.resume", resume)
        // resume data without metadata (a magnet never resolved) is no torrent, and no failure
        write(dir, "magnet.fastresume", Bencoding.encode(mapOf("save_path" to "/dl")))
        val tally = DataSetFormats.Tally()
        val rows = ClientCatalog.rows(DiskImportFolder(dir), tally = tally).toList()
        assertEquals(listOf(id(full), id(full)), rows.map { it.hash })
        assertEquals(0, tally.unreadable)
    }

    @Test fun rs113PrivateTorrentsStayOutOfTheCatalogueAndAreCounted() {
        val dir = tmp.newFolder("BT_backup")
        val open = torrent("Public")
        val flagged = torrent("Privé par son drapeau", private = true)
        // a private tracker's torrent without the flag: its personal key gives it away
        val keyed = torrent("Privé par sa clé", announce = "https://tracker.example/announce?passkey=0123456789abcdef0123")
        listOf(open, flagged, keyed).forEach { write(dir, "${id(it)}.torrent", it) }
        val tally = DataSetFormats.Tally()
        val rows = ClientCatalog.rows(DiskImportFolder(dir), tally = tally).toList()
        assertEquals(listOf(id(open)), rows.map { it.hash })
        assertEquals(2, tally.privates)
    }

    @Test fun rs113ADamagedTorrentIsCountedUnreadableAndTheOthersStillCome() {
        val dir = tmp.newFolder("torrents")
        val good = torrent("Bon")
        write(dir, "bon.torrent", good)
        write(dir, "abime.torrent", "d4:infoi1e".toByteArray())
        val tally = DataSetFormats.Tally()
        val rows = ClientCatalog.rows(DiskImportFolder(dir), tally = tally).toList()
        assertEquals(listOf(id(good)), rows.map { it.hash })
        assertEquals(1, tally.unreadable)
    }

    @Test fun rs113TheFilesAreCountedWithoutBeingRead() {
        val root = tmp.newFolder("copie")
        write(root, "a.torrent", torrent("A"))
        write(root, "torrents/b.torrent", torrent("B"))
        write(root, "state/c.torrent", torrent("C"))
        write(root, "state/torrents.fastresume", Bencoding.encode(emptyMap<String, Any>()))
        write(root, "BT_backup/d.fastresume", Bencoding.encode(mapOf("save_path" to "/x")))
        write(root, "BT_backup/notes.txt", "rien".toByteArray())
        var reads = 0
        val counting = object : ImportFolder {
            val disk = DiskImportFolder(root)
            override fun list(dir: String) = disk.list(dir)
            override fun read(path: String, max: Int) = disk.read(path, max).also { reads++ }
        }
        // a, b, c, and d (resume data that may hold metadata); Deluge's one file and the rest are not torrents
        assertEquals(4, ClientCatalog.files(counting).count())
        assertEquals(0, reads)
    }

    @Test fun rs113QbittorrentKeepsTheTrackersInItsResumeDataAndAPrivateOneStaysOut() {
        // qBittorrent 4.4+: the .torrent holds « info » alone, the trackers are in the .fastresume
        val dir = tmp.newFolder("BT_backup")
        val open = torrent("Ouvert", announce = null)
        val hidden = torrent("Tracker privé sans drapeau", announce = null)
        write(dir, "${id(open)}.torrent", open)
        write(dir, "${id(open)}.fastresume", resumeWith(listOf("udp://tracker.example:1337/announce")))
        write(dir, "${id(hidden)}.torrent", hidden)
        write(dir, "${id(hidden)}.fastresume", resumeWith(listOf(keyed)))
        // and an older one, its « info » inside resume data that also names the private tracker
        val inside = torrent("Dans la reprise, privé", announce = null)
        val raw = Bencoding.decodeSpanned(inside).raw("info")!!
        write(dir, "ancien.fastresume", resumeWith(listOf(keyed), mapOf("info" to Bencoding.Raw(raw))))
        val tally = DataSetFormats.Tally()
        val rows = ClientCatalog.rows(DiskImportFolder(dir), tally = tally).toList()
        assertEquals(listOf(id(open)), rows.map { it.hash })
        assertEquals(2, tally.privates)
    }

    @Test fun rs113DelugeKeepsTheTrackersInItsOneFileAndAPrivateOneStaysOut() {
        val state = tmp.newFolder("state")
        val open = torrent("Ouvert", announce = null)
        val hidden = torrent("Privé chez Deluge", announce = null)
        write(state, "${id(open)}.torrent", open)
        write(state, "${id(hidden)}.torrent", hidden)
        write(state, LibtorrentResumeImport.DELUGE_RESUME, Bencoding.encode(mapOf(
            id(open) to resumeWith(listOf("udp://tracker.example:1337/announce")),
            id(hidden) to resumeWith(listOf(keyed)),
        )))
        val tally = DataSetFormats.Tally()
        val rows = ClientCatalog.rows(DiskImportFolder(state), tally = tally).toList()
        assertEquals(listOf(id(open)), rows.map { it.hash })
        assertEquals(1, tally.privates)
    }

    @Test fun rs113TrackersAddedKeepTheTorrentsHash() {
        val t = torrent("Même empreinte", announce = null)
        val with = ClientCatalog.withTrackers(t, resumeWith(listOf("udp://a.example:1/announce", "udp://b.example:2/announce")))
        assertEquals(id(t), id(with))
        val tiers = (Bencoding.decode(with) as Map<*, *>)["announce-list"] as List<*>
        assertEquals(2, tiers.size)
    }

    @Test fun rs113DamagedResumeDataIsCountedUnreadable() {
        val dir = tmp.newFolder("BT_backup")
        write(dir, "abime.fastresume", "d4:info".toByteArray())
        val tally = DataSetFormats.Tally()
        assertEquals(0, ClientCatalog.rows(DiskImportFolder(dir), tally = tally).count())
        assertEquals(1, tally.unreadable)
    }

    @Test fun rs113TheListIsNamedAfterTheClientTheFolderComesFrom() {
        fun folder(vararg files: String) = tmp.newFolder().also { d -> files.forEach { write(d, it, "x".toByteArray()) } }.let(::DiskImportFolder)
        val chosen = ImportClient.QBITTORRENT
        assertEquals(ClientCatalog.DELUGE, ClientCatalog.originOf(folder("state/torrents.fastresume", "state/a.torrent"), chosen))
        assertEquals(ClientCatalog.DELUGE, ClientCatalog.originOf(folder("torrents.fastresume.bak"), chosen))
        assertEquals(ClientCatalog.UTORRENT, ClientCatalog.originOf(folder("resume.dat", "a.torrent"), chosen))
        assertEquals(ClientCatalog.QBITTORRENT, ClientCatalog.originOf(folder("BT_backup/a.fastresume"), ImportClient.TRANSMISSION))
        assertEquals(ClientCatalog.TRANSMISSION, ClientCatalog.originOf(folder("resume/a.resume", "torrents/a.torrent"), chosen))
        assertEquals(ClientCatalog.LIBTORRENT, ClientCatalog.originOf(folder("a.resume"), ImportClient.LIBTORRENT))
        // nothing tells: the client chosen, by a name that is the same in every language
        assertEquals(ClientCatalog.TRANSMISSION, ClientCatalog.originOf(folder("a.torrent"), ImportClient.TRANSMISSION))
    }
}
