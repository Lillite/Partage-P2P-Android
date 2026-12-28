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

    /** DG-41 : une erreur répétée dit sa catégorie, jamais un nom que rien ne connaît plus, et ses propres lignes restent lisibles. */
    @Test fun repeatedErrorIsNumberedAndItsLinesStayReadable() {
        repeat(25) { Journal.w("Essai DG41", "Torrent « Retiré » effacé (https://prive.example/a) essai $it") }
        repeat(25) { Journal.w("Essai DG41", "Disque lent $it") }
        repeat(25) {
            Journal.w("Essai DG41", "Délai dépassé")
            Journal.i("Autre DG41", "entre $it")
        }
        val found = Journal.anomalies.value.filter { it.kind == "erreurs répétées" && it.key.startsWith("Essai DG41 n°") }
        assertEquals(3, found.map { it.key }.distinct().size)
        val s = ReportScrubber(publicWords = listOf("erreurs répétées"))
        val texts = found.map { s.scrub("${it.key} · ${it.detail}") }
        texts.forEach { t ->
            assertTrue(t, Regex("""Essai DG41 n°(\d+) · Essai DG41, erreur n°\1 : « texte-\d+ » est revenu plus de 20 fois en une heure \(warn\)""").matches(t))
        }
        val journal = Journal.ring().filter { it.tag == "Santé" || it.tag == "Essai DG41" }.map { s.scrub(it) }
        assertTrue(journal.any { it.endsWith("Essai DG41: Délai dépassé") })
        // after the anomaly too: its text is no longer learned as a private value
        assertTrue(journal.last { "Disque lent" in it }.endsWith("Essai DG41: Disque lent 24"))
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
