package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.nio.file.Files
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SecurityTest {
    private val dat = """
        # eMule ipfilter.dat
        001.002.003.000 - 001.002.003.255 , 000 , Espion
        010.000.000.000 - 010.000.000.010 , 200 , Autorisé (niveau haut)
        005.000.000.000 - 005.000.000.100 , 100 , Plage A
        005.000.000.050 - 005.000.001.000 , 100 , Plage B chevauchante
        999.1.1.1 - 1.1.1.1 , 0 , invalide
    """.trimIndent().toByteArray()

    private val p2p = "Anti P2P corp:9.9.9.0-9.9.9.255\n# commentaire\nAutre:8.8.0.0-8.8.255.255\n".toByteArray()

    private fun ip(s: String) = InetAddress.getByName(s)

    private var lastDir: File? = null

    private fun filter(bytes: ByteArray, level: Int = IpFilter.DEFAULT_LEVEL): IpFilter =
        IpFilter(Files.createTempDirectory("ipf").toFile().also { lastDir = it }).also { it.level = level; it.replace(bytes, "test") }

    @Test fun ipfilterDatLevelsAndMerge() {
        val f = filter(dat)
        assertEquals("Espion", f.match(ip("1.2.3.4")))
        assertNull("niveau 200 ≥ 127 : laissé passer", f.match(ip("10.0.0.5")))
        // A and B overlap: one merged range 5.0.0.0 – 5.0.1.0
        assertEquals(2, f.size)
        assertEquals("Plage A", f.match(ip("5.0.0.200")))
        assertNotNull(f.match(ip("5.0.1.0")))
        assertNull(f.match(ip("5.0.1.1")))
        assertNull(f.match(ip("1.2.4.0")))
        assertEquals(3L, f.blockedCount.get())
        assertEquals("1.2.3.4", f.recentHits().last().address)
    }

    @Test fun levelChangeReappliesSavedList() {
        val f = filter(dat)
        assertNull(f.match(ip("10.0.0.5"), count = false))
        f.level = 255
        f.reapply()
        assertNotNull(f.match(ip("10.0.0.5"), count = false))
        // Reload from disk in a new instance
        val g = IpFilter(lastDir!!)
        g.load()
        assertEquals(2, g.size)
        assertEquals("test", g.source)
    }

    @Test fun p2pFormatGzipAndZip() {
        val f = filter(p2p)
        assertEquals("Anti P2P corp", f.match(ip("9.9.9.9")))
        assertEquals("Autre", f.match(ip("8.8.8.8")))
        val gz = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(p2p) } }.toByteArray()
        assertEquals(2, filter(gz).size)
        val zip = ByteArrayOutputStream().also { o ->
            ZipOutputStream(o).use { z ->
                z.putNextEntry(ZipEntry("lisezmoi.html")); z.write("<html>".toByteArray()); z.closeEntry()
                z.putNextEntry(ZipEntry("guarding.p2p")); z.write(p2p); z.closeEntry()
            }
        }.toByteArray()
        assertEquals(2, filter(zip).size)
    }

    @Test fun ipv6AndDisabledPass() {
        val f = filter(p2p)
        assertNull(f.match(ip("::1")))
        f.enabled = false
        assertNull(f.match(ip("9.9.9.9")))
    }

    @Test(expected = IllegalArgumentException::class)
    fun emptyListRefused() { filter("rien d'utile\n".toByteArray()) }

    @Test fun bansExpireAndPersist() {
        var now = 1_000_000L
        val dir = Files.createTempDirectory("bans").toFile()
        val b = Bans(dir) { now }
        b.ban("AABB", "1.2.3.4", "méchant", "test", 60_000)
        b.ban(null, "5.6.7.8", "sans hash", "ip", 0)
        assertNotNull(b.find("aabb", null))
        assertNotNull("même adresse, autre hash", b.find("ffff", "1.2.3.4"))
        assertNotNull(b.find(null, "5.6.7.8"))
        val c = Bans(dir) { now }.also { it.load() }
        assertEquals(2, c.list().size)
        now += 61_000
        assertNull(c.find("aabb", "1.2.3.4"))
        assertNotNull("ban définitif", c.find(null, "5.6.7.8"))
        c.unban("ip:5.6.7.8")
        assertTrue(c.list().isEmpty())
    }

    /** The network's thread bans and looks for bans: the disk is never waited for there, and several bans make one write. */
    @Test fun bansAreWrittenAsideAndOnce() {
        var now = 1_000_000L
        val dir = Files.createTempDirectory("bans").toFile()
        val writes = ArrayList<() -> Unit>()
        val b = Bans(dir, { writes += it }) { now }
        repeat(3) { b.ban(null, "1.2.3.$it", "x", "AICH", 60_000) }
        assertEquals(1, writes.size)
        assertFalse(java.io.File(dir, "bans.tsv").exists())
        writes.single()()
        assertEquals(3, Bans(dir) { now }.also { it.load() }.list().size)
        now += 61_000
        assertNull(b.find(null, "1.2.3.0"))
        assertEquals("an expired ban costs no write", 1, writes.size)
    }

    /** The engine closes connections from filtered addresses before any hello. */
    @Test fun engineRefusesFilteredPeers() {
        val root = Files.createTempDirectory("secu").toFile()
        val port = java.net.ServerSocket(0).use { it.localPort }
        val e = Ed2kEngine(
            dataDir = File(root, "ed2k"),
            downloadDir = File(root, "dl").apply { mkdirs() },
            serverList = ServerList(File(root, "ed2k/server.met"), { emptyList() }),
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = port, kad = false, portMapping = false),
        )
        try {
            e.start()
            awaitListening("127.0.0.1", port) // start() returns before the session listens (#156)
            fun closedAtOnce(): Boolean = java.net.Socket("127.0.0.1", port).use { so ->
                so.soTimeout = 3_000
                try { so.getInputStream().read() == -1 } catch (_: java.net.SocketTimeoutException) { false }
            }
            assertTrue("sans filtre, la connexion reste ouverte", !closedAtOnce())
            e.ipFilter.replace("Boucle:127.0.0.0-127.255.255.255\n".toByteArray(), null)
            assertTrue("adresse filtrée : fermée tout de suite", closedAtOnce())
            assertTrue(e.ipFilter.blockedCount.get() >= 1)
        } finally {
            e.close()
            root.deleteTree()
        }
    }
}
