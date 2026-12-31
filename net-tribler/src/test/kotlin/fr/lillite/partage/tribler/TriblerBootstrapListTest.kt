package fr.lillite.partage.tribler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** LH-2: the bootstrap addresses are those of py-ipv8 3.2's configuration.py, all thirteen (31 Dec. 2026). */
class TriblerBootstrapListTest {
    @Test fun everyPyIpv8BootstrapAddressIsKnown() {
        val pyIpv8 = listOf(
            "130.161.119.206:6421", "130.161.119.206:6422", "131.180.27.155:6423", "131.180.27.156:6424",
            "131.180.27.161:6427", "131.180.27.161:6521", "131.180.27.161:6522", "131.180.27.162:6523",
            "131.180.27.162:6524", "130.161.119.215:6525", "130.161.119.215:6526", "130.161.119.201:6527",
            "130.161.119.201:6528",
        )
        val ours = Bootstrap.ADDRESSES.map { (h, p) -> "$h:$p" }
        assertEquals(ours.size, ours.toSet().size)
        assertTrue(ours.containsAll(pyIpv8))
        assertEquals(13, ours.size)
    }
}
