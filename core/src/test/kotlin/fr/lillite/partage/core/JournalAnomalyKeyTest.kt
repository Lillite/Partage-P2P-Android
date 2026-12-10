package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** DG-5 : une clé d'anomalie publique (nom d'une violation StrictMode) n'est plus masquée dans les rapports. */
class JournalAnomalyKeyTest {
    @Test fun publicKeyStaysReadablePrivateKeyStaysHidden() {
        Journal.anomaly("StrictMode", "LeakedClosableViolation", "Android signale « LeakedClosableViolation » (ressource non fermée ou fuite)", keyPrivate = false)
        Journal.anomaly("débit nul", "Torrent Très Privé DG5", "rien ne vient")
        val events = Journal.ring().filter { it.tag == "Santé" }
        val pub = events.last { it.fields["anomalie"] == "StrictMode" }
        assertEquals("LeakedClosableViolation", pub.fields["cle"])
        assertFalse(pub.fields.containsKey("!cle"))
        val priv = events.last { it.fields["anomalie"] == "débit nul" }
        assertEquals("Torrent Très Privé DG5", priv.fields["!cle"])
        val s = ReportScrubber(publicWords = listOf("StrictMode", "débit nul"))
        val text = events.joinToString("\n") { s.scrub(it) }
        assertTrue(text, text.contains("cle=LeakedClosableViolation"))
        assertTrue(text, text.contains("« LeakedClosableViolation »"))
        assertFalse(text, text.contains("Torrent Très Privé DG5"))
    }

    /** DG-17 : « appli » n'est plus masqué partout (« L'appli » devenait « L'privé-2 »). */
    @Test fun genericKeysAreNotPrivate() {
        Journal.anomaly("démarrage lent", "appli", "L'appli a mis 6 s à afficher son premier écran")
        val e = Journal.ring().last { it.tag == "Santé" && it.fields["anomalie"] == "démarrage lent" }
        assertEquals("appli", e.fields["cle"])
        val text = ReportScrubber(publicWords = listOf("démarrage lent")).scrub(e)
        assertTrue(text, text.contains("L'appli a mis 6 s"))
        assertTrue(text, text.contains("« démarrage lent »"))
    }
}
