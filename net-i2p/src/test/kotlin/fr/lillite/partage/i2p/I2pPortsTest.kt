package fr.lillite.partage.i2p

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket

/** CX-49 and CX-57: the I2P router's port is drawn free, away from the other networks' ports. */
class I2pPortsTest {
    @Test fun drawnPortIsFreeAndInRange() {
        val p = I2pPorts.draw(emptySet())
        assertTrue(p in I2pPorts.RANGE)
        assertTrue(I2pPorts.free(p))
    }

    @Test fun neverAnotherNetworksPort() {
        val taken = (I2pPorts.RANGE.first..I2pPorts.RANGE.first + 5).toSet()
        // a draw that always lands on the taken ones, then in order: the first free after them
        val r = object : java.util.Random() { override fun nextInt(bound: Int) = 3 }
        assertEquals(I2pPorts.RANGE.first + 6, I2pPorts.draw(taken, r) { true })
    }

    @Test fun portTakenOnThePhoneIsSkipped() {
        val busy = I2pPorts.RANGE.first { I2pPorts.free(it) }
        ServerSocket(busy).use {
            assertFalse(I2pPorts.free(busy))
            val r = object : java.util.Random() { override fun nextInt(bound: Int) = busy - I2pPorts.RANGE.first }
            val p = I2pPorts.draw(emptySet(), r)
            assertTrue(p != busy && I2pPorts.free(p))
        }
    }

    /** CX-61: the router's whole range is already out of the ranges a new port must avoid. */
    @Test fun cx61RangeAvoidsTheDynamicAndReservedPorts() {
        val bad = I2pPorts.RANGE.filterNot { fr.lillite.partage.core.net.PortDraw.allowed(it, fr.lillite.partage.core.net.PortDraw.DEFAULT_DYNAMIC) }
        assertTrue("ports à éviter : $bad", bad.isEmpty())
    }
}
