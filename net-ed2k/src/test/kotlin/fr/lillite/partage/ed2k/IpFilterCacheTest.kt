package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.nio.file.Files
import kotlin.random.Random

/** CX-29: the IP filter comes back from its binary cache, the same, faster, and never stale. */
class IpFilterCacheTest {
    private val dir: File = Files.createTempDirectory("ipcache").toFile()

    @After fun tearDown() { dir.deleteTree() }

    /** A list the size of eMule-Security's (176 000 ranges), with levels and descriptions. */
    private fun bigList(n: Int = 176_000): ByteArray {
        val r = Random(3)
        val sb = StringBuilder(n * 60)
        var ip = 16_777_216L
        repeat(n) { i ->
            ip += r.nextLong(1, 20_000)
            val end = ip + r.nextLong(0, 255)
            fun d(v: Long) = "${(v shr 24) and 255}.${(v shr 16) and 255}.${(v shr 8) and 255}.${v and 255}"
            sb.append(d(ip)).append(" - ").append(d(end)).append(" , ").append(if (i % 10 == 0) 200 else 0)
                .append(" , Bloc ").append(i % 5000).append('\n')
            ip = end + 1
        }
        return sb.toString().toByteArray(Charsets.ISO_8859_1)
    }

    private fun probe(f: IpFilter, samples: List<InetAddress>) = samples.map { f.match(it, count = false) }

    @Test fun cacheGivesTheSameFilterFaster() {
        val list = bigList()
        IpFilter(dir).replace(list, "test")
        val samples = (0 until 5000).map { InetAddress.getByAddress(Random(it).nextBytes(4)) }
        fun timed(block: () -> IpFilter): Pair<IpFilter, Long> { val t0 = System.nanoTime(); val f = block(); return f to (System.nanoTime() - t0) / 1_000_000 }

        // before: no cache, the text list is parsed (best of 3, warm JVM)
        var before = Long.MAX_VALUE; var parsed: IpFilter? = null
        repeat(3) { File(dir, "ipfilter.cache").delete(); val (f, ms) = timed { IpFilter(dir).also { it.load() } }; assertFalse(f.loadedFromCache); before = minOf(before, ms); parsed = f }
        var after = Long.MAX_VALUE; var cached: IpFilter? = null
        repeat(3) { val (f, ms) = timed { IpFilter(dir).also { it.load() } }; assertTrue(f.loadedFromCache); after = minOf(after, ms); cached = f }
        println("Mesure CX-29 : filtre IP de 176 000 plages chargé en $before ms depuis le texte, $after ms depuis le cache")
        fr.lillite.partage.core.MeasureLog.note("cx_filtre_ip_ms" to after)
        assertEquals(parsed!!.size, cached!!.size)
        assertEquals("mêmes réponses", probe(parsed!!, samples), probe(cached!!, samples))
        assertTrue("au moins deux fois plus rapide ($before → $after ms)", after * 2 < before)
    }

    @Test fun cacheIsNeverStale() {
        val f = IpFilter(dir)
        f.replace("1.2.3.0 - 1.2.3.255 , 0 , Premier\n".toByteArray(), "a")
        val a = InetAddress.getByName("1.2.3.4"); val b = InetAddress.getByName("5.6.7.8")
        // a new list: the cache follows
        f.replace("5.6.7.0 - 5.6.7.255 , 0 , Second\n".toByteArray(), "b")
        IpFilter(dir).also { it.load() }.let { g -> assertTrue(g.loadedFromCache); assertNull(g.match(a, false)); assertEquals("Second", g.match(b, false)) }
        // a level change: the cache of the old level is not used
        IpFilter(dir).also { it.level = 0; it.load() }.let { g -> assertFalse(g.loadedFromCache); assertNull(g.match(b, false)) }
        // the text file changed behind our back: read again
        Thread.sleep(1100)
        File(dir, "ipfilter.dat").writeText("1.2.3.0 - 1.2.3.255 , 0 , Remis\n")
        IpFilter(dir).also { it.load() }.let { g -> assertFalse(g.loadedFromCache); assertEquals("Remis", g.match(a, false)) }
    }

    @Test fun brokenCacheFallsBackToTheList() {
        IpFilter(dir).replace("1.2.3.0 - 1.2.3.255 , 0 , Premier\n".toByteArray(), "a")
        val c = File(dir, "ipfilter.cache")
        c.writeBytes(c.readBytes().copyOf(30))
        val g = IpFilter(dir).also { it.load() }
        assertFalse(g.loadedFromCache)
        assertNotNull("filtre actif malgré le cache abîmé", g.match(InetAddress.getByName("1.2.3.4"), false))
        assertTrue("cache refait", IpFilter(dir).also { it.load() }.loadedFromCache)
    }

    @Test fun clearRemovesTheCache() {
        val f = IpFilter(dir)
        f.replace("1.2.3.0 - 1.2.3.255 , 0 , Premier\n".toByteArray(), "a")
        assertTrue(File(dir, "ipfilter.cache").isFile)
        f.clear()
        assertFalse(File(dir, "ipfilter.cache").exists())
    }

    /** A list that cannot be read in full never leaves an empty cache that later starts would trust. */
    @Test fun failedReadWritesNoCache() {
        IpFilter(dir).replace("1.2.3.0 - 1.2.3.255 , 0 , Premier\n".toByteArray(), "a")
        File(dir, "ipfilter.cache").delete()
        val broken = IpFilter(dir).also {
            it.openList = { throw OutOfMemoryError("simulé") }
            it.load()
        }
        assertEquals(0, broken.size)
        assertFalse("aucun cache vide écrit", File(dir, "ipfilter.cache").exists())
        val next = IpFilter(dir).also { it.load() }
        assertFalse(next.loadedFromCache)
        assertNotNull("la liste est relue au démarrage suivant", next.match(InetAddress.getByName("1.2.3.4"), false))
    }

    /** Ticket #192: the IP filter is read under the lock of the big lists, like the country base. */
    @Test fun listIsReadUnderTheBigListsLock() {
        IpFilter(dir).replace("1.2.3.0 - 1.2.3.255 , 0 , Premier\n".toByteArray(), "a")
        File(dir, "ipfilter.cache").delete()
        var held = false
        val f = IpFilter(dir).also {
            it.openList = { file ->
                held = Thread.holdsLock(BigLists.lock)
                file.inputStream()
            }
            it.load()
        }
        assertTrue(held)
        held = false
        f.reapply()
        assertTrue(held)
        assertFalse(Thread.holdsLock(BigLists.lock))
    }
}
