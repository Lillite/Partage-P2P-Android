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
}
