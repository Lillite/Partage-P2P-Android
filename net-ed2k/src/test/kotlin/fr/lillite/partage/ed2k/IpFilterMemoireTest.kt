package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.management.ManagementFactory
import kotlin.random.Random

/**
 * #326: the IP filter list is read without filling the heap, and reads exactly what the former
 * reading (whole String, regular expression, Triples, boxed sort) read. The former reading is kept
 * here, word for word, as the reference.
 */
class IpFilterMemoireTest {
    private object Former {
        private val DOTTED = Regex("""(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})""")

        private fun ipOf(m: MatchResult): Long? {
            var v = 0L
            for (i in 1..4) {
                val p = m.groupValues[i].toInt()
                if (p > 255) return null
                v = (v shl 8) or p.toLong()
            }
            return v
        }

        fun parse(text: ByteArray, level: Int): List<Triple<Long, Long, String>> {
            val out = ArrayList<Triple<Long, Long, String>>()
            val names = HashMap<String, String>()
            text.toString(Charsets.ISO_8859_1).lineSequence().forEach { raw ->
                val line = raw.trim()
                if (line.isEmpty() || line[0] == '#' || line.startsWith("//")) return@forEach
                val ips = DOTTED.findAll(line).take(2).toList()
                if (ips.size < 2) return@forEach
                val a = ipOf(ips[0]) ?: return@forEach
                val z = ipOf(ips[1]) ?: return@forEach
                if (z < a) return@forEach
                val firstIp = ips[0].range.first
                val why: String
                if (firstIp > 0 && line.lastIndexOf(':', firstIp) >= 0 && line.substring(0, firstIp).trimEnd().endsWith(":")) {
                    why = line.substring(0, line.lastIndexOf(':', firstIp)).trim()
                } else {
                    val rest = line.substring(ips[1].range.last + 1).split(',', limit = 3)
                    val lvl = rest.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
                    if (lvl >= level) return@forEach
                    why = rest.getOrNull(2)?.trim().orEmpty()
                }
                val kept = why.take(IpFilter.MAX_REASON)
                out += Triple(a, z, names.getOrPut(kept) { kept })
            }
            return out
        }

        fun merge(parsed: List<Triple<Long, Long, String>>): Triple<LongArray, LongArray, Array<String>> {
            val order = parsed.indices.sortedBy { parsed[it].first }
            val ss = ArrayList<Long>(order.size)
            val ee = ArrayList<Long>(order.size)
            val rr = ArrayList<String>(order.size)
            for (i in order) {
                val (a, z, why) = parsed[i]
                if (ss.isNotEmpty() && a <= ee.last() + 1) {
                    if (z > ee.last()) ee[ee.size - 1] = z
                } else {
                    ss += a
                    ee += z
                    rr += why
                }
            }
            return Triple(ss.toLongArray(), ee.toLongArray(), rr.toTypedArray())
        }
    }

    /** Gives its bytes a few at a time: lines, and \r\n, cut across reads. */
    private class Trickle(private val bytes: ByteArray, seed: Int) : java.io.InputStream() {
        private val rnd = Random(seed)
        private var at = 0

        override fun read(): Int = if (at < bytes.size) bytes[at++].toInt() and 0xFF else -1

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (at >= bytes.size) return -1
            val n = minOf(len, 1 + rnd.nextInt(7), bytes.size - at)
            System.arraycopy(bytes, at, b, off, n)
            at += n
            return n
        }
    }

    private fun table(t: IpFilterRows.Table) = (0 until t.size).map { Triple(t.start(it), t.end(it), t.why(it)) }

    private fun same(text: ByteArray, level: Int = IpFilter.DEFAULT_LEVEL) {
        val former = Former.parse(text, level)
        assertEquals(former, IpFilter.parse(text, level))
        val (fs, fe, fr) = Former.merge(former)
        val expected = fs.indices.map { Triple(fs[it], fe[it], fr[it]) }
        assertEquals(expected, table(IpFilterRows.merge(IpFilterRows.read(text, level))))
        assertEquals(expected, table(IpFilterRows.merge(IpFilterRows.read(Trickle(text, text.size), level))))
    }

    @Test fun tricky_lines_read_as_before() {
        val lines = listOf(
            "# commentaire", "// autre commentaire", "", "   ", "\t001.002.003.000 - 001.002.003.255 , 000 , Espion\t",
            "010.000.000.000 - 010.000.000.010 , 200 , Autorisé (niveau haut)",
            "005.000.000.000 - 005.000.000.100 , 100 , Plage A", "005.000.000.050 - 005.000.001.000 , 100 , Plage B",
            "999.1.1.1 - 1.1.1.1 , 0 , invalide", "1.1.1.1 - 999.1.1.1 , 0 , invalide aussi", "2.2.2.2 - 1.1.1.1 , 0 , à l'envers",
            "1234.5.6.7 - 1.2.3.4567 , 0 , chiffres en trop", "12.34.56.789 - 99.1.2.3 , 0 , dernier groupe trop grand",
            "Anti P2P corp:9.9.9.0-9.9.9.255", "a:b:c:7.7.7.0-7.7.7.9", "  deux points : 6.6.6.0 - 6.6.6.9",
            "x 3.3.3.3 - 3.3.3.4", "3.3.3.3-3.3.3.9,50", "3.3.3.3 - 3.3.3.9 , abc , niveau illisible", "4.4.4.4 4.4.4.8 , 1 , a,b,c",
            "1.2.3 - 4.5.6.7 , 0 , incomplet", "1..2.3.4 - 5.6.7.8", "0.0.0.0 - 255.255.255.255 , 0 , tout",
            "\u00a0 8.8.8.8 - 8.8.8.8 , 0 , espace insécable", "1.2.3.4.5 - 6.7.8.9 , 0 , cinq parties",
            "x".repeat(2000) + ":1.1.1.1-1.1.1.2", "Nom ${"y".repeat(1500)}  ,  ".let { "1.0.0.0 - 1.0.0.9 , 0 , $it" },
        )
        for (sep in listOf("\n", "\r\n", "\r")) {
            same(lines.joinToString(sep).toByteArray(Charsets.ISO_8859_1))
            same(lines.joinToString(sep).toByteArray(Charsets.ISO_8859_1), level = 255)
            same(lines.joinToString(sep).toByteArray(Charsets.ISO_8859_1), level = 0)
        }
        val cr = '\r'.toString()
        val lf = '\n'.toString()
        same(listOf("1.1.1.1 - 1.1.1.2", cr, lf, cr, lf, lf, cr, "3.3.3.3 - 3.3.3.4", cr).joinToString("").toByteArray())
        same(ByteArray(0))
    }

    @Test fun random_lines_read_as_before() {
        val rnd = Random(326)
        val alphabet = "0123456789.....---,,,:: #/abcXYZ" + listOf('\t', '\u00e9', '\u00a0', '\r', '\n').joinToString("")
        repeat(40) {
            val sb = StringBuilder()
            repeat(500) {
                if (rnd.nextInt(3) == 0) {
                    repeat(rnd.nextInt(60)) { sb.append(alphabet[rnd.nextInt(alphabet.length)]) }
                } else {
                    fun ip() = (1..4).joinToString(".") { rnd.nextInt(if (rnd.nextInt(20) == 0) 1000 else 256).toString() }
                    sb.append(ip()).append(" - ").append(ip()).append(" , ").append(rnd.nextInt(300)).append(" , n").append(rnd.nextInt(50))
                }
                sb.append(listOf("\n", "\r\n", "\r")[rnd.nextInt(3)])
            }
            same(sb.toString().toByteArray(Charsets.ISO_8859_1), rnd.nextInt(256))
        }
    }

    /** A list shaped like eMule-Security's: 200 000 lines, about 11 MB. */
    private fun bigList(): ByteArray {
        val rnd = Random(1203)
        val sb = StringBuilder(12_000_000)
        var base = 0x01000000L
        repeat(200_000) {
            base += rnd.nextLong(1, 20_000)
            val end = base + rnd.nextLong(0, 5_000)
            fun dotted(v: Long) = "%03d.%03d.%03d.%03d".format((v shr 24) and 255, (v shr 16) and 255, (v shr 8) and 255, v and 255)
            sb.append(dotted(base)).append(" - ").append(dotted(end)).append(" , 000 , [L1]Organisation numéro ").append(rnd.nextInt(30_000)).append('\n')
        }
        return sb.toString().toByteArray(Charsets.ISO_8859_1)
    }

    private fun allocated(block: () -> Unit): Long {
        val mx = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val id = Thread.currentThread().id
        val before = mx.getThreadAllocatedBytes(id)
        block()
        return mx.getThreadAllocatedBytes(id) - before
    }

    @Test fun the_big_list_is_read_with_far_less_memory() {
        val text = bigList()
        same(text)
        var keep: Any? = null
        val former = allocated { keep = Former.merge(Former.parse(text, IpFilter.DEFAULT_LEVEL)) }
        val lean = allocated { keep = IpFilterRows.merge(IpFilterRows.read(java.io.ByteArrayInputStream(text), IpFilter.DEFAULT_LEVEL)) }
        assertTrue(keep != null)
        println("Liste de ${text.size / 1024} Kio : ${former / 1_048_576} Mo alloués avant, ${lean / 1_048_576} Mo maintenant")
        assertTrue("$lean octets alloués, contre $former avant", lean * 8 < former)
        // what stays in memory: primitive arrays and one block of descriptions, no String per range
        val t = IpFilterRows.merge(IpFilterRows.read(text, IpFilter.DEFAULT_LEVEL))
        val held = t.starts.size * 12L + t.reasons.bytes.size + t.reasons.offsets.size * 4L
        println("Filtre gardé en mémoire : ${held / 1024} Kio pour ${t.size} plages")
        assertTrue(held < text.size)
    }

    /** The whole path of a download: zip and gzip unpacked to a file, read from it, same answers as before. */
    @Test fun a_zipped_list_gives_the_same_filter() {
        val text = bigList()
        val (fs, fe, fr) = Former.merge(Former.parse(text, IpFilter.DEFAULT_LEVEL))
        val zip = java.io.ByteArrayOutputStream().also { o ->
            java.util.zip.ZipOutputStream(o).use { z ->
                z.putNextEntry(java.util.zip.ZipEntry("lisez-moi.html"))
                z.write("<html>pas la liste</html>".toByteArray())
                z.putNextEntry(java.util.zip.ZipEntry("guarding.p2p.dat"))
                z.write(text)
            }
        }.toByteArray()
        val gz = java.io.ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { it.write(text) } }.toByteArray()
        for (packed in listOf(zip, gz, text)) {
            for (downloaded in listOf(false, true)) {
                val dir = java.nio.file.Files.createTempDirectory("ipf326").toFile()
                try {
                    val f = IpFilter(dir)
                    // given in memory (import), or downloaded to a file first (update, #326)
                    if (downloaded) {
                        f.fetchList = { _, to -> to.writeBytes(packed) }
                        assertEquals(fs.size, f.update("https://liste.example/ipfilter.zip"))
                    } else {
                        assertEquals(fs.size, f.replace(packed, "test"))
                    }
                    assertTrue(java.io.File(dir, "ipfilter.dat").readBytes().contentEquals(text))
                    assertTrue(!java.io.File(dir, "ipfilter.dat.tmp").exists())
                    assertTrue(!java.io.File(dir, "ipfilter.download.tmp").exists())
                    val rnd = Random(packed.size)
                    repeat(3000) {
                        val i = rnd.nextInt(fs.size)
                        val inside = fs[i] + rnd.nextLong(0, fe[i] - fs[i] + 1)
                        val addr = java.net.InetAddress.getByAddress(ByteArray(4) { k -> (inside shr (24 - 8 * k)).toInt().toByte() })
                        assertEquals(fr[i].ifEmpty { "filtre IP" }, f.match(addr, count = false))
                    }
                    // and the same once read back from the cache
                    val g = IpFilter(dir).also { it.load() }
                    assertTrue(g.loadedFromCache)
                    assertEquals(fs.size, g.size)
                } finally {
                    dir.deleteTree()
                }
            }
        }
    }

    /**
     * Asked again and again while the list is being downloaded (the monkey, #326): one download,
     * every ask gets its answer, and the next ask after it downloads afresh.
     */
    @Test fun asking_again_during_a_download_downloads_once() {
        val dir = java.nio.file.Files.createTempDirectory("ipf326").toFile()
        try {
            val f = IpFilter(dir)
            val downloads = java.util.concurrent.atomic.AtomicInteger()
            val started = java.util.concurrent.CountDownLatch(1)
            val release = java.util.concurrent.CountDownLatch(1)
            f.fetchList = { _, to ->
                downloads.incrementAndGet()
                started.countDown()
                release.await()
                to.writeText("1.2.3.0 - 1.2.3.255 , 0 , Premier\n")
            }
            val pool = java.util.concurrent.Executors.newFixedThreadPool(6)
            val url = "https://liste.example/ipfilter.zip"
            val first = pool.submit<Int> { f.update(url) }
            started.await()
            val others = List(5) { pool.submit<Int> { f.update(url) } }
            Thread.sleep(200)
            release.countDown()
            assertEquals(1, first.get())
            others.forEach { assertEquals(1, it.get()) }
            assertEquals(1, downloads.get())
            assertEquals(1, f.update(url))
            assertEquals(2, downloads.get())
            // a failure reaches every ask too, and leaves the list in use
            f.fetchList = { _, _ -> error("hors ligne") }
            assertTrue(runCatching { f.update(url) }.isFailure)
            assertEquals("Premier", f.match(java.net.InetAddress.getByName("1.2.3.4"), count = false))
            pool.shutdown()
        } finally {
            dir.deleteTree()
        }
    }

    /**
     * Two addresses asked at the same time take turns (they share the downloaded file), each gets
     * its own list, and a start meanwhile never deletes the file being downloaded.
     */
    @Test fun two_addresses_at_once_take_turns() {
        val dir = java.nio.file.Files.createTempDirectory("ipf326").toFile()
        try {
            val f = IpFilter(dir)
            val inside = java.util.concurrent.atomic.AtomicInteger()
            val most = java.util.concurrent.atomic.AtomicInteger()
            val started = java.util.concurrent.CountDownLatch(1)
            f.fetchList = { u, to ->
                most.accumulateAndGet(inside.incrementAndGet(), ::maxOf)
                to.writeText(if (u.endsWith("a")) "1.2.3.0 - 1.2.3.255 , 0 , Liste A\n" else "5.6.7.0 - 5.6.7.255 , 0 , Liste B\n")
                started.countDown()
                Thread { f.load() }.apply { start() }.join() // an engine start meanwhile
                Thread.sleep(150)
                assertTrue("fichier téléchargé gardé", to.isFile)
                inside.decrementAndGet()
            }
            val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
            val a = pool.submit<Int> { f.update("https://liste.example/a") }
            started.await()
            val b = pool.submit<Int> { f.update("https://liste.example/b") }
            assertEquals(1, a.get())
            assertEquals(1, b.get())
            assertEquals(1, most.get())
            assertEquals("Liste B", f.match(java.net.InetAddress.getByName("5.6.7.8"), count = false))
            assertEquals("https://liste.example/b", f.info().source)
            pool.shutdown()
        } finally {
            dir.deleteTree()
        }
    }

    /** A list left half unpacked by a killed app (about 50 MB) is deleted at the next start; the list stays. */
    @Test fun a_list_left_half_unpacked_is_deleted_at_start() {
        val dir = java.nio.file.Files.createTempDirectory("ipf326").toFile()
        try {
            IpFilter(dir).replace("1.2.3.0 - 1.2.3.255 , 0 , Premier\n".toByteArray(), "a")
            java.io.File(dir, "ipfilter.dat.tmp").writeText("1.2.3.0 - 1.2")
            java.io.File(dir, "ipfilter.download.tmp").writeText("PK")
            val g = IpFilter(dir).also { it.load() }
            assertTrue(!java.io.File(dir, "ipfilter.dat.tmp").exists())
            assertTrue(!java.io.File(dir, "ipfilter.download.tmp").exists())
            assertEquals("Premier", g.match(java.net.InetAddress.getByName("1.2.3.4"), count = false))
        } finally {
            dir.deleteTree()
        }
    }

    /** A page that is not a list leaves the filter in use, and no file half written. */
    @Test fun a_page_instead_of_a_list_changes_nothing() {
        val dir = java.nio.file.Files.createTempDirectory("ipf326").toFile()
        try {
            val f = IpFilter(dir)
            f.replace("1.2.3.0 - 1.2.3.255 , 0 , Premier\n".toByteArray(), "a")
            val refused = runCatching { f.replace("<html>erreur 404</html>".toByteArray(), "b") }
            assertTrue(refused.isFailure)
            assertEquals("Premier", f.match(java.net.InetAddress.getByName("1.2.3.4"), count = false))
            assertTrue(!java.io.File(dir, "ipfilter.dat.tmp").exists())
            assertEquals("1.2.3.0 - 1.2.3.255 , 0 , Premier\n", java.io.File(dir, "ipfilter.dat").readText())
        } finally {
            dir.deleteTree()
        }
    }

    @Test fun no_whole_text_in_memory_and_no_boxed_row() {
        fun code(name: String) = java.io.File("src/main/kotlin/fr/lillite/partage/ed2k/$name").readText().lines()
            .filterNot { it.trim().startsWith("*") || it.trim().startsWith("//") || it.trim().startsWith("/**") }.joinToString("\n")
        val rows = code("IpFilterRows.kt")
        assertTrue(!rows.contains("lineSequence") && !rows.contains("Regex(") && !rows.contains("String(text") && !rows.contains("HashMap<"))
        val filter = code("IpFilter.kt")
        assertTrue(!filter.contains("Regex(") && !filter.contains("sortedBy") && !filter.contains("readBytes()") && !filter.contains("readUpTo"))
    }
}
