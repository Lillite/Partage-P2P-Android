package fr.lillite.partage.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Une erreur imprévue d'une tâche de fond ne ferme pas l'appli : chaque portée durable de l'appli et des moteurs le prévoit. */
class TachesDeFondTest {
    private val durable = Regex("""= (MainScope\(\)|CoroutineScope\(SupervisorJob\(\))|^\s*CoroutineScope\(SupervisorJob\(\)""")

    @Test
    fun chaquePorteeDurableAttrapeSesErreurs() {
        val portees = SourcesDuDepot.fichiers()
            .filterNot { f -> f.path.contains("/extension-") } // les extensions sont d'autres applis, avec leur propre processus
            .flatMap { f -> f.readLines().filter { durable.containsMatchIn(it) }.map { "${f.name} : ${it.trim()}" } }
        assertTrue("trop peu de portées vues (${portees.size}) : le contrôle ne lit plus les sources", portees.size >= 20)
        assertEquals(emptyList<String>(), portees.filterNot { "BackgroundErrors.handler(" in it })
    }
}
