package fr.lillite.partage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.StreamFile
import fr.lillite.partage.bittorrent.StreamServer
import fr.lillite.partage.bittorrent.StreamSource
import fr.lillite.partage.bittorrent.TorrentEngine
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.HttpURLConnection
import java.net.URI

/**
 * Deux différences d'Android qu'un test JVM ne voit pas : getLoopbackAddress() y rend « ::1 » (DG-34)
 * et les autorités de certification n'y sont pas dans les fichiers d'un Linux de bureau (DG-39).
 */
@RunWith(AndroidJUnit4::class)
class AdressesEtCertificatsAndroidTest {
    private object Vide : StreamSource {
        override fun file(id: String, index: Int): StreamFile? = null
        override fun have(id: String, piece: Int) = false
        override fun want(id: String, first: Int, count: Int) = Unit
    }

    /** L'adresse donnée au lecteur vidéo répond (404 : le torrent demandé n'existe pas). */
    @Test fun leServeurDeLectureRepondALAdresseDonnee() {
        StreamServer(Vide).use { s ->
            val c = URI(s.url("inconnu", 0, "film.mkv")).toURL().openConnection() as HttpURLConnection
            c.connectTimeout = 5_000
            c.readTimeout = 5_000
            assertEquals(404, c.responseCode)
        }
    }

    /** Au démarrage de la session, libtorrent reçoit les autorités du téléphone. */
    @Test fun libtorrentRecoitLesAutoritesDuTelephone() {
        val racine = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "autorites").apply { mkdirs() }
        val moteur = TorrentEngine(
            File(racine, "data"),
            File(racine, "dl"),
            BtSettings(dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false, addWebTorrentTrackers = false, harvestTrackers = false),
        )
        try {
            moteur.start()
            val nombres = Journal.recent().mapNotNull { Regex("Trackers HTTPS : (\\d+) autorités").find(it)?.groupValues?.get(1)?.toInt() }
            assertTrue("autorités données : $nombres", nombres.isNotEmpty() && nombres.last() > 50)
        } finally {
            moteur.close()
            racine.deleteTree()
        }
    }
}
