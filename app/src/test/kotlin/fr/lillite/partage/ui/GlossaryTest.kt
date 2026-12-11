package fr.lillite.partage.ui

import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** CF-59: the « ? » of a setting finds the words it uses, without recompiling patterns at every call. */
class GlossaryTest {
    @Test
    fun findsWholeWordsOnlyAndAnswersAgainFromTheCache() {
        val found = Glossary.forText("Activer la DHT et le PEX (échange de pairs)").map { it.word }
        assertTrue(found.toString(), "DHT" in found && "PEX" in found)
        // A word inside another word is not a match.
        assertTrue(Glossary.forText("apex dhtx").none { it.word == "PEX" || it.word == "DHT" })
        // Another spelling of the entry counts too.
        assertTrue(Glossary.forText("Nombre de slots").any { it.word == "Slot" })
        // A long settings page asks for the same texts at every recomposition: answered without new work.
        val text = "Débit maximal en Ko/s"
        assertSame(Glossary.forText(text), Glossary.forText(text))
    }
}
