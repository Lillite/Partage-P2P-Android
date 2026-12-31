package fr.lillite.partage.bittorrent

import fr.lillite.partage.bittorrent.SpeedBrake.Cause
import fr.lillite.partage.bittorrent.SpeedBrake.Facts
import fr.lillite.partage.bittorrent.SpeedBrake.Limit
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.i18n.Texts
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.nio.file.Files
import java.util.Locale
import kotlin.random.Random

/** OPT-18: each cause, brought about on purpose, is named by the right sentence. */
class SpeedBrakeTest {
    private val busy = Facts(TransferState.DOWNLOADING, downRate = 1_000_000, activeSeconds = 60, connected = 20, useful = 15, sending = 12, senders = 12)
    private fun cause(f: Facts) = SpeedBrake.of(f)?.cause

    @Test fun eachCauseIsNamed() {
        assertEquals(Cause.SOURCES, cause(busy))
        assertEquals(Cause.QUEUE, cause(busy.copy(state = TransferState.QUEUED)))
        assertEquals(Cause.BOX, cause(busy.copy(boxSaturated = true)))
        assertEquals(Cause.STORAGE, cause(busy.copy(waitingForDisk = 8)))
        assertEquals(Cause.LINE, cause(busy.copy(lineFull = true)))
        assertEquals(Cause.HEAT, cause(busy.copy(hot = true)))
        assertEquals(Cause.STARTING, cause(Facts(TransferState.METADATA, 0, 3)))
        assertEquals(Cause.NO_PEER, cause(Facts(TransferState.STALLED, 0, 60)))
        assertEquals(Cause.NOBODY_HAS_IT, cause(Facts(TransferState.STALLED, 0, 60, connected = 4)))
        assertEquals(Cause.ALL_REFUSE, cause(Facts(TransferState.STALLED, 0, 60, connected = 4, useful = 3)))
    }

    @Test fun aLimitIsNamedOnlyWhenItIsReachedAndTheLowestWins() {
        val far = Limit(Cause.GENERAL_LIMIT, 10_000_000, 1_000_000)
        assertEquals(Cause.SOURCES, cause(busy.copy(limits = listOf(far, Limit(Cause.TORRENT_LIMIT, 0, 1_000_000)))))
        val own = Limit(Cause.TORRENT_LIMIT, 1_050_000, 1_000_000)
        assertEquals(Cause.TORRENT_LIMIT, cause(busy.copy(limits = listOf(far, own), boxSaturated = true)))
        assertEquals(Cause.ALT_LIMIT, cause(busy.copy(limits = listOf(own, Limit(Cause.ALT_LIMIT, 1_000_000, 990_000)))))
    }

    @Test fun aFewWaitingForTheStorageIsNotABrake() = assertEquals(Cause.SOURCES, cause(busy.copy(waitingForDisk = 2)))

    @Test fun nothingIsSaidWithoutADownload() {
        val still = listOf(TransferState.SEEDING, TransferState.PAUSED, TransferState.FINISHED, TransferState.CHECKING, TransferState.ERROR)
        still.forEach { assertNull(cause(busy.copy(state = it))) }
    }

    @Test fun everyCauseHasItsSentenceInBothLanguages() {
        val was = Texts.locale
        try {
            for ((l, c) in listOf(Locale.FRANCE, Locale.ENGLISH).flatMap { l -> Cause.entries.map { l to it } }) {
                Texts.locale = l
                val text = SpeedBrake(c, listOf("12", "appel")).text
                assertTrue("$l $c : $text", text.length > 10 && "bt.brake" !in text && '{' !in text)
            }
        } finally { Texts.locale = was }
    }

    // ---- with real engines ----

    private val root: File = Files.createTempDirectory("frein").toFile()
    private val engines = ArrayList<TorrentEngine>()

    @After fun close() {
        engines.forEach { it.close() }
        root.deleteRecursively()
    }

    private val quiet = BtSettings(dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false, addWebTorrentTrackers = false, limitLanPeers = true)

    private fun engine(name: String, s: BtSettings, dl: File = File(root, "$name/dl")) =
        TorrentEngine(File(root, "$name/data"), dl, s.copy(listenPort = TestPorts.free())).also {
            engines += it
            it.start()
        }

    /** A leecher connected to a seed, or alone with the torrent file. */
    private fun pair(seedSettings: BtSettings, mine: BtSettings, connect: Boolean = true): Pair<TorrentEngine, String> {
        val dir = File(root, "seed/dl").apply { mkdirs() }
        File(dir, "a.bin").writeBytes(Random(3).nextBytes(48 * 1024 * 1024))
        val torrent = TorrentBuilder().path(File(dir, "a.bin")).generate().entry().bencode()
        val seeder = engine("seed", seedSettings, dir)
        val id = runBlocking { seeder.addTorrentBytes(torrent) }
        waitFor("semeur prêt") { seeder.transfers.value.any { it.id == id && it.progress >= 1f } }
        val leecher = engine("leech", mine)
        runBlocking {
            if (connect) leecher.add(Links.parse("magnet:?xt=urn:btih:$id&x.pe=127.0.0.1:${TestPorts.listening(seeder)}")!!)
            else leecher.addTorrentBytes(torrent)
        }
        return leecher to id
    }

    private fun expect(e: TorrentEngine, id: String, cause: Cause) {
        waitFor("$cause attendu") { e.brake(id)?.cause == cause }
        assertEquals("la fiche du torrent dit la même chose", cause, e.detail(id)?.brake?.cause)
    }

    @Test fun theLimitsAreNamedAsTheyAreSet() {
        val (e, id) = pair(quiet, quiet.copy(downloadLimit = 300 * 1024))
        expect(e, id, Cause.GENERAL_LIMIT)
        e.processorLimits = { true }
        expect(e, id, Cause.PROCESSOR)
        e.processorLimits = { false }
        e.setLimits(id, 100 * 1024, 0)
        expect(e, id, Cause.TORRENT_LIMIT)
        val report = e.speedReport().joinToString("\n")
        assertTrue(report, "Ce qui freine (1) : La limite de ce torrent" in report)
        assertFalse("aucun nom dans le rapport", "a.bin" in report)
    }

    @Test fun theAlternativeSpeedsAreNamed() {
        val (e, id) = pair(quiet, quiet.copy(altSpeed = true, altDownloadLimit = 200 * 1024))
        expect(e, id, Cause.ALT_LIMIT)
    }

    @Test fun aSlowSeedIsTheSourcesDoing() {
        val (e, id) = pair(quiet.copy(uploadLimit = 200 * 1024), quiet)
        expect(e, id, Cause.SOURCES)
        e.thermalOk = { false }
        expect(e, id, Cause.HEAT)
    }

    @Test fun aloneThereIsNoPeer() {
        val (e, id) = pair(quiet, quiet, connect = false)
        assertEquals(Cause.STARTING, e.brake(id)?.cause)
        expect(e, id, Cause.NO_PEER)
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 45_000
        while (System.currentTimeMillis() < end) {
            if (condition()) return
            Thread.sleep(100)
        }
        error("$what ; vu : ${engines.lastOrNull()?.let { e -> e.torrents.value.map { it.state to e.brake(it.id) } }}")
    }
}
