package fr.lillite.partage.ed2k

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class IpRangesTest {
    private fun a(s: String) = InetAddress.getByName(s)

    @Test fun singleCidrAndRanges() {
        val r = IpRanges(listOf("1.2.3.4", "10.0.0.0/8", "192.168.1.200-192.168.1.100", "pas une ip", "300.1.1.1"))
        assertTrue(r.contains(a("1.2.3.4")))
        assertFalse(r.contains(a("1.2.3.5")))
        assertTrue(r.contains(a("10.255.0.1")))
        assertTrue(r.contains(a("192.168.1.150")))
        assertFalse(r.contains(a("192.168.1.201")))
        assertFalse(r.contains(a("::1")))
        assertEquals(listOf("pas une ip", "300.1.1.1"), r.invalid)
        assertTrue(IpRanges(listOf("0.0.0.0/0")).contains(a("8.8.8.8")))
    }
}
