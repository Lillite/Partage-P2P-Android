package fr.lillite.partage.bittorrent

import fr.lillite.partage.bittorrent.SpeedBrake.Cause
import fr.lillite.partage.bittorrent.SpeedBrake.Facts
import fr.lillite.partage.bittorrent.SpeedBrake.Limit
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.files.deleteTree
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
        assertEquals(Cause.QUEUE, cause(busy.copy(state = TransferState.PAUSED, queued = true)))
        assertEquals(Cause.NO_STORAGE, cause(busy.copy(state = TransferState.QUEUED)))
        assertEquals(Cause.TUNNELS, cause(busy.copy(tunnels = true)))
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

    /** What holds the whole session back says nothing of a torrent that has nobody to receive from. */
    @Test fun aTorrentWithoutPeersIsNotBlamedOnTheOthers() {
        val general = Limit(Cause.GENERAL_LIMIT, 1_000_000, 1_000_000)
        val alone = Facts(TransferState.STALLED, 0, 60, limits = listOf(general), waitingForDisk = 9, senders = 9, lineFull = true, hot = true)
        assertEquals(Cause.NO_PEER, cause(alone))
        assertEquals(Cause.NOBODY_HAS_IT, cause(alone.copy(connected = 4)))
        assertEquals("rien ne passe pour personne", Cause.AUTOMATION_LIMIT, cause(alone.copy(limits = listOf(Limit(Cause.AUTOMATION_LIMIT, 1, 1)))))
        assertEquals(Cause.UTP_LIMIT, cause(busy.copy(limits = listOf(Limit(Cause.UTP_LIMIT, 1_000_000, 990_000)))))
    }

    @Test fun theReportGivesNoReasonInAnotherLanguage() {
        val was = Texts.locale
        try {
            Texts.locale = Locale.ENGLISH
            val said = SpeedBrake(Cause.AUTOMATION_LIMIT, listOf("1 MB/s", "mobile data")).french
            assertTrue(said, "mobile data" !in said && "limite automatique" in said)
        } finally { Texts.locale = was }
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
        root.deleteTree()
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
        e.processorCap = { 300L * 1024 }
        expect(e, id, Cause.PROCESSOR)
        e.processorCap = { 0 }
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

    @Test fun theQueueIsNamed() {
        val (e, id) = pair(quiet, quiet.copy(queueing = true, activeDownloads = 1, activeLimit = 1), connect = false)
        waitFor("premier torrent actif") { e.brake(id)?.cause == Cause.NO_PEER || e.brake(id)?.cause == Cause.STARTING }
        val second = "%040x".format(77)
        runBlocking { e.add(Links.parse("magnet:?xt=urn:btih:$second")!!) }
        expect(e, second, Cause.QUEUE)
        runBlocking { e.pause(second) }
        waitFor("en pause par l'utilisateur") { e.brake(second) == null }
    }

    @Test fun theMicroTransportLimitIsNamed() {
        val (e, id) = pair(quiet, quiet.copy(tcpOutgoing = false, tcpIncoming = false, automation = BtAutomationSettings(utpDownloadLimit = 200 * 1024)))
        expect(e, id, Cause.UTP_LIMIT)
    }

    @Test fun aloneThereIsNoPeer() {
        val (e, id) = pair(quiet, quiet, connect = false)
        assertTrue(e.brake(id)?.cause in setOf(Cause.STARTING, Cause.NO_PEER))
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
