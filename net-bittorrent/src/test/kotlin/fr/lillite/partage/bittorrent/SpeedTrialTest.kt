package fr.lillite.partage.bittorrent

import fr.lillite.partage.bittorrent.SpeedBrake.Cause
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.nio.file.Files
import kotlin.concurrent.thread
import kotlin.random.Random

/** OPT-20: a trial with the real engine measures, names what held it back, and leaves nothing. */
class SpeedTrialTest {
    private val root: File = Files.createTempDirectory("essai-vitesse").toFile()
    private val engines = ArrayList<TorrentEngine>()
    private val quiet = BtSettings(dht = false, upnp = false, natpmp = false, addFallbackTrackers = false, addWebTorrentTrackers = false, limitLanPeers = true, lsd = false)
    private val folder = File(root, "moi/dl/essai")

    @After fun close() {
        engines.forEach { it.close() }
        root.deleteTree()
    }

    private fun engine(name: String, s: BtSettings = quiet) =
        TorrentEngine(File(root, "$name/data"), File(root, "$name/dl").apply { mkdirs() }, s.copy(listenPort = TestPorts.free())).also {
            engines += it
            it.start()
        }

    private fun torrent(): ByteArray {
        val f = File(root, "semeur/dl/image.iso")
        f.parentFile!!.mkdirs()
        f.writeBytes(Random(3).nextBytes(32 shl 20))
        return TorrentBuilder().path(f).generate().entry().bencode()
    }

    /** The seed knows where the trial listens and calls it: a .torrent names no peer. */
    private fun seedTo(me: TorrentEngine, data: ByteArray, limit: Int = 1 shl 20): TorrentEngine {
        val seed = engine("semeur", quiet.copy(uploadLimit = limit, autoUploadLimit = false))
        val id = runBlocking { seed.addTorrentBytes(data) }
        waitFor("semeur prêt") { seed.transfers.value.any { it.id == id && it.progress >= 1f } }
        // called too early, it would refuse a torrent it does not have yet, and the next call comes much later
        thread(isDaemon = true) {
            while (me.receivedBy(id) == null) Thread.sleep(50)
            seed.connectPeer(id, "127.0.0.1", TestPorts.listening(me))
        }
        return seed
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 45_000
        while (System.currentTimeMillis() < end) {
            if (condition()) return
            Thread.sleep(100)
        }
        error("$what ; vu : ${engines.lastOrNull()?.let { e -> e.torrents.value.map { it.state to e.brake(it.id) } }}")
    }

    @Test fun measuresThenRemovesEverything() {
        val data = torrent()
        val me = engine("moi", quiet.copy(preallocate = true))
        seedTo(me, data)
        // a lone seed only accepts us at its next round, up to 15 s later
        val r = runBlocking { SpeedTrial(me).run(data, folder, SpeedTrial.Plan(30_000, Long.MAX_VALUE)) }
        assertTrue("reçu ${r.curve.bytes}", r.curve.bytes > 2 shl 20)
        assertTrue("au plus le débit du semeur : ${r.curve.best()}", r.curve.best() in 1L..(3L shl 20) / 2)
        assertEquals(Cause.SOURCES, r.brake?.cause)
        waitFor("retiré de la liste") { me.torrents.value.isEmpty() }
        assertFalse("dossier de l'essai", folder.exists())
        assertTrue("historique", me.history.entries.value.isEmpty())
    }

    @Test fun stopsAtTheVolume() {
        val data = torrent()
        val me = engine("moi")
        seedTo(me, data, limit = 0)
        val start = System.nanoTime()
        val r = runBlocking { SpeedTrial(me).run(data, folder, SpeedTrial.Plan(60_000, 4L shl 20)) }
        assertTrue(r.curve.bytes >= 4L shl 20)
        assertTrue((System.nanoTime() - start) / 1_000_000_000 < 50)
    }

    @Test fun aTorrentOfTheUserIsNeverTouched() {
        val data = torrent()
        val me = engine("moi")
        val id = runBlocking { me.addTorrentBytes(data) }
        waitFor("ajouté") { me.torrents.value.any { it.id == id } }
        assertThrows(SpeedTrial.AlreadyThere::class.java) { runBlocking { SpeedTrial(me).run(data, folder, SpeedTrial.Plan(2_000, 1)) } }
        Thread.sleep(1_500)
        assertTrue(me.torrents.value.any { it.id == id })
        assertEquals(1, me.history.entries.value.size)
    }

    @Test fun cancelledItIsRemovedToo() {
        val data = torrent()
        val me = engine("moi")
        seedTo(me, data)
        runBlocking {
            val job = CoroutineScope(Dispatchers.IO).launch { SpeedTrial(me).run(data, folder, SpeedTrial.Plan(60_000, Long.MAX_VALUE)) }
            while ((me.torrents.value.firstOrNull()?.downloadedTotal ?: 0) == 0L) delay(200)
            job.cancelAndJoin()
        }
        waitFor("retiré de la liste") { me.torrents.value.isEmpty() }
        assertFalse(folder.exists())
    }

    /** The app killed during a trial: it is not in the list after the restart, and its file is gone. */
    @Test fun cutShortItIsRemovedAtTheNextStart() {
        val data = torrent()
        val me = engine("moi")
        seedTo(me, data)
        val file = File(folder, "image.iso")
        val id = runBlocking { me.addTorrentBytes(data, AddOptions(savePath = folder.absolutePath, keepPlace = true, trial = true)) }
        waitFor("fichier commencé") { file.length() > 0 && File(root, "moi/data").walk().any { it.name == "$id.resume" } }
        engines -= me
        me.close()
        assertTrue(file.exists())
        val again = engine("moi")
        waitFor("fichier et dossier retirés") { !folder.exists() }
        Thread.sleep(1_500)
        assertTrue(again.torrents.value.isEmpty())
        assertNull(again.receivedBy(id))
        assertTrue(again.history.entries.value.isEmpty())
    }

    /** Finished, its files are about to go: they are not listed among the downloads, where they could be opened or deleted. */
    @Test fun itsFilesAreNotListedAmongTheFinishedOnes() {
        val data = torrent()
        val me = engine("moi")
        seedTo(me, data, limit = 0)
        val id = runBlocking { me.addTorrentBytes(data, AddOptions(savePath = folder.absolutePath, keepPlace = true, trial = true)) }
        waitFor("terminé") { me.torrents.value.any { it.id == id && it.progress >= 1f } }
        assertTrue(File(folder, "image.iso").exists())
        assertEquals(emptyList<File>(), me.finishedFiles())
    }

    /** Stopped while the torrent is being added: it is added all the same, so it has to be removed. */
    @Test fun cancelledDuringTheAddItIsRemovedToo() {
        val data = torrent()
        val me = engine("moi")
        runBlocking {
            repeat(8) { i ->
                val job = launch(Dispatchers.IO) { SpeedTrial(me).run(data, folder, SpeedTrial.Plan(60_000, Long.MAX_VALUE)) }
                delay(i * 4L)
                job.cancelAndJoin()
            }
        }
        Thread.sleep(2_500)
        assertTrue(me.torrents.value.isEmpty())
        assertFalse(folder.exists())
    }

    @Test fun pausedItGivesNoFalseResult() {
        val data = torrent()
        val me = engine("moi")
        val id = me.preview(data).id
        listOf({ me.pause(id) }, { me.pauseAll() }).forEach { pause ->
            thread(isDaemon = true) {
                while (me.receivedBy(id) == null) Thread.sleep(50)
                Thread.sleep(1_000)
                pause()
            }
            assertThrows(SpeedTrial.Interrupted::class.java) { runBlocking { SpeedTrial(me).run(data, folder, SpeedTrial.Plan(30_000, Long.MAX_VALUE)) } }
            waitFor("retiré de la liste") { me.torrents.value.isEmpty() }
        }
    }

    /** Its end would take the files of the user's add with it: said, and possible right after. */
    @Test fun theUserCannotAddItDuringTheTrialButCanAfter() {
        val data = torrent()
        val me = engine("moi")
        val id = me.preview(data).id
        runBlocking {
            val job = launch(Dispatchers.IO) { SpeedTrial(me).run(data, folder, SpeedTrial.Plan(60_000, Long.MAX_VALUE)) }
            while (me.receivedBy(id) == null) delay(50)
            assertTrue(me.isTrial(id))
            val said = runCatching { me.addTorrentBytes(data) }.exceptionOrNull()?.message.orEmpty()
            assertTrue(said, "essai de vitesse" in said)
            job.cancelAndJoin()
        }
        waitFor("retiré de la liste") { me.torrents.value.isEmpty() }
        runBlocking { me.addTorrentBytes(data) }
        assertFalse("un vrai téléchargement", me.isTrial(id))
        waitFor("ajouté") { me.torrents.value.any { it.id == id } }
        val again = restarted(me)
        waitFor("gardé au redémarrage") { again.torrents.value.any { it.id == id } }
    }

    @Test fun theLineOfAFormerDownloadIsLeftAsItWas() {
        val data = torrent()
        val me = engine("moi")
        val id = runBlocking { me.addTorrentBytes(data) }
        waitFor("ajouté") { me.torrents.value.any { it.id == id } }
        me.remove(id, true)
        waitFor("retiré") { me.torrents.value.isEmpty() }
        val line = me.history.entries.value.single()
        runBlocking { SpeedTrial(me).run(data, folder, SpeedTrial.Plan(1_500, Long.MAX_VALUE)) }
        assertEquals(line, me.history.entries.value.single())
    }

    private fun restarted(e: TorrentEngine): TorrentEngine {
        engines -= e
        e.close()
        return engine("moi")
    }

    /** The resume data damaged as well: the names of its files are known elsewhere. */
    @Test fun cutShortWithDamagedResumeDataItIsStillRemoved() {
        val data = torrent()
        val me = engine("moi")
        seedTo(me, data)
        val id = runBlocking { me.addTorrentBytes(data, AddOptions(savePath = folder.absolutePath, keepPlace = true, trial = true)) }
        fun resume() = File(root, "moi/data").walk().firstOrNull { it.name == "$id.resume" }
        waitFor("fichier commencé") { File(folder, "image.iso").length() > 0 && resume() != null }
        engines -= me
        me.close()
        resume()!!.writeText("abîmé")
        val again = engine("moi")
        waitFor("dossier retiré") { !folder.exists() }
        Thread.sleep(1_500)
        assertTrue(again.torrents.value.isEmpty())
        assertNull(resume())
    }

    @Test fun theVolumeFollowsTheLinkAndTheRoom() {
        val mib = 1L shl 20
        assertEquals(1024 * mib, SpeedTrial.plan(metered = false, free = 100_000 * mib, keepFree = 512 * mib)?.maxBytes)
        assertEquals(200 * mib, SpeedTrial.plan(metered = true, free = 100_000 * mib, keepFree = 512 * mib)?.maxBytes)
        assertEquals(150 * mib, SpeedTrial.plan(metered = false, free = 1_112 * mib, keepFree = 512 * mib)?.maxBytes)
        assertNull(SpeedTrial.plan(metered = false, free = 900 * mib, keepFree = 512 * mib))
    }

    @Test fun whatIsSaidMostOftenOnceStarted() {
        val b = { c: Cause, n: String -> SpeedBrake(c, listOf(n)) }
        assertEquals(b(Cause.SOURCES, "9"), SpeedTrial.mostOften(listOf(b(Cause.STARTING, ""), b(Cause.STARTING, ""), b(Cause.STARTING, ""), b(Cause.SOURCES, "2"), b(Cause.LINE, ""), b(Cause.SOURCES, "9"))))
        assertEquals(Cause.STARTING, SpeedTrial.mostOften(listOf(b(Cause.STARTING, "")))?.cause)
        assertNull(SpeedTrial.mostOften(emptyList()))
    }
}
