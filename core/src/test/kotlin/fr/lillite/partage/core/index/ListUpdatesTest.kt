package fr.lillite.partage.core.index

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** RS-103: what the app keeps of each list read by its address, and when one is due again. */
class ListUpdatesTest {
    @Test fun rs103ListsAreLookedAtAgainAtTheirPace() {
        val d = Files.createTempDirectory("maj").toFile()
        val u = ListUpdates(File(d, "m.json"))
        assertTrue("jamais vue : à lire", u.due("https://a", 30, now = 0))
        assertFalse("jamais quand le rythme est 0", u.due("https://a", 0, now = 0))
        u.put("https://a", ListUpdates.Mark(etag = "\"v1\"", modified = 5, imported = 10, checked = 10))
        assertFalse(u.due("https://a", 30, now = 10 + 29 * ListUpdates.DAY_MS))
        assertTrue(u.due("https://a", 30, now = 10 + 30 * ListUpdates.DAY_MS))
        val again = ListUpdates(File(d, "m.json"))
        assertEquals(ListUpdates.Mark("\"v1\"", 5, 10, 10), again.get("https://a"))
        assertTrue(again.get("https://a")!!.conditional)
        assertFalse(ListUpdates.Mark().conditional)
        assertNull(again.get("https://b"))
        File(d, "m.json").writeText("abîmé")
        assertNull("un fichier illisible se lit vide", ListUpdates(File(d, "m.json")).get("https://a"))
        d.deleteTree()
    }
}
