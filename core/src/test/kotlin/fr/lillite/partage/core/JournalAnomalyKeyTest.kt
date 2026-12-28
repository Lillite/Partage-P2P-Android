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

    /** DG-41 : une erreur répétée dit laquelle, sans nom privé, et ses propres lignes restent lisibles. */
    @Test fun repeatedErrorStaysReadable() {
        val name = "Vacances 2024 en famille avec un nom bien plus long que cent caractères pour être sûr qu'une coupe le laisserait passer"
        repeat(25) { Journal.log(Journal.Level.WARN, "Essai DG41", "Annonce ratée pour $name : essai $it", null, emptyMap()) }
        repeat(25) { Journal.log(Journal.Level.WARN, "Essai DG41", "Ouverture $it ratée de Secret DG41", null, mapOf("!nom" to "Secret DG41")) }
        val (first, second) = Journal.anomalies.value.filter { it.kind == "erreurs répétées" && it.key.startsWith("Essai DG41") }
        val s = ReportScrubber(listOf(name), publicWords = listOf("erreurs répétées"))
        val text = s.scrub("${first.key} · ${first.detail}")
        assertTrue(text, text.endsWith("Essai DG41: Annonce ratée pour privé-1 : essai 20"))
        assertTrue(second.detail, second.detail.endsWith("Essai DG41: Ouverture 20 ratée de …"))
        val journal = Journal.ring().filter { it.tag == "Santé" || it.tag == "Essai DG41" }.joinToString("\n") { s.scrub(it) }
        assertFalse(journal, journal.contains("Vacances") || journal.contains("Secret DG41"))
        assertTrue(journal, journal.contains("Annonce ratée pour privé-1 : essai 3"))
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
