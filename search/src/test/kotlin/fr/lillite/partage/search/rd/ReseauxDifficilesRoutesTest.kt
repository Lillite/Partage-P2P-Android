package fr.lillite.partage.search.rd

import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.search.FeedProbe
import fr.lillite.partage.search.RssAutomation
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.Inet6Address
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.file.Files

/**
 * Cahier RD, lignes RD-12 et RD-13, dans le laboratoire « réseaux difficiles » : une route « trou
 * noir » (tout paquet perdu sans réponse) et un IPv6 annoncé sans issue. Ignorés hors du laboratoire.
 */
class ReseauxDifficilesRoutesTest {
    private lateinit var dossier: File

    @Before fun dansLeLaboratoire() {
        assumeTrue("hors du laboratoire RD", LaboRd.dansLeLaboratoire)
        LaboRd.mode("normal")
        dossier = Files.createTempDirectory("rd-routes").toFile()
    }

    @After fun fin() {
        if (!LaboRd.dansLeLaboratoire) return
        runCatching { LaboRd.commande("trou-noir", "off") }
        runCatching { LaboRd.commande("ipv6-sans-issue", "off") }
        LaboRd.portail("fermer")
        if (::dossier.isInitialized) dossier.deleteTree()
    }

    private fun rss() = RssAutomation(File(dossier, "rss.json"), LaboRd.client())

    /**
     * RD-12 : vers un trou noir, la requête est abandonnée à son délai (45 s pour tout l'appel), jamais
     * bloquée pour toujours. Adresse écrite en chiffres : aucun DNS n'entre en jeu, seule la route compte.
     * Le contrôle inverse (au moins 10 s) prouve que les paquets étaient vraiment perdus.
     */
    @Test fun rd12UnTrouNoirNeBloqueJamaisPourToujours() = runBlocking {
        LaboRd.commande("trou-noir", "on")
        val t0 = System.nanoTime()
        val e = runCatching { rss().preview("https://${LaboRd.SITES}/flux.rss") }.exceptionOrNull()
        val s = (System.nanoTime() - t0) / 1e9
        assertTrue("abandon attendu, pas $e", e is IOException)
        assertTrue("abandonnée en $s s, au-delà du délai de 45 s", s < 50)
        assertTrue("échec en $s s : le trou noir ne perdait pas les paquets (laboratoire invalide)", s >= 10)
    }

    /**
     * RD-13 : IPv6 annoncé (AAAA) mais sans issue : le flux arrive par IPv4 en moins de 5 s. Contrôles
     * inverses : le nom a bien une adresse IPv6, qui répond sans la règle et se tait avec elle.
     */
    @Test fun rd13Ipv6SansIssueReplieSurIpv4() = runBlocking {
        LaboRd.portail("ouvrir")
        val v6 = Dns.SYSTEM.lookup("double.exemple").filterIsInstance<Inet6Address>()
        assertTrue("le nom doit avoir une adresse IPv6 (${Dns.SYSTEM.lookup("double.exemple")})", v6.isNotEmpty())
        Socket().use { it.connect(InetSocketAddress(v6.first(), 443), 3_000) } // IPv6 marche sans la règle
        LaboRd.commande("ipv6-sans-issue", "on")
        val tait = runCatching { Socket().use { it.connect(InetSocketAddress(v6.first(), 443), 2_000) } }.exceptionOrNull()
        assertTrue("avec la règle, IPv6 doit se taire ($tait)", tait is SocketTimeoutException)
        val t0 = System.nanoTime()
        val apercu = rss().preview("https://double.exemple/flux.rss")
        val s = (System.nanoTime() - t0) / 1e9
        assertEquals(FeedProbe.Kind.RSS, apercu.kind)
        assertEquals(listOf("Element RD"), apercu.items.map { it.title })
        assertTrue("repli IPv4 en $s s, plus de 5 s", s < 5)
    }
}
