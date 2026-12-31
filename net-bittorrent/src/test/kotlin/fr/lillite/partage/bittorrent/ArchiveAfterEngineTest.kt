package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/** CF-91 : à quel torrent, public ou privé, appartient une archive, et comment un torrent la laisse partir. */
class ArchiveAfterEngineTest {
    private val root: File = Files.createTempDirectory("bt-archives").toFile()
    private val dl = File(root, "dl").apply { mkdirs() }
    private val options = BtSettings(listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false)
    private var engine: TorrentEngine? = null

    @After fun clean() {
        engine?.close()
        root.deleteTree()
    }

    private fun start() = TorrentEngine(File(root, "data"), dl, options).also {
        engine = it
        it.start()
    }

    /** Un torrent « [name] » d'une archive et d'une vidéo, déjà sur le disque. */
    private fun pack(name: String, private: Boolean = false, tracker: String? = null): ByteArray {
        val dir = File(dl, name).apply { mkdirs() }
        File(dir, "pack.zip").writeBytes(Random(name.hashCode()).nextBytes(700_000))
        File(dir, "film.mkv").writeBytes(Random(name.hashCode() + 1).nextBytes(500_000))
        return TorrentBuilder().path(dir).setPrivate(private).apply { tracker?.let { addTracker(it) } }.generate().entry().bencode()
    }

    private suspend fun waitFor(what: String, ok: () -> Boolean) {
        repeat(300) {
            if (ok()) return
            delay(200)
        }
        throw AssertionError("$what : ${engine?.transfers?.value}")
    }

    private suspend fun seeded(e: TorrentEngine, bytes: ByteArray): String {
        val id = e.addTorrentBytes(bytes)
        waitFor("en partage") { e.transfers.value.any { it.id == id && it.state == TransferState.SEEDING } }
        return id
    }

    @Test fun eachFileSaysWhetherAPrivateTorrentUsesIt() = runBlocking {
        val e = start()
        seeded(e, pack("public"))
        seeded(e, pack("drapeau", private = true))
        seeded(e, pack("tracker", tracker = "https://tracker.prive.invalid/0123456789abcdef0123456789abcdef/announce"))
        // le même dossier, partagé par un torrent public et un privé : le privé compte
        seeded(e, pack("deux"))
        seeded(e, pack("deux", private = true))
        val expected = mapOf("public" to false, "drapeau" to true, "tracker" to true, "deux" to true)
        fun read(files: Map<String, Boolean>?) = expected.keys.associateWith { files?.get(File(dl, "$it/pack.zip").absolutePath) }
        assertEquals(expected, read(e.filesInUse()))
        e.close()
        assertEquals("arrêté", expected, read(e.filesSaved()))
        val again = start()
        assertEquals("pendant la reprise", expected, read(again.filesInUse()))
    }

    @Test fun aDeletedArchiveNeitherBreaksItsTorrentNorComesBack() = runBlocking {
        var e = start()
        val id = seeded(e, pack("public"))
        val archive = File(dl, "public/pack.zip")
        assertFalse("un fichier d'aucun torrent", e.letGo(setOf(File(dl, "autre.zip").absolutePath)))
        assertTrue(e.letGo(setOf(archive.absolutePath)))
        assertTrue(archive.delete())
        waitFor("en pause, terminé") { e.transfers.value.any { it.id == id && it.state == TransferState.FINISHED } }
        e.close()
        assertFalse("arrêté : rien ne peut être lâché", e.letGo(setOf(archive.absolutePath)))
        e = start()
        waitFor("revenu en pause") { e.transfers.value.any { it.id == id && it.state == TransferState.FINISHED } }
        // même relancé à la main, rien n'est à retélécharger et le reste du torrent se partage encore
        e.resume(id)
        waitFor("reparti") { e.transfers.value.any { it.id == id && it.state == TransferState.SEEDING } }
        delay(3_000)
        val t = e.transfers.value.first { it.id == id }
        assertEquals(t.toString(), TransferState.SEEDING, t.state)
        assertFalse("jamais recréée", archive.exists())
        assertTrue(File(dl, "public/film.mkv").exists())
    }
}
