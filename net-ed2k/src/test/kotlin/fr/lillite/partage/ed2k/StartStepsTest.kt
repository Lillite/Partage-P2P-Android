package fr.lillite.partage.ed2k

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** DG-50 : un démarrage lent d'eMule nomme ses étapes lentes, la plus longue d'abord. */
class StartStepsTest {
    private var heure = 0L
    private val etapes = StartSteps { heure }

    private fun etape(nom: String, ms: Long) {
        heure += ms
        etapes.mark(nom)
    }

    @Test
    fun seulesLesEtapesLentesSontNommees() {
        etape("ports", 500)
        etape("clé", 12)
        etape("filtre IP", 2_300)
        assertEquals("filtre IP 2300 ms · ports 500 ms", etapes.slow())
    }

    @Test
    fun unDemarrageRapideNeDitRien() {
        etape("ports", 3)
        etape("filtre IP", 60)
        assertNull(etapes.slow())
    }
}
