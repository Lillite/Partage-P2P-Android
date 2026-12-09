package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class JournalTest {
    @Test
    fun secretsAreMasked() {
        assertEquals("webUiPassword=*** port=8080", Journal.redact("webUiPassword=hunter22 port=8080"))
        assertEquals("""{"apiKey":"***","url":"https://x"}""", Journal.redact("""{"apiKey":"abc123","url":"https://x"}"""))
        assertEquals("https://t.example/announce?passkey=***&x=1", Journal.redact("https://t.example/announce?passkey=deadbeef&x=1"))
        assertEquals("Cookie sid=***", Journal.redact("Cookie sid=0123abcd"))
    }

    /** Diagnostic files are shared: a private tracker's passkey must never be in them. */
    @Test
    fun privateTrackerPasskeysAreMasked() {
        assertEquals("annonce https://flacs.example/***/announce : ok",
            Journal.redact("annonce https://flacs.example/0123456789abcdef0123456789abcdef/announce : ok"))
        assertEquals("udp://t.example:80/***/announce", Journal.redact("udp://t.example:80/a1B2c3D4e5F6a1B2c3D4e5F6a1B2/announce"))
        assertEquals("https://t.example/announce.php?pk=***&info=1", Journal.redact("https://t.example/announce.php?pk=s3cr3t&info=1"))
        assertEquals("https://t.example/a?authkey=***&torrent_pass=***", Journal.redact("https://t.example/a?authkey=abc&torrent_pass=def"))
        // A torrent id alone, short paths and ordinary words stay readable.
        val id = "0123456789abcdef0123456789abcdef01234567"
        assertEquals("Erreur du torrent $id", Journal.redact("Erreur du torrent $id"))
        assertEquals("https://apibay.org/q.php?q=ubuntu", Journal.redact("https://apibay.org/q.php?q=ubuntu"))
        assertEquals("monkey=3 key: x", Journal.redact("monkey=3 key: x"))
    }

    @Test
    fun writesRotatesAndKeepsATail() {
        val dir = Files.createTempDirectory("journal").toFile()
        Journal.open(dir, maxFileBytes = 2_000, files = 3)
        Journal.level = Journal.Level.INFO
        repeat(200) { Journal.i("Test", "ligne $it " + "x".repeat(40)) }
        Journal.d("Test", "invisible")
        Journal.flush()
        val files = Journal.files()
        assertTrue("rotation: ${files.map { it.name }}", files.size in 2..3)
        val all = files.joinToString("") { it.readText() }
        assertTrue(all.contains("ligne 199"))
        assertFalse(all.contains("invisible"))
        assertTrue(Journal.recent().last().contains("ligne 199"))
        Journal.clear()
        assertTrue(Journal.files().isEmpty())
    }
}
