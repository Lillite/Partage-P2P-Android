package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** VT-M4: what the speed benches accept and refuse. */
class SpeedFloorsTest {
    private val floors = SpeedFloors(
        """
        # en-tête

        debit | 100 | + | 15
        montee | 20 | - | 25   # secondes
        """,
    )

    @Test fun aDropIsRefusedInItsOwnDirection() {
        assertEquals(emptyList<String>(), floors.refused(mapOf("debit" to 85.1, "montee" to 24.9)))
        assertEquals(emptyList<String>(), floors.refused(mapOf("debit" to 300.0, "montee" to 1.0)))
        assertEquals(listOf("debit : 84.00, limite 85.00 (référence 100.00)"), floors.refused(mapOf("debit" to 84.0)))
        assertEquals(listOf("montee : 26.00, limite 25.00 (référence 20.00)"), floors.refused(mapOf("montee" to 26.0)))
        assertEquals(1, floors.refused(mapOf("debit" to Double.NaN)).size)
    }

    @Test fun anUnknownValueIsRefused() {
        assertEquals(listOf("autre : aucune référence dans config/vitesse.txt"), floors.refused(mapOf("autre" to 1.0)))
    }

    @Test fun aBrokenLineIsNotIgnored() {
        assertThrows(IllegalArgumentException::class.java) { SpeedFloors("debit | 100 | 15") }
    }

    @Test fun theRepositoryHasItsReferences() {
        val all = SpeedFloors.ofTheRepository().floors
        assertTrue(all.isNotEmpty() && all.values.all { it.reference > 0 && it.marginPercent > 0 })
        assertTrue("clés refusées par MeasureLog", all.keys.all { Regex("[a-z0-9_]+").matches(it) })
    }
}
