package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class IdentityExportTest {
    private fun engine(root: File, port: Int) = Ed2kEngine(
        File(root, "data"), File(root, "dl"), ServerList(File(root, "data/server.met"), { emptyList() }), { null },
        Ed2kOptions(tcpPort = port, kad = false, portMapping = false),
    )

    /** The identity moves to another install: same user hash, same RSA key. */
    @Test fun exportThenImport() {
        val a = Files.createTempDirectory("id-a").toFile()
        val b = Files.createTempDirectory("id-b").toFile()
        val ea = engine(a, 47301); val eb = engine(b, 47302)
        try {
            ea.start(); ea.stop()
            val text = ea.exportIdentity()
            assertTrue(text.contains("userhash=${ea.userHashHex}"))
            eb.importIdentity(text)
            assertEquals(ea.userHashHex, eb.userHashHex)
            val ka = RsaKey.fromCryptKeyDat(File(a, "data/cryptkey.dat").readBytes())
            val kb = RsaKey.fromCryptKeyDat(File(b, "data/cryptkey.dat").readBytes())
            assertTrue(ka.privateKeyInfo().contentEquals(kb.privateKeyInfo()))
            // aMule's own cryptkey.dat works too.
            val amule = javaClass.getResource("/amule-cryptkey.dat")!!.readText()
            eb.importIdentity("userhash=0123456789abcdef0123456789abcdef\ncryptkey=" + amule.lines().joinToString("") { it.trim() })
            assertEquals("0123456789abcdef0123456789abcdef", eb.userHashHex)
        } finally { ea.close()
            eb.close()
            a.deleteTree()
            b.deleteTree() }
    }
}
