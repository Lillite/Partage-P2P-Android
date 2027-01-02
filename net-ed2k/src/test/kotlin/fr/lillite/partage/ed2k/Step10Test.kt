package fr.lillite.partage.ed2k

import fr.lillite.partage.core.ContentId
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class Step10Test {
    private fun hit(name: String, md4: String, sources: Int = 1) =
        SearchHit(name, 1_000_000, "ed2k://|file|x|1|$md4|/", NetworkId.KAD, "Kad", ContentId.Ed2kHash(md4), sources)

    @Test fun localIndexFindsWithoutAccentsAndSurvivesRestart() {
        val dir = Files.createTempDirectory("idx").toFile()
        val f = java.io.File(dir, "index.tsv")
        val a = "0123456789abcdef0123456789abcdef"
        val b = "fedcba9876543210fedcba9876543210"
        Ed2kIndex(f).add(listOf(hit("Le Fabuleux Destin d'Amélie\tPoulain.avi", a, 5), hit("Autre chose.mkv", b)))
        val again = Ed2kIndex(f)
        assertEquals(2, again.size)
        val r = again.search("amelie poulain")
        assertEquals(listOf(a), r.map { it.md4 })
        assertEquals(5, r[0].sources)
        assertTrue(again.search("introuvable").isEmpty())
        // A newer answer replaces the older one.
        again.add(listOf(hit("Autre chose.mkv", b, 9)))
        assertEquals(9, Ed2kIndex(f).search("autre").single().sources)
        again.clear()
        assertEquals(0, Ed2kIndex(f).size)
    }

    /** The protection filter of names: never kept, so never searched nor asked for by the harvest. */
    @Test fun localIndexNeverKeepsAFilteredName() {
        val dir = Files.createTempDirectory("idx").toFile()
        val f = java.io.File(dir, "index.tsv")
        // the same name the classifier's own test refuses
        val refused = "something pthc something.avi"
        Ed2kIndex(f).add(listOf(hit(refused, "0123456789abcdef0123456789abcdef"), hit("Autre chose.mkv", "fedcba9876543210fedcba9876543210")))
        // and a line left by an earlier version
        f.appendText(listOf("00112233445566778899aabbccddeeff", "10", "1", "0", "1", refused).joinToString("\t") + "\n")
        val again = Ed2kIndex(f)
        assertEquals(1, again.size)
        assertTrue(again.search("something").isEmpty())
        assertTrue("something" !in again.frequentWords())
    }

    @Test fun localIndexCompactsPastItsLimit() {
        val dir = Files.createTempDirectory("idx").toFile()
        val f = java.io.File(dir, "index.tsv")
        // the in-memory index (used when SQLite cannot open) keeps its own limit and file
        val idx = Ed2kIndex(f, maxEntries = 100, inMemory = true)
        repeat(150) { i -> idx.add(listOf(hit("fichier $i", "%032x".format(i)))) }
        assertTrue(idx.size <= 100)
        assertTrue(f.readLines().size <= 100)
        idx.enabled = false
        idx.add(listOf(hit("ignoré", "%032x".format(999))))
        assertTrue(idx.search("ignore").isEmpty())
    }

    @Test fun importsEmulePreferences() {
        val ini = ConfigImport.parseIni("""
            [eMule]
            Nick=Exemple
            Port=4711
            UDPPort=4721
            MaxUpload=65535
            MaxDownload=800
            MaxConnections=500
            MaxHalfConnections=50
            ; comment
            [Obfuscation]
            IsClientCryptLayerSupported=1
            IsCryptLayerRequested=1
            IsClientCryptLayerRequired=0
        """.trimIndent())
        val s = ConfigImport.settings(ini)
        assertEquals("Exemple", s.nick)
        assertEquals(4711, s.tcpPort)
        assertEquals(4721, s.udpPort)
        assertEquals(0, s.maxUpload)
        assertEquals(800, s.maxDownload)
        assertEquals(500, s.maxConnections)
        assertEquals(50, s.halfOpen)
        assertEquals(2, s.obfuscation)
    }

    @Test fun importsAmuleConfAndUserHash() {
        val s = ConfigImport.settings(ConfigImport.parseIni("[eMule]\nPort=99999\nMaxUpload=0\n"))
        assertNull(s.tcpPort)
        assertEquals(0, s.maxUpload)
        assertNull(s.obfuscation)
        val dat = ByteArray(25).also { it[0] = 0x14; for (i in 1..16) it[i] = i.toByte() }
        assertEquals("0102030405060708090a0b0c0d0e0f10", ConfigImport.userHash(dat))
        assertNull(ConfigImport.userHash(ByteArray(25)))
        assertNull(ConfigImport.userHash(ByteArray(5)))
    }
}
