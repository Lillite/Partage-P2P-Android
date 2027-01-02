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

/**
 * Cahier RD, ligne RD-2, dans le laboratoire « réseaux difficiles » : le DNS du réseau envoie le nom
 * vers le serveur du fournisseur (203.0.113.66, page de blocage et certificat d'un autre nom). Avec le
 * client de l'appli et son DNS de secours pointé sur le DNS chiffré du laboratoire : la page de
 * blocage n'est jamais prise pour un flux, et en HTTPS le vrai site est retrouvé par le DNS chiffré,
 * son certificat vérifié aussi strictement. Ignorés hors du laboratoire.
 *
 * Nom propre à cette classe (bloque.exemple) : la JVM garde 30 s les réponses du DNS du système, un
 * nom partagé ferait passer la réponse « blocage » aux tests suivants.
 */
class ReseauxDifficilesBlocageTest {
    private lateinit var dossier: File

    @Before fun dansLeLaboratoire() {
        assumeTrue("hors du laboratoire RD", LaboRd.dansLeLaboratoire)
        LaboRd.mode("normal")
        dossier = Files.createTempDirectory("rd-blocage").toFile()
        LaboRd.portail("ouvrir")
        LaboRd.mode("blocage")
    }

    @After fun fin() {
        if (!LaboRd.dansLeLaboratoire) return
        LaboRd.mode("normal")
        LaboRd.portail("fermer")
        if (::dossier.isInitialized) dossier.deleteTree()
    }

    private fun rss() = RssAutomation(File(dossier, "rss.json"), LaboRd.client(dnsChiffre = true))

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
