package fr.lillite.partage.core.i18n

import fr.lillite.partage.core.Format
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class TextsTest {
    @After fun french() { Texts.locale = Locale.FRANCE }

    @Test
    fun everyLanguageHasEveryKeyWithTheSameValues() {
        val base = Texts.table(Texts.BASE)
        assertTrue(base.isNotEmpty())
        for (lang in Texts.LANGUAGES - Texts.BASE) {
            val t = Texts.table(lang)
            assertEquals("clés de $lang", base.keys, t.keys)
            for ((k, v) in base) assertEquals("valeurs de $k en $lang", Texts.placeholders(v), Texts.placeholders(t.getValue(k)))
        }
    }

    @Test
    fun followsTheChosenLanguageAndFallsBackToFrench() {
        assertEquals("1,5 Mo", Format.size(1_572_864))
        assertEquals("3 j", Format.eta(3L * 86_400))
        Texts.locale = Locale.ENGLISH
        assertEquals("1.5 MB", Format.size(1_572_864))
        assertEquals("12,345", Format.count(12_345))
        assertEquals("3 d", Format.eta(3L * 86_400))
        assertEquals("1.5 KiB", Format.size(1536, Format.Units.IEC))
        assertEquals("1.5 kB", Format.size(1500, Format.Units.SI))
        assertEquals("12.0 Mbit/s", Format.bits(1_500_000))
        // A language without a table speaks French; an unknown key shows itself rather than nothing.
        Texts.locale = Locale.GERMAN
        assertEquals("Mo", Texts.raw("format.mega"))
        assertEquals("pas.de.texte", Texts.get("pas.de.texte"))
    }

    @Test
    fun aMessageFormatsItsValues() {
        assertEquals("2 h 5 min", Msg("format.hoursMinutes", 2, 5).text())
        // A whole number goes in as written: a port is never « 6 881 ».
        assertEquals("6881 s", Msg("format.seconds", 6881).text())
        assertEquals(setOf(0, 1), Texts.placeholders("{0} et {1,number}"))
    }
}
