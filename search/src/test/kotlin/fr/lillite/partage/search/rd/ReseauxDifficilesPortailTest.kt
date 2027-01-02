package fr.lillite.partage.search.rd

import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.search.FeedProbe
import fr.lillite.partage.search.RssAutomation
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import javax.net.ssl.SSLPeerUnverifiedException

/**
 * Cahier RD, lignes RD-5 et RD-6 (partie recherche), dans le laboratoire « réseaux difficiles » :
 * un vrai portail de Wi-Fi d'hôtel (portail.py) détourne toute requête HTTP vers sa page de
 * connexion tant qu'on ne s'est pas connecté, et intercepte HTTPS avec son propre certificat (nom
 * faux pour le site demandé). Ignorés hors du laboratoire ; le robot refuse alors la série
 * (verifier-tests-joues.py), donc un test ignoré ne passe jamais pour réussi.
 */
class ReseauxDifficilesPortailTest {
    private val fluxClair = "http://flux.exemple/flux.rss"
    private val flux = "https://flux.exemple/flux.rss"
    private lateinit var dossier: File

    @Before fun dansLeLaboratoire() {
        assumeTrue("hors du laboratoire RD", LaboRd.dansLeLaboratoire)
        LaboRd.mode("normal")
        dossier = Files.createTempDirectory("rd-portail").toFile()
        LaboRd.portail("fermer")
    }

    @After fun fin() {
        if (LaboRd.dansLeLaboratoire) LaboRd.portail("fermer")
        if (::dossier.isInitialized) dossier.deleteTree()
    }

    private fun rss() = RssAutomation(File(dossier, "rss.json"), LaboRd.client())

    /**
     * RD-5 : en HTTP vers une adresse publique, l'appli refuse avant de lire quoi que ce soit (HTTP non
     * chiffré seulement dans le réseau local). Contrôle inverse : un client brut reçoit bien le portail.
     */
    @Test fun rd5LeHttpPublicEstRefuseAvantDeLireLePortail() = runBlocking {
        assertEquals("le portail détourne bien la requête", 302, LaboRd.codeBrut(fluxClair))
        val e = runCatching { rss().preview(fluxClair) }.exceptionOrNull()
        assertTrue("refus du HTTP non chiffré attendu, pas $e", LaboRd.refusNonChiffre(e, "flux.exemple"))
    }

    /**
     * RD-5 : portail qui détourne le DNS vers sa propre adresse, dans le réseau local, où le HTTP est
     * permis : la page de connexion est lue, et jamais prise pour un flux. Nom et redirection propres à
     * ce test (cache DNS de la JVM).
     */
    @Test fun rd5LaPageDuPortailLocalNEstJamaisPrisePourUnFlux() = runBlocking {
        LaboRd.mode("portail")
        try {
            val url = "http://portail-local.exemple/flux.rss"
            assertEquals("le portail local détourne bien la requête", 302, LaboRd.codeBrut(url))
            val apercu = rss().preview(url)
            assertEquals(FeedProbe.Kind.NOT_A_FEED, apercu.kind)
            assertTrue("aucun élément tiré du portail : ${apercu.items}", apercu.items.isEmpty())
        } finally {
            LaboRd.mode("normal")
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
        runCatching { rss().preview(flux) } // échoue : portail fermé
        LaboRd.portail("ouvrir")
        val apercu = rss().preview(flux)
        assertEquals(FeedProbe.Kind.RSS, apercu.kind)
        assertEquals(listOf("Element RD"), apercu.items.map { it.title })
    }
}
