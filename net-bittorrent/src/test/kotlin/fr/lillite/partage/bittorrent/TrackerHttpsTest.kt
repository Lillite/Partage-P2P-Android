package fr.lillite.partage.bittorrent

import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.ByteArrayInputStream
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import kotlin.random.Random

/**
 * DG-39 : un tracker HTTPS est accepté quand son autorité est dans la liste donnée à libtorrent, et
 * refusé sinon (la vérification des certificats reste active). Le tracker local a un certificat dont
 * aucune machine ne connaît l'autorité : seule la liste donnée fait la différence, comme sur Android.
 */
class TrackerHttpsTest {
    @Test fun autoriteDonneeLeTrackerHttpsEstJoint() {
        val magasin = magasin()
        val annonce = annoncer(magasin, listOf(magasin.getCertificate("t") as X509Certificate), 30)
        assertTrue("le tracker HTTPS n'a pas reçu l'annonce", annonce)
    }

    @Test fun autoriteInconnueLeTrackerHttpsEstRefuse() {
        assertFalse("annonce envoyée malgré un certificat inconnu", annoncer(magasin(), emptyList(), 6))
    }

    /** Le PEM donné à libtorrent rend exactement les certificats du système, tous et dans l'ordre. */
    @Test fun lePemContientToutesLesAutoritesDuSysteme() {
        val systeme = CaCertificates.system()
        assertTrue("aucune autorité lue", systeme.size > 20)
        val relus = CertificateFactory.getInstance("X.509").generateCertificates(ByteArrayInputStream(CaCertificates.pem(systeme).toByteArray()))
        assertEquals(systeme, relus.toList())
    }

    private fun magasin(): KeyStore {
        val dossier = Files.createTempDirectory("https").toFile()
        val fichier = File(dossier, "cle.p12")
        val p = ProcessBuilder(File(System.getProperty("java.home"), "bin/keytool").path, "-genkeypair", "-alias", "t", "-keyalg", "EC",
            "-groupname", "secp256r1", "-dname", "CN=127.0.0.1", "-ext", "SAN=ip:127.0.0.1", "-ext", "BC=ca:true", "-validity", "2",
            "-storetype", "PKCS12", "-keystore", fichier.path, "-storepass", MOT, "-keypass", MOT,
        ).redirectErrorStream(true).start()
        val sortie = p.inputStream.readBytes().decodeToString()
        assertEquals("keytool : $sortie", 0, p.waitFor())
        return KeyStore.getInstance("PKCS12").apply { fichier.inputStream().use { load(it, MOT.toCharArray()) } }.also { dossier.deleteTree() }
    }

    /** Vrai si le tracker local a reçu l'annonce d'une session partie avec [autorites]. */
    private fun annoncer(magasin: KeyStore, autorites: List<X509Certificate>, secondes: Long): Boolean {
        val cles = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(magasin, MOT.toCharArray()) }
        val recue = CountDownLatch(1)
        val tracker = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        tracker.httpsConfigurator = HttpsConfigurator(SSLContext.getInstance("TLS").apply { init(cles.keyManagers, null, null) })
        tracker.createContext("/announce") { ex ->
            recue.countDown()
            val corps = "d8:intervali1800e5:peers0:e".toByteArray()
            ex.sendResponseHeaders(200, corps.size.toLong())
            ex.responseBody.use { it.write(corps) }
        }
        tracker.start()
        val racine = Files.createTempDirectory("tracker-https").toFile()
        val fichier = File(racine, "src/f.bin").apply {
            parentFile.mkdirs()
            writeBytes(Random(39).nextBytes(64 * 1024))
        }
        val torrent = TorrentBuilder().path(fichier).addTracker("https://127.0.0.1:${tracker.address.port}/announce", 0).generate().entry().bencode()
        val moteur = TorrentEngine(File(racine, "data"), File(racine, "dl"), BtSettings(
            listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false,
            addFallbackTrackers = false, addWebTorrentTrackers = false, harvestTrackers = false,
        ), authorities = { autorites })
        try {
            moteur.start()
            runBlocking { moteur.addTorrentBytes(torrent) }
            return recue.await(secondes, TimeUnit.SECONDS)
        } finally {
            moteur.close()
            tracker.stop(0)
            racine.deleteTree()
        }
    }

    private companion object { const val MOT = "motdepasse" }
}
