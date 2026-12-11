package fr.lillite.partage.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** CX-25: each connection step is noted once per run, and summed up for the diagnostic. */
class ChronoTest {
    private var t = 1_000L

    @After fun tearDown() { Chrono.clear(); Chrono.clock = { System.nanoTime() / 1_000_000 } }

    @Test fun eachStepOncePerRun() {
        Chrono.clock = { t }
        assertNull(Chrono.mark("eMule · démarrage", "ports ouverts")) // not begun
        Chrono.begin("eMule · démarrage")
        t += 1_200
        assertEquals(1_200L, Chrono.mark("eMule · démarrage", "ports ouverts"))
        t += 300
        assertNull(Chrono.mark("eMule · démarrage", "ports ouverts"))
        assertEquals(1_500L, Chrono.mark("eMule · démarrage", "1re connexion serveur"))
        assertEquals(mapOf("1re connexion serveur" to 1_500L, "ports ouverts" to 1_200L), Chrono.snapshot()["eMule · démarrage"])
        assertTrue(Chrono.summary().contains("ports ouverts 1200 ms, 1re connexion serveur 1500 ms"))
        // a new run starts from zero
        Chrono.begin("eMule · démarrage")
        assertEquals(0L, Chrono.mark("eMule · démarrage", "ports ouverts"))
    }
}
