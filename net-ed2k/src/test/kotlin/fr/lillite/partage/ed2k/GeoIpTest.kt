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
        appendLine("2001:db8::1:0,2001:db8::1:ffff,NL") // adjacent, same country: merged
        appendLine("2a01:e00::,2a01:e3f:ffff:ffff:ffff:ffff:ffff:ffff,FR")
        appendLine("2c0f:ffff::,2c0f:ffff:ffff:ffff:ffff:ffff:ffff:ffff,ZA")
        appendLine("garbage line")
    }

    /** LD-28: the codes of the base and the ranges of chosen countries, for the BitTorrent IP filter. */
    @Test fun ld28CodesAndRangesOfCountries() {
        val g = GeoIp(tmp.newFile("geo.bin"))
        g.import(ByteArrayInputStream(csv().toByteArray()))
        assertEquals(setOf("AU", "FR", "DE", "US", "CA", "NL", "ZA"), g.codes())
        val fr = g.ranges(setOf("fr"))
        org.junit.Assert.assertTrue(fr.contains("2.0.0.0 - 2.1.255.255"))
        org.junit.Assert.assertTrue(fr.any { it.startsWith("2a01:e00:0:0:0:0:0:0 - ") || it.startsWith("2a01:e00::") })
        assertEquals(emptyList<String>(), g.ranges(emptySet()))
        assertEquals(1, g.ranges(setOf("AU")).size)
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
        // IPv6 (9 Dec. 2026): ranges, brackets and ports, zones, IPv4-mapped addresses.
        assertEquals("NL", g.country("2001:db8::1"))
        assertEquals("NL", g.country("[2001:db8::1:42]:6881"))
        assertEquals("FR", g.country("2a01:e0a:12:3456::7"))
        assertEquals("FR", g.country("2a01:e3f:ffff:ffff:ffff:ffff:ffff:ffff"))
        assertEquals("ZA", g.country("2c0f:ffff:1::1"))
        assertEquals("FR", g.country("2a01:e00::1%wlan0"))
        assertEquals("DE", g.country("::ffff:5.5.5.9"))
        assertNull(g.country("2a01:e40::1"))
        assertNull(g.country("fe80::1"))
        assertNull(g.country("not:an:address"))
        assertEquals(true, g.hasV6)
        val again = GeoIp(f).apply { load() }
        assertEquals(n, again.size)
        assertEquals("US", again.country("100.0.0.1"))
        assertEquals("FR", again.country("2a01:e0a::1"))
        // Plain CSV works too.
        assertEquals(n, GeoIp(tmp.newFile("b.bin")).import(ByteArrayInputStream(csv().toByteArray())))
        assertEquals(0x20010db8L shl 32, GeoIp.ipv6("2001:db8::")!!.first)
        assertNull(GeoIp.ipv6("1.2.3.4"))
        assertNull(GeoIp.ipv6("1:2:3:4:5:6:7:8:9"))
        assertEquals("🇫🇷", GeoIp.flag("fr"))
        assertEquals("", GeoIp.flag(null))
    }

    /** Ticket #192 : rows out of order are sorted, equal starts keep file order (the first range wins). */
    @Test fun unsortedFileIsSortedAndFirstRangeWins() {
        val lines = buildString {
            for (i in 199 downTo 0) appendLine("100.$i.0.0,100.$i.255.255,${if (i % 2 == 0) "US" else "CA"}")
            appendLine("9.9.9.0,9.9.9.255,FR")
            appendLine("9.9.9.0,9.9.9.255,DE") // same start, later in the file: ignored
            appendLine("2c0f:ffff::,2c0f:ffff:ffff:ffff:ffff:ffff:ffff:ffff,ZA")
            appendLine("2001:db8::,2001:db8::ffff,NL")
            appendLine("2001:db8::,2001:db8::ffff,BE") // same start: ignored
        }
        val g = GeoIp(tmp.newFile("u.bin"))
        assertEquals(201, g.import(ByteArrayInputStream(lines.toByteArray())))
        assertEquals("FR", g.country("9.9.9.9"))
        assertEquals("US", g.country("100.0.1.1"))
        assertEquals("CA", g.country("100.199.1.1"))
        assertEquals("NL", g.country("2001:db8::5"))
        assertEquals("ZA", g.country("2c0f:ffff:1::1"))
        assertEquals(listOf(0, 3, 1, 2, 4), GeoIpRows.stableOrder(5) { x, y -> intArrayOf(1, 2, 2, 1, 3)[x].compareTo(intArrayOf(1, 2, 2, 1, 3)[y]) }.toList())
    }

    /**
     * Ticket #192 (monkey, Android 17, seed 655): the country base and the IP filter are read one
     * at a time. The input stream of the base checks, while it is read, that it holds the lock
     * of the big lists, the one the IP filter takes too.
     */
    @Test fun baseIsReadUnderTheBigListsLock() {
        var held = false
        val data = csv().toByteArray()
        val stream = object : java.io.InputStream() {
            private val inner = ByteArrayInputStream(data)
            override fun read(): Int {
                held = held || Thread.holdsLock(BigLists.lock)
                return inner.read()
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                held = held || Thread.holdsLock(BigLists.lock)
                return inner.read(b, off, len)
            }
        }
        GeoIp(tmp.newFile("lock.bin")).import(stream)
        org.junit.Assert.assertTrue(held)
        org.junit.Assert.assertFalse(Thread.holdsLock(BigLists.lock))
    }

    /**
     * Ticket #192: a base the size of DB-IP's (320 000 IPv4 and 400 000 IPv6 ranges) is read in a
     * JVM limited to 56 MB of heap (the new reading passes at 48 MB). The former reading (one boxed Triple per line) needed about
     * 96 MB there, and about 70 MB more than that at the peak on the phone.
     */
    @Test fun fullSizeBaseIsReadIn56MbOfHeap() {
        val gz = java.io.File(tmp.root, "big.csv.gz")
        GZIPOutputStream(gz.outputStream().buffered()).bufferedWriter().use { w -> FullSizeBase.write(w) }
        val jvm = java.io.File(System.getProperty("java.home"), "bin/java").path
        val p = ProcessBuilder(
            jvm, "-Xmx56m", "-cp", System.getProperty("java.class.path"),
            FullSizeBase::class.java.name, gz.path, java.io.File(tmp.root, "big.bin").path,
        ).redirectErrorStream(true)
        // a heap limit from the environment would replace -Xmx56m without a word
        p.environment().remove("_JAVA_OPTIONS")
        p.environment().remove("JAVA_TOOL_OPTIONS")
        val child = p.start()
        val out = child.inputStream.bufferedReader().readText()
        if (!child.waitFor(2, java.util.concurrent.TimeUnit.MINUTES)) child.destroyForcibly()
        assertEquals(out, 0, child.exitValue())
        org.junit.Assert.assertTrue(out, out.contains("plages : 320000"))
    }

    /** Ticket #192: in-place merge drops an overlap (first range wins) and joins IPv6 ranges across the 64-bit boundary. */
    @Test fun inPlaceMergeKeepsTheOldRules() {
        val lines = buildString {
            for (i in 0 until 120) appendLine("50.$i.0.0,50.$i.0.255,${if (i % 2 == 0) "US" else "CA"}")
            appendLine("60.0.0.0,60.0.0.255,FR")
            appendLine("60.0.0.128,60.0.1.255,DE") // overlaps the range before: dropped
            appendLine("60.0.1.0,60.0.1.255,FR") // follows FR: merged
            appendLine("2001:db8::,2001:db8:0:0:ffff:ffff:ffff:ffff,NL")
            appendLine("2001:db8:0:1::,2001:db8:0:1::ffff,NL") // right after, across the low 64 bits: merged
            appendLine("2001:db8:0:1::8000,2001:db8:0:1::ffff,BE") // overlap: dropped
        }
        val g = GeoIp(tmp.newFile("m.bin"))
        assertEquals(121, g.import(ByteArrayInputStream(lines.toByteArray())))
        assertEquals("FR", g.country("60.0.0.200"))
        assertEquals("FR", g.country("60.0.1.200"))
        assertEquals("NL", g.country("2001:db8:0:1::9000"))
        assertEquals(1, g.ranges(setOf("NL")).size)
        assertEquals(emptyList<String>(), g.ranges(setOf("DE", "BE")))
    }
}

/** A base the size of DB-IP's, and its reading in a child JVM with a small heap (ticket #192). */
object FullSizeBase {
    private fun v4(x: Long) = "${x shr 24}.${(x shr 16) and 255}.${(x shr 8) and 255}.${x and 255}"

    fun write(w: java.io.Writer) {
        for (i in 0 until 320_000) {
            val a = 0x01000000L + i * 32L
            w.write("${v4(a)},${v4(a + 15)},${if (i % 2 == 0) "FR" else "DE"}\n")
        }
        for (i in 0 until 400_000) {
            val h = Integer.toHexString(0x2000 + i / 65536)
            val l = Integer.toHexString(i % 65536)
            w.write("$h:$l::,$h:$l::ff,${if (i % 2 == 0) "NL" else "BE"}\n")
        }
    }

    @JvmStatic fun main(args: Array<String>) {
        val g = GeoIp(java.io.File(args[1]))
        val n = java.io.File(args[0]).inputStream().use { g.import(it) }
        check(g.country("1.0.0.3") == "FR" && g.country("1.0.0.35") == "DE" && g.country("2000:0::1") == "NL")
        println("plages : $n")
    }
}
