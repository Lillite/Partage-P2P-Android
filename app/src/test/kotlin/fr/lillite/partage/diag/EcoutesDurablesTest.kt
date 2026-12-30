package fr.lillite.partage.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Une panne passagère d'un port d'écoute (plus de descripteur libre, réseau qui change) n'arrête pas l'écoute jusqu'au prochain lancement. */
class EcoutesDurablesTest {
    // PeerBridge attend une seule connexion, avec un délai : son arrêt est voulu
    private val attendues = setOf("PeerBridge.kt")

    @Test
    fun chaqueAccueilDeConnexionsReprendApresUnePanne() {
        val accueils = SourcesDuDepot.fichiers()
            .filterNot { it.name in attendues }
            .flatMap { f -> f.readLines().filter { ".accept()" in it }.map { "${f.name} : ${it.trim()}" } }
        assertTrue("trop peu d'accueils vus (${accueils.size}) : le contrôle ne lit plus les sources", accueils.size >= 5)
        assertEquals(emptyList<String>(), accueils.filterNot { "WhileOpen.next(" in it })
    }

    // une question, une réponse, avec un délai ; I2pDhtService essaie déjà de nouveau tant que son port est ouvert
    private val questions = setOf("Ssdp.kt", "TrackerProbe.kt", "UdpScrape.kt", "BtSecurity.kt", "NatKind.kt", "AniDb.kt", "I2pDhtService.kt")

    @Test
    fun chaqueReceptionDePaquetsReprendApresUnePanne() {
        val paquet = Regex("""\.receive\((p|pkt)\)""")
        val receptions = SourcesDuDepot.fichiers().filter { f -> f.name !in questions && paquet.containsMatchIn(f.readText()) }
        assertTrue("trop peu de réceptions vues (${receptions.size})", receptions.size >= 7)
        assertEquals(emptyList<String>(), receptions.filterNot { "WhileOpen.next(" in it.readText() }.map { it.name })
    }
}
