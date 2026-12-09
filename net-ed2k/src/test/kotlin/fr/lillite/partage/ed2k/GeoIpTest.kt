package fr.lillite.partage.ed2k

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

class GeoIpTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun csv(): String = buildString {
        // DB-IP's layout: start,end,country, IPv4 then IPv6.
        appendLine("1.0.0.0,1.0.0.255,AU")
        appendLine("2.0.0.0,2.0.255.255,FR")
        appendLine("2.1.0.0,2.1.255.255,FR") // adjacent, same country: merged
        appendLine("\"5.5.5.0\",\"5.5.5.255\",\"de\"")
        appendLine("10.0.0.0,10.255.255.255,ZZ") // reserved
        for (i in 0 until 200) appendLine("100.$i.0.0,100.$i.255.255,${if (i % 2 == 0) "US" else "CA"}")
        appendLine("2001:db8::,2001:db8::ffff,NL")
        appendLine("garbage line")
    }

    @Test fun importsLooksUpAndReloads() {
        val f = tmp.newFile("geoip.bin")
        val g = GeoIp(f)
        val gz = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(csv().toByteArray()) } }.toByteArray()
        val n = g.import(ByteArrayInputStream(gz))
        assertEquals(1 + 1 + 1 + 1 + 200, n)
        assertEquals("AU", g.country("1.0.0.7"))
        assertEquals("FR", g.country("2.1.200.3"))
        assertEquals("DE", g.country("5.5.5.5:4662"))
        assertEquals("CA", g.country("100.199.3.3"))
        assertNull(g.country("10.1.2.3"))
        assertNull(g.country("3.3.3.3"))
        assertNull(g.country("0.0.0.1"))
        assertNull(g.country("2001:db8::1"))
        val again = GeoIp(f).apply { load() }
        assertEquals(n, again.size)
        assertEquals("US", again.country("100.0.0.1"))
        // Plain CSV works too.
        assertEquals(n, GeoIp(tmp.newFile("b.bin")).import(ByteArrayInputStream(csv().toByteArray())))
        assertEquals("🇫🇷", GeoIp.flag("fr"))
        assertEquals("", GeoIp.flag(null))
    }
}
