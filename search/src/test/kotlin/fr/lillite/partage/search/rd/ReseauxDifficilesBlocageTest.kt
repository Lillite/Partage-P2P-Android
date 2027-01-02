package fr.lillite.partage.search.rd

import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.search.FallbackDns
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
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Cahier RD, ligne RD-2, dans le laboratoire « réseaux difficiles » : le DNS du réseau envoie le nom
 * vers le serveur du fournisseur (203.0.113.66, page de blocage et certificat d'un autre nom). Le
 * client de l'appli (Http.client, toutes ses règles) avec son DNS de secours pointé sur le DNS chiffré
 * du laboratoire : la page de blocage n'est jamais prise pour un flux, et en HTTPS le vrai site est
 * retrouvé par le DNS chiffré, son certificat vérifié aussi strictement. Ignorés hors du laboratoire.
 *
 * Nom propre à cette classe (bloque.exemple) : la JVM garde 30 s les réponses du DNS du système, un
 * nom partagé ferait passer la réponse « blocage » aux tests suivants.
 */
class ReseauxDifficilesBlocageTest {
    private val modeFichier: String? = System.getenv("PARTAGE_LABO_MODE")
    private val doh = System.getenv("PARTAGE_LABO_DOH") ?: "http://203.0.113.53:8053/dns-query"
    private val sites = "203.0.113.10"
    private lateinit var dossier: File

    @Before fun dansLeLaboratoire() {
        assumeTrue("hors du laboratoire RD", modeFichier != null)
        mode("normal")
        dossier = Files.createTempDirectory("rd-blocage").toFile()
        OkHttpClient().newCall(Request.Builder().url("http://$sites/ouvrir").build()).execute().use {
            assertEquals(200, it.code)
        }
        mode("blocage")
    }

    @After fun fin() {
        if (modeFichier == null) return
        mode("normal")
        OkHttpClient().newCall(Request.Builder().url("http://$sites/fermer").build()).execute().close()
        if (::dossier.isInitialized) dossier.deleteTree()
    }

    private fun mode(m: String) {
        File(modeFichier!!).writeText(m)
        Thread.sleep(50)
    }

    private fun client(): OkHttpClient {
        val ca = System.getenv("PARTAGE_LABO_CA") ?: error("PARTAGE_LABO_CA manquant dans le laboratoire")
        val cert = File(ca).inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
        val magasin = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null); setCertificateEntry("rd", cert) }
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(magasin) }
        val confiance = tmf.trustManagers.single() as X509TrustManager
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(confiance), null) }
        return Http.client.newBuilder().sslSocketFactory(tls.socketFactory, confiance)
            .dns(FallbackDns(endpoints = listOf(doh))).build()
    }

    private fun rss() = RssAutomation(File(dossier, "rss.json"), client())

    /** RD-2 : en HTTP, la page du fournisseur n'est jamais lue comme un flux. */
    @Test fun rd2LaPageDeBlocageNEstJamaisPrisePourUnFlux() = runBlocking {
        val apercu = try { rss().preview("http://bloque.exemple/flux.rss") } catch (_: IOException) { null }
        if (apercu != null) {
            assertEquals(FeedProbe.Kind.NOT_A_FEED, apercu.kind)
            assertTrue("aucun élément tiré de la page de blocage : ${apercu.items}", apercu.items.isEmpty())
        }
    }

    /** RD-2 : en HTTPS, le vrai site est retrouvé par le DNS chiffré, et son flux lu. */
    @Test fun rd2LeVraiSiteEstRetrouveParLeDnsChiffre() = runBlocking {
        val apercu = rss().preview("https://bloque.exemple/flux.rss")
        assertEquals(FeedProbe.Kind.RSS, apercu.kind)
        assertEquals(listOf("Element RD"), apercu.items.map { it.title })
    }
}
