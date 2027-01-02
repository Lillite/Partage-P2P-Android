package fr.lillite.partage.search.rd

import fr.lillite.partage.search.FallbackDns
import fr.lillite.partage.search.Http
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Accès des tests RD au laboratoire « réseaux difficiles » (.github/scripts/reseaux-difficiles) :
 * variables posées par lancer-jvm.sh, portail, mode du DNS menteur, commandes du laboratoire.
 */
internal object LaboRd {
    val modeFichier: String? = System.getenv("PARTAGE_LABO_MODE")
    val dansLeLaboratoire get() = modeFichier != null
    val doh: String = System.getenv("PARTAGE_LABO_DOH") ?: "http://203.0.113.53:8053/dns-query"
    const val SITES = "203.0.113.10"

    /** Écrit à côté puis renomme : le DNS menteur ne lit jamais un fichier à moitié écrit. */
    fun mode(m: String) {
        val cible = File(modeFichier!!)
        val tmp = File(cible.parentFile, cible.name + ".ecriture")
        tmp.writeText(m)
        Files.move(tmp.toPath(), cible.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        Thread.sleep(50)
    }

    /** Vrai si [e] ou l'une de ses causes est le refus du HTTP non chiffré vers une adresse publique. */
    fun refusNonChiffre(e: Throwable?, hote: String): Boolean {
        val attendu = fr.lillite.partage.core.i18n.Texts.get("search.http.httpNonChiffre", hote)
        return generateSequence(e) { it.cause }.any { it is IOException && it.message == attendu }
    }

    /** Contrôle inverse : un client brut, sans les règles de l'appli, atteint bien le serveur [url]. */
    fun codeBrut(url: String): Int =
        OkHttpClient.Builder().followRedirects(false).build().newCall(Request.Builder().url(url).build()).execute().use { it.code }

    fun portail(action: String) {
        OkHttpClient().newCall(Request.Builder().url("http://$SITES/$action").build()).execute().use {
            assertEquals("portail $action", 200, it.code)
        }
    }

    /** labo.sh (ou son équivalent local) : trou-noir on|off, ipv6-sans-issue on|off… */
    fun commande(vararg args: String) {
        val labo = System.getenv("PARTAGE_LABO_COMMANDE") ?: error("PARTAGE_LABO_COMMANDE manquant dans le laboratoire")
        val p = ProcessBuilder(listOf("sudo", "-n", labo) + args).redirectErrorStream(true).start()
        val sortie = p.inputStream.bufferedReader().readText()
        check(p.waitFor(60, TimeUnit.SECONDS) && p.exitValue() == 0) { "laboratoire ${args.joinToString(" ")} : $sortie" }
    }

    /**
     * Le client de l'appli (Http.client, toutes ses règles), qui accepte en plus la seule autorité du
     * laboratoire, comme un vrai site l'est par une vraie autorité. [dnsChiffre] : son DNS de secours
     * interroge le DNS chiffré du laboratoire.
     */
    fun client(dnsChiffre: Boolean = false): OkHttpClient {
        val ca = System.getenv("PARTAGE_LABO_CA") ?: error("PARTAGE_LABO_CA manquant dans le laboratoire")
        val cert = File(ca).inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
        val magasin = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null); setCertificateEntry("rd", cert) }
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(magasin) }
        val confiance = tmf.trustManagers.single() as X509TrustManager
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(confiance), null) }
        val b = Http.client.newBuilder().sslSocketFactory(tls.socketFactory, confiance)
        if (dnsChiffre) b.dns(FallbackDns(endpoints = listOf(doh)))
        return b.build()
    }
}
