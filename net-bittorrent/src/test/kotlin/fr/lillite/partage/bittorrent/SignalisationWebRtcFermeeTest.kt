package fr.lillite.partage.bittorrent

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import kotlin.random.Random

/**
 * Ticket #114 : une offre WebRTC dont la préparation se termine après le retrait de son torrent
 * ne doit pas faire planter le moteur. La signalisation WebRTC (rtc_signaling) gardait un
 * pointeur brut vers le torrent ; sa réponse « offre prête », postée sur le fil réseau après la
 * destruction du torrent, le lisait (utilisation après libération, SIGSEGV en CI).
 *
 * Chaque tour ajoute un torrent annoncé à un tracker WebTorrent local (l'annonce lance la
 * préparation des offres) et le retire aussitôt, à des délais variés. Le tracker accepte la
 * connexion TCP et se tait : seules les offres en préparation comptent ici.
 */
class SignalisationWebRtcFermeeTest {
    @Test fun desOffresPretesApresLeRetraitDuTorrentNeFontPasPlanterLeMoteur() {
        val trou = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        Thread { runCatching { while (true) trou.accept() } }.apply { isDaemon = true; start() }
        val root = Files.createTempDirectory("signalisation-rtc").toFile()
        val src = File(root, "src").apply { mkdirs() }
        val engine = TorrentEngine(File(root, "data"), File(root, "dl"), BtSettings(
            listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false,
            addFallbackTrackers = false, addWebTorrentTrackers = false, harvestTrackers = false,
            webtorrent = true, webtorrentStunServer = "",
        ))
        try {
            engine.start()
            repeat(TOURS) { tour ->
                val file = File(src, "f$tour.bin").apply { writeBytes(Random(tour).nextBytes(64 * 1024)) }
                val torrent = TorrentBuilder().path(file).addTracker("ws://127.0.0.1:${trou.localPort}/announce", 0)
                    .generate().entry().bencode()
                val id = runBlocking { engine.addTorrentBytes(torrent) }
                Thread.sleep((tour % 10) * 5L)
                engine.remove(id, deleteFiles = false)
            }
            // laisse arriver les offres préparées après les retraits
            Thread.sleep(3_000)
            assertTrue("le moteur ne répond plus", engine.transfers.value.isEmpty())
        } finally {
            engine.close()
            trou.close()
            root.deleteRecursively()
        }
    }

    private companion object {
        const val TOURS = 60
    }
}
