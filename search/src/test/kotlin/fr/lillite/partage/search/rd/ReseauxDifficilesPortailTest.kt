package fr.lillite.partage.search.rd

import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.search.FeedProbe
import fr.lillite.partage.search.Http
import fr.lillite.partage.search.RssAutomation
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Cahier RD, lignes RD-5 et RD-6 (partie recherche), dans le laboratoire « réseaux difficiles » :
 * un vrai portail de Wi-Fi d'hôtel (portail.py) détourne toute requête HTTP vers sa page de
 * connexion tant qu'on ne s'est pas connecté, et intercepte HTTPS avec son propre certificat (nom
 * faux pour le site demandé). Le client est celui de l'appli (Http.client, toutes ses règles), qui
 * accepte en plus la seule autorité du laboratoire (PARTAGE_LABO_CA), comme un vrai site l'est par
 * une vraie autorité. Ignorés hors du laboratoire ; le robot refuse alors
 * la série (verifier-tests-joues.py), donc un test ignoré ne passe jamais pour réussi.
 */
class ReseauxDifficilesPortailTest {
    private val modeFichier: String? = System.getenv("PARTAGE_LABO_MODE")
    private val sites = System.getenv("PARTAGE_LABO_SITES") ?: "203.0.113.10"
    private val fluxClair = "http://flux.exemple/flux.rss"
    private val flux = "https://flux.exemple/flux.rss"
    private lateinit var dossier: File

    @Before fun dansLeLaboratoire() {
        assumeTrue("hors du laboratoire RD", modeFichier != null)
        File(modeFichier!!).writeText("normal")
        dossier = Files.createTempDirectory("rd-portail").toFile()
        portail("fermer")
    }

    @After fun fin() {
        if (modeFichier != null) portail("fermer")
        if (::dossier.isInitialized) dossier.deleteTree()
    }

    private fun portail(action: String) {
        OkHttpClient().newCall(Request.Builder().url("http://$sites/$action").build()).execute().use {
            assertEquals("portail $action", 200, it.code)
        }
    }

    private fun clientDuLaboratoire(): OkHttpClient {
        val ca = System.getenv("PARTAGE_LABO_CA") ?: error("PARTAGE_LABO_CA manquant dans le laboratoire")
        val cert = File(ca).inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
        val magasin = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null); setCertificateEntry("rd", cert) }
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(magasin) }
        val confiance = tmf.trustManagers.single() as X509TrustManager
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(confiance), null) }
        return Http.client.newBuilder().sslSocketFactory(tls.socketFactory, confiance).build()
    }

    private fun rss() = RssAutomation(File(dossier, "rss.json"), clientDuLaboratoire())

    /** RD-5 : en HTTP, la page de connexion n'est jamais lue comme un flux ni n'apporte d'élément. */
    @Test fun rd5LaPageDuPortailNEstJamaisPrisePourUnFlux() = runBlocking {
        val apercu = try { rss().preview(fluxClair) } catch (_: IOException) { null } // refus net : accepté aussi
        if (apercu != null) {
            assertEquals(FeedProbe.Kind.NOT_A_FEED, apercu.kind)
            assertTrue("aucun élément tiré du portail : ${apercu.items}", apercu.items.isEmpty())
        }
    }

    /** RD-5 : en HTTPS, le certificat du portail (nom faux) est refusé : rien n'est lu. */
    @Test fun rd5LeCertificatDuPortailEstRefuse() = runBlocking {
        val e = runCatching { rss().preview(flux) }.exceptionOrNull()
        assertTrue("le portail fermé ne doit rien faire lire : $e", e is IOException)
        // Refusé pour le nom du certificat, pas pour une autre raison (laboratoire mal monté).
        assertTrue("cause attendue : nom du certificat refusé ($e)",
            generateSequence(e) { it.cause }.any { it is SSLPeerUnverifiedException })
    }

    /** RD-6 (recherche) : une fois connecté au portail, le même flux se relit normalement. */
    @Test fun rd6ApresLaConnexionLeFluxSeRelit() = runBlocking {
        runCatching { rss().preview(flux) } // échoue ou ne donne rien : portail fermé
        portail("ouvrir")
        val apercu = rss().preview(flux)
        assertEquals(FeedProbe.Kind.RSS, apercu.kind)
        assertEquals(listOf("Element RD"), apercu.items.map { it.title })
    }
}
