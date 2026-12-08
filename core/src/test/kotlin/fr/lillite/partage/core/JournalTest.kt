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
