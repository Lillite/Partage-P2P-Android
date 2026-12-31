package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.files.deleteTree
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
 *
 * Le contrôle réel est l'absence de plantage de la JVM. Le test ne reproduit pas #114 avec les
 * correctifs actuels (il passe aussi sous AddressSanitizer) : il garde ce chemin couvert.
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
            assertTrue("torrents retirés encore listés", waitFor(30) { engine.transfers.value.isEmpty() })
            // moteur toujours vivant : un dernier torrent ajouté apparaît
            val dernier = File(src, "dernier.bin").apply { writeBytes(Random(TOURS).nextBytes(64 * 1024)) }
            val id = runBlocking {
                engine.addTorrentBytes(TorrentBuilder().path(dernier).generate().entry().bencode())
            }
            assertTrue("le moteur ne répond plus", waitFor(30) { engine.transfers.value.any { it.id == id } })
        } finally {
            engine.close()
            trou.close()
            root.deleteTree()
        }
    }

    /**
     * Même chemin à la fermeture du moteur : la session détruit ses torrents alors que des offres
     * WebRTC sont encore en préparation (cas de PeerFlagsTest suivi de PerformanceTest, #114).
     */
    @Test fun unMoteurFermePendantLaPreparationDesOffresNePlantePas() {
        val trou = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        Thread { runCatching { while (true) trou.accept() } }.apply { isDaemon = true; start() }
        val root = Files.createTempDirectory("signalisation-rtc-fermeture").toFile()
        val src = File(root, "src").apply { mkdirs() }
        try {
            repeat(MOTEURS) { tour ->
                val engine = TorrentEngine(File(root, "data$tour"), File(root, "dl$tour"), BtSettings(
                    listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false,
                    addFallbackTrackers = false, addWebTorrentTrackers = false, harvestTrackers = false,
                    webtorrent = true, webtorrentStunServer = "",
                ))
                try {
                    engine.start()
                    repeat(TORRENTS_PAR_MOTEUR) { k ->
                        val file = File(src, "m$tour-$k.bin").apply { writeBytes(Random(tour * 100 + k).nextBytes(32 * 1024)) }
                        val torrent = TorrentBuilder().path(file).addTracker("ws://127.0.0.1:${trou.localPort}/announce", 0)
                            .generate().entry().bencode()
                        runBlocking { engine.addTorrentBytes(torrent) }
                    }
                    Thread.sleep((tour % 10) * 20L)
                } finally {
                    // fermeture bornée : un blocage échoue ici au lieu d'attendre la limite de la CI
                    val arret = Thread { engine.close() }.apply { isDaemon = true; start() }
                    arret.join(60_000)
                    assertTrue("fermeture du moteur $tour bloquée depuis 60 s", !arret.isAlive)
                }
            }
        } finally {
            trou.close()
            root.deleteTree()
        }
    }

    private fun waitFor(seconds: Int, condition: () -> Boolean): Boolean {
        val fin = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < fin) {
            if (condition()) return true
            Thread.sleep(100)
        }
        return condition()
    }

    private companion object {
        const val TOURS = 60
        const val MOTEURS = 20
        const val TORRENTS_PAR_MOTEUR = 5
    }
}
